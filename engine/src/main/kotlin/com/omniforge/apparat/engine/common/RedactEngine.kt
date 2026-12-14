package com.omniforge.apparat.engine.common

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import com.omniforge.apparat.core.util.FileUtils
import com.omniforge.apparat.engine.image.BitmapDecoder
import com.omniforge.apparat.engine.image.ImageOutputFormat
import com.omniforge.apparat.engine.pdf.PdfEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.apache.pdfbox.Loader
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDDocumentInformation
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.PDPageContentStream
import org.apache.pdfbox.pdmodel.common.PDRectangle
import org.apache.pdfbox.pdmodel.graphics.image.JPEGFactory
import java.awt.image.BufferedImage
import java.io.File
import java.io.FileOutputStream
import kotlin.coroutines.coroutineContext
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

enum class RedactStyle(val label: String) {
    SOLID_BLACK("Blackout"),
    MOSAIC("Mosaic"),
    SOLID_WHITE("Whiteout")
}

data class RedactBox(
    val pageIndex: Int = 0,
    val leftNorm: Float,
    val topNorm: Float,
    val rightNorm: Float,
    val bottomNorm: Float,
    val style: RedactStyle = RedactStyle.SOLID_BLACK
)

/** Desktop port of Android's [RedactEngine] using Skia Bitmaps and Apache PDFBox 3. */
object RedactEngine {

    fun normalizeBounds(x1: Float, y1: Float, x2: Float, y2: Float): FloatArray {
        val l = min(x1, x2).coerceIn(0f, 1f)
        val t = min(y1, y2).coerceIn(0f, 1f)
        val r = max(x1, x2).coerceIn(0f, 1f)
        val b = max(y1, y2).coerceIn(0f, 1f)
        return floatArrayOf(l, t, r, b)
    }

    fun applySolidToPixels(
        pixels: IntArray,
        width: Int,
        height: Int,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
        colorInt: Int
    ) {
        val l = left.coerceIn(0, width)
        val r = right.coerceIn(0, width)
        val t = top.coerceIn(0, height)
        val b = bottom.coerceIn(0, height)
        for (y in t until b) {
            val row = y * width
            for (x in l until r) {
                pixels[row + x] = colorInt
            }
        }
    }

    fun applyMosaicToPixels(
        pixels: IntArray,
        width: Int,
        height: Int,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
        blockSize: Int = 20
    ) {
        val l = left.coerceIn(0, width)
        val r = right.coerceIn(0, width)
        val t = top.coerceIn(0, height)
        val b = bottom.coerceIn(0, height)
        val step = blockSize.coerceAtLeast(4)

        var by = t
        while (by < b) {
            val byEnd = min(b, by + step)
            var bx = l
            while (bx < r) {
                val bxEnd = min(r, bx + step)
                var sumR = 0L
                var sumG = 0L
                var sumB = 0L
                var count = 0L
                for (y in by until byEnd) {
                    val row = y * width
                    for (x in bx until bxEnd) {
                        val c = pixels[row + x]
                        sumR += (c shr 16) and 0xFF
                        sumG += (c shr 8) and 0xFF
                        sumB += c and 0xFF
                        count++
                    }
                }
                if (count > 0) {
                    val avg = (0xFF shl 24) or
                        (((sumR / count).toInt() and 0xFF) shl 16) or
                        (((sumG / count).toInt() and 0xFF) shl 8) or
                        ((sumB / count).toInt() and 0xFF)
                    for (y in by until byEnd) {
                        val row = y * width
                        for (x in bx until bxEnd) {
                            pixels[row + x] = avg
                        }
                    }
                }
                bx = bxEnd
            }
            by = byEnd
        }
    }

    fun applyBoxesToBitmap(bitmap: Bitmap, boxes: List<RedactBox>) {
        if (boxes.isEmpty()) return
        val w = bitmap.width
        val h = bitmap.height
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        val blockSize = max(12, min(w, h) / 45)
        for (box in boxes) {
            val l = (box.leftNorm * w).roundToInt()
            val t = (box.topNorm * h).roundToInt()
            val r = (box.rightNorm * w).roundToInt()
            val b = (box.bottomNorm * h).roundToInt()
            when (box.style) {
                RedactStyle.SOLID_BLACK -> applySolidToPixels(pixels, w, h, l, t, r, b, Color.BLACK)
                RedactStyle.SOLID_WHITE -> applySolidToPixels(pixels, w, h, l, t, r, b, Color.WHITE)
                RedactStyle.MOSAIC -> applyMosaicToPixels(pixels, w, h, l, t, r, b, blockSize)
            }
        }
        bitmap.setPixels(pixels, 0, w, 0, 0, w, h)
    }

