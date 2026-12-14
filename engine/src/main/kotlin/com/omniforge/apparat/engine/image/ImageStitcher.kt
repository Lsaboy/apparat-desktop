package com.omniforge.apparat.engine.image

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.net.Uri
import com.omniforge.apparat.core.util.FileUtils
import com.omniforge.apparat.desktop.platform.SkiaImages
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import kotlin.coroutines.coroutineContext
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

enum class StitchLayout(val label: String) {
    VERTICAL("Vertical"),
    HORIZONTAL("Horizontal"),
    GRID("2×2 Grid")
}

enum class StitchBackground(val label: String, val colorInt: Int) {
    WHITE("White", Color.WHITE),
    BLACK("Black", Color.BLACK),
    TRANSPARENT("Transparent", Color.TRANSPARENT)
}

data class StitchRect(
    val index: Int,
    val left: Int,
    val top: Int,
    val width: Int,
    val height: Int
)

data class StitchPlan(
    val outputWidth: Int,
    val outputHeight: Int,
    val rects: List<StitchRect>
)

/** Desktop port of Android's [ImageStitcher]: pure layout math + Skia-backed stitching. */
object ImageStitcher {

    private const val MAX_OUTPUT_PIXELS = 24_000_000L
    private const val MAX_SINGLE_SIDE = 4096

    fun computeStitchPlan(
        sizes: List<Pair<Int, Int>>,
        layout: StitchLayout,
        spacingPx: Int,
        maxOutputPixels: Long = MAX_OUTPUT_PIXELS
    ): StitchPlan {
        require(sizes.isNotEmpty()) { "Select at least one image." }
        val safeSizes = sizes.map { (w, h) -> max(1, w) to max(1, h) }
        val gap = spacingPx.coerceAtLeast(0)

        val rawPlan = when (layout) {
            StitchLayout.VERTICAL -> {
                val targetW = safeSizes.maxOf { it.first }.coerceAtMost(2400)
                val scaledHeights = safeSizes.map { (w, h) ->
                    max(1, (h.toDouble() * targetW / w).roundToInt())
                }
                var y = 0
                val rects = scaledHeights.mapIndexed { i, h ->
                    val r = StitchRect(i, 0, y, targetW, h)
                    y += h + if (i < scaledHeights.lastIndex) gap else 0
                    r
                }
                StitchPlan(targetW, max(1, y), rects)
            }
            StitchLayout.HORIZONTAL -> {
                val targetH = safeSizes.maxOf { it.second }.coerceAtMost(2400)
                val scaledWidths = safeSizes.map { (w, h) ->
                    max(1, (w.toDouble() * targetH / h).roundToInt())
                }
                var x = 0
                val rects = scaledWidths.mapIndexed { i, w ->
                    val r = StitchRect(i, x, 0, w, targetH)
                    x += w + if (i < scaledWidths.lastIndex) gap else 0
                    r
                }
                StitchPlan(max(1, x), targetH, rects)
            }
            StitchLayout.GRID -> {
                val cols = 2
                val rows = ceil(safeSizes.size / cols.toDouble()).toInt()
                val cellW = safeSizes.maxOf { it.first }.coerceAtMost(1200)
                val scaledHeights = safeSizes.map { (w, h) ->
                    max(1, (h.toDouble() * cellW / w).roundToInt())
                }
                val rowHeights = (0 until rows).map { r ->
                    val start = r * cols
                    val end = min(safeSizes.size, start + cols)
                    (start until end).maxOf { scaledHeights[it] }
                }
                val rects = mutableListOf<StitchRect>()
                var y = 0
                for (r in 0 until rows) {
                    val rowH = rowHeights[r]
                    for (c in 0 until cols) {
                        val idx = r * cols + c
                        if (idx >= safeSizes.size) break
                        val imgH = scaledHeights[idx]
                        val x = c * (cellW + gap)
                        val centeredY = y + (rowH - imgH) / 2
                        rects += StitchRect(idx, x, centeredY, cellW, imgH)
                    }
                    y += rowH + if (r < rows - 1) gap else 0
                }
                val totalW = cols * cellW + gap
                StitchPlan(max(1, totalW), max(1, y), rects)
            }
        }

        val totalPixels = rawPlan.outputWidth.toLong() * rawPlan.outputHeight
        var scale = 1.0
        if (totalPixels > maxOutputPixels) {
            scale = min(scale, sqrt(maxOutputPixels.toDouble() / totalPixels))
        }
        val longest = max(rawPlan.outputWidth, rawPlan.outputHeight)
        if (longest > MAX_SINGLE_SIDE) {
            scale = min(scale, MAX_SINGLE_SIDE.toDouble() / longest)
        }
        if (scale >= 1.0) return rawPlan

        return StitchPlan(
            outputWidth = max(1, (rawPlan.outputWidth * scale).toInt()),
            outputHeight = max(1, (rawPlan.outputHeight * scale).toInt()),
            rects = rawPlan.rects.map { r ->
                StitchRect(
                    index = r.index,
                    left = (r.left * scale).toInt(),
                    top = (r.top * scale).toInt(),
                    width = max(1, (r.width * scale).toInt()),
                    height = max(1, (r.height * scale).toInt())
                )
            }
        )
    }