    suspend fun redactImage(
        context: Context,
        uri: Uri,
        boxes: List<RedactBox>,
        outputFormat: ImageOutputFormat = ImageOutputFormat.JPEG
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            require(boxes.isNotEmpty()) { "Draw at least one redaction box first." }
            val decoded = BitmapDecoder.decode(context, uri)
            val mutable = decoded.copy(Bitmap.Config.ARGB_8888, true)
            if (mutable !== decoded) decoded.recycle()
            try {
                applyBoxesToBitmap(mutable, boxes)
                val safeFormat = if (outputFormat == ImageOutputFormat.HEIC) ImageOutputFormat.JPEG else outputFormat
                val outFile = FileUtils.createTempOutputFile(context, "redacted", safeFormat.extension)
                FileOutputStream(outFile).use { fos ->
                    val fmt = when (safeFormat) {
                        ImageOutputFormat.JPEG, ImageOutputFormat.HEIC -> Bitmap.CompressFormat.JPEG
                        ImageOutputFormat.PNG -> Bitmap.CompressFormat.PNG
                        ImageOutputFormat.WEBP -> Bitmap.CompressFormat.PNG
                    }
                    check(mutable.compress(fmt, 94, fos)) { "Failed to save redacted image." }
                }
                outFile
            } finally {
                mutable.recycle()
            }
        }
    }

    suspend fun redactPdf(
        context: Context,
        uri: Uri,
        password: String,
        boxes: List<RedactBox>,
        onProgress: (Float, String) -> Unit = { _, _ -> }
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            require(boxes.isNotEmpty()) { "Draw at least one redaction box first." }
            onProgress(0.05f, "Opening PDF...")

            val boxesByPage = boxes.groupBy { it.pageIndex }
            val previewFile = PdfEngine.previewCopy(context, uri, password).getOrThrow()
            val outFile = FileUtils.createTempOutputFile(context, "redacted", ".pdf")

            try {
                ParcelFileDescriptor.open(previewFile, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                    PdfRenderer(pfd).use { renderer ->
                        Loader.loadPDF(previewFile).use { srcDoc ->
                            PDDocument().use { dstDoc ->
                                val total = srcDoc.numberOfPages
                                for (i in 0 until total) {
                                    coroutineContext.ensureActive()
                                    onProgress(
                                        0.1f + 0.8f * (i.toFloat() / total.coerceAtLeast(1)),
                                        "Processing page ${i + 1} of $total..."
                                    )
                                    val pageBoxes = boxesByPage[i]
                                    if (pageBoxes.isNullOrEmpty()) {
                                        dstDoc.importPage(srcDoc.getPage(i))
                                    } else {
                                        val srcPage = srcDoc.getPage(i)
                                        val box = srcPage.cropBox ?: srcPage.mediaBox
                                        val ptW = box.width
                                        val ptH = box.height

                                        renderer.openPage(i).use { rPage ->
                                            val renderW = 1654.coerceAtMost(max(800, rPage.width * 2))
                                            val renderH = max(1, (renderW * rPage.height.toFloat() / rPage.width).roundToInt())
                                            val bmp = Bitmap.createBitmap(renderW, renderH, Bitmap.Config.ARGB_8888)
                                            try {
                                                bmp.eraseColor(Color.WHITE)
                                                rPage.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
                                                applyBoxesToBitmap(bmp, pageBoxes)

                                                val awtImg = BufferedImage(renderW, renderH, BufferedImage.TYPE_INT_RGB)
                                                awtImg.setRGB(0, 0, renderW, renderH, bmp.pixels, 0, renderW)

                                                val newPage = PDPage(PDRectangle(ptW, ptH))
                                                dstDoc.addPage(newPage)
                                                val pdImg = JPEGFactory.createFromImage(dstDoc, awtImg, 0.90f)
                                                PDPageContentStream(dstDoc, newPage).use { cs ->
                                                    cs.drawImage(pdImg, 0f, 0f, ptW, ptH)
                                                }
                                            } finally {
                                                bmp.recycle()
                                            }
                                        }
                                    }
                                }
                                dstDoc.documentInformation = PDDocumentInformation()
                                dstDoc.save(outFile)
                            }
                        }
                    }
                }
            } finally {
                previewFile.delete()
            }
            onProgress(1f, "Done!")
            outFile
        }
    }
}