    suspend fun stitch(
        context: Context,
        uris: List<Uri>,
        layout: StitchLayout,
        spacingPx: Int,
        background: StitchBackground,
        outputFormat: ImageOutputFormat,
        quality: Int = 92,
        onProgress: (Float, String) -> Unit = { _, _ -> }
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            require(uris.size >= 2) { "Select at least 2 images to stitch together." }
            onProgress(0.05f, "Reading image dimensions...")

            val sizes = uris.map { uri -> readOrientedDimensions(context, uri) }

            val plan = computeStitchPlan(
                sizes = sizes,
                layout = layout,
                spacingPx = spacingPx,
                maxOutputPixels = BitmapDecoder.effectivePixelBudget(context, MAX_OUTPUT_PIXELS)
            )

            val format = when {
                background == StitchBackground.TRANSPARENT -> ImageOutputFormat.PNG
                outputFormat == ImageOutputFormat.HEIC -> ImageOutputFormat.JPEG
                else -> outputFormat
            }
            val outputBitmap = Bitmap.createBitmap(plan.outputWidth, plan.outputHeight, Bitmap.Config.ARGB_8888)
            try {
                val canvas = Canvas(outputBitmap)
                if (background.colorInt != Color.TRANSPARENT) {
                    canvas.drawColor(background.colorInt)
                }

                plan.rects.forEachIndexed { step, rect ->
                    coroutineContext.ensureActive()
                    onProgress(
                        0.1f + 0.75f * (step.toFloat() / plan.rects.size),
                        "Stitching image ${step + 1} of ${plan.rects.size}..."
                    )
                    val maxDim = max(rect.width, rect.height)
                    val decoded = BitmapDecoder.decode(context, uris[rect.index], maxDimension = maxDim)
                    val scaled = Bitmap.createScaledBitmap(decoded, rect.width, rect.height, true)
                    try {
                        canvas.drawBitmap(scaled, rect.left.toFloat(), rect.top.toFloat(), null)
                    } finally {
                        if (scaled !== decoded) scaled.recycle()
                        decoded.recycle()
                    }
                }

                onProgress(0.9f, "Saving stitched image...")
                val outFile = FileUtils.createTempOutputFile(context, "stitched", format.extension)
                FileOutputStream(outFile).use { fos ->
                    val compressFormat = when (format) {
                        ImageOutputFormat.JPEG, ImageOutputFormat.HEIC -> Bitmap.CompressFormat.JPEG
                        ImageOutputFormat.PNG -> Bitmap.CompressFormat.PNG
                        ImageOutputFormat.WEBP -> Bitmap.CompressFormat.WEBP_LOSSY
                    }
                    val ok = outputBitmap.compress(compressFormat, quality, fos)
                    check(ok) { "Failed to encode stitched image." }
                }
                onProgress(1f, "Done!")
                outFile
            } finally {
                outputBitmap.recycle()
            }
        }
    }

    private fun readOrientedDimensions(context: Context, uri: Uri): Pair<Int, Int> {
        val file = uri.file
        val header = runCatching {
            file.inputStream().use { it.readNBytes(min(file.length(), 4L * 1024 * 1024).toInt()) }
        }.getOrNull()
        val rawSize = header?.let { SkiaImages.size(it) }
        if (rawSize != null) {
            val orientation = BitmapDecoder.orientationOf(file)
            return if (orientation >= 5) rawSize.second to rawSize.first else rawSize
        }
        val bmp = BitmapDecoder.decode(context, uri, maxDimension = 2048)
        return (bmp.width to bmp.height).also { bmp.recycle() }
    }
}
