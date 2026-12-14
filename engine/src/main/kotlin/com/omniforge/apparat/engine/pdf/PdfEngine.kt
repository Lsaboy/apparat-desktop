package com.omniforge.apparat.engine.pdf

import com.omniforge.apparat.R
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.util.Log
import com.omniforge.apparat.core.util.FileUtils
import com.omniforge.apparat.desktop.platform.AwtImages
import com.omniforge.apparat.engine.image.BitmapDecoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.apache.pdfbox.Loader
import org.apache.pdfbox.cos.COSArray
import org.apache.pdfbox.cos.COSBase
import org.apache.pdfbox.cos.COSDictionary
import org.apache.pdfbox.cos.COSName
import org.apache.pdfbox.io.MemoryUsageSetting
import org.apache.pdfbox.io.RandomAccessStreamCache
import org.apache.pdfbox.multipdf.PDFMergerUtility
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.PDPageContentStream
import org.apache.pdfbox.pdmodel.PDResources
import org.apache.pdfbox.pdmodel.common.PDRectangle
import org.apache.pdfbox.pdmodel.encryption.AccessPermission
import org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException
import org.apache.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import org.apache.pdfbox.pdmodel.font.PDType1Font
import org.apache.pdfbox.pdmodel.font.Standard14Fonts
import org.apache.pdfbox.pdmodel.graphics.form.PDFormXObject
import org.apache.pdfbox.pdmodel.graphics.image.JPEGFactory
import org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject
import org.apache.pdfbox.pdmodel.graphics.state.PDExtendedGraphicsState
import org.apache.pdfbox.rendering.ImageType
import org.apache.pdfbox.rendering.PDFRenderer
import org.apache.pdfbox.util.Matrix
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.File
import java.security.SecureRandom
import javax.imageio.ImageIO
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

// Desktop port of the Android PdfEngine (same functions and behaviour), on Apache PDFBox 3.

/** One PDF to merge: [password] is "" for unprotected files. */
data class PdfMergeInput(val uri: Uri, val password: String = "")

/** Thrown when a PDF needs a password, or the one given is wrong. */
class PdfPasswordException(val wrongPassword: Boolean) : Exception(
    if (wrongPassword) "Wrong password for this PDF" else "This PDF is password-protected"
)

sealed interface PdfAccess {
    data class Open(val pageCount: Int, val isEncrypted: Boolean) : PdfAccess
    data class NeedsPassword(val wrongPassword: Boolean) : PdfAccess
    data class Damaged(val message: String) : PdfAccess
}

/** Why [password] can't be used to protect a PDF yet, or null when it can. */
fun newPasswordProblem(password: String, confirm: String): String? = when {
    password.isEmpty() -> "Enter a password"
    password.length < 4 -> "Use at least 4 characters"
    // Passwords are stored as Unicode (SASLprep), but keyboards on other PDF readers vary;
    // a password nobody can type is worse than a short one.
    password.any { it.isISOControl() } -> "The password can't contain control characters"
    password != confirm -> "The passwords don't match"
    else -> null
}

data class A4Fit(
    val pageWidth: Float,
    val pageHeight: Float,
    val drawWidth: Float,
    val drawHeight: Float,
    val x: Float,
    val y: Float
)

internal fun calculateA4Fit(
    imageWidth: Int,
    imageHeight: Int,
    margin: Float = 20f,
    a4Short: Float = PDRectangle.A4.width,
    a4Long: Float = PDRectangle.A4.height
): A4Fit {
    val isLandscape = imageWidth > imageHeight
    val pageWidth = if (isLandscape) a4Long else a4Short
    val pageHeight = if (isLandscape) a4Short else a4Long
    val maxWidth = pageWidth - (2f * margin)
    val maxHeight = pageHeight - (2f * margin)
    val scale = minOf(maxWidth / imageWidth.toFloat(), maxHeight / imageHeight.toFloat())
    val drawWidth = imageWidth.toFloat() * scale
    val drawHeight = imageHeight.toFloat() * scale
    val x = (pageWidth - drawWidth) / 2f
    val y = (pageHeight - drawHeight) / 2f
    return A4Fit(pageWidth, pageHeight, drawWidth, drawHeight, x, y)
}

data class ImageRecompressPlan(val targetWidth: Int, val targetHeight: Int, val subsampling: Int)

internal const val TARGET_DPI = 150f
private const val MAX_DECODE_PIXELS = 16_000_000L
private const val MIN_RECOMPRESS_PIXELS = 100L * 100L

internal fun planImageRecompression(
    width: Int,
    height: Int,
    bitsPerComponent: Int,
    isStencil: Boolean,
    hasMask: Boolean,
    pageWidthPt: Float,
    pageHeightPt: Float,
    targetDpi: Float = TARGET_DPI
): ImageRecompressPlan? {
    if (width <= 0 || height <= 0) return null
    if (isStencil || hasMask || bitsPerComponent == 1) return null
    if (width.toLong() * height < MIN_RECOMPRESS_PIXELS) return null
    val maxW = max(600f, pageWidthPt / 72f * targetDpi)
    val maxH = max(600f, pageHeightPt / 72f * targetDpi)
    val scale = min(1f, min(maxW / width, maxH / height))
    val targetW = max(1, (width * scale).toInt())
    val targetH = max(1, (height * scale).toInt())
    var subsampling = max(1, min(width / targetW, height / targetH))
    while ((width.toLong() / subsampling) * (height.toLong() / subsampling) > MAX_DECODE_PIXELS) subsampling++
    val decodedW = (width + subsampling - 1) / subsampling
    val decodedH = (height + subsampling - 1) / subsampling
    return ImageRecompressPlan(min(targetW, decodedW), min(targetH, decodedH), subsampling)
}

object PdfEngine {

    private const val TAG = "PdfEngine"

    /** PDFBox buffers in temp files under cache/pdfbox, so 100+ page scans don't fill the heap. */
    private fun tempFileMemory(context: Context): RandomAccessStreamCache.StreamCacheCreateFunction =
        MemoryUsageSetting.setupTempFileOnly().setTempDir(File(context.cacheDir, "pdfbox").apply { mkdirs() }).streamCache

    private val keptCopies = LinkedHashMap<String, Pair<File, Long>>()
    private const val MAX_KEPT_COPIES = 3

    @Synchronized
    private fun keepInputCopy(context: Context, uri: Uri, copy: File) {
        keptCopies.remove(uri.toString())?.first?.takeIf { it != copy }?.delete()
        keptCopies[uri.toString()] = copy to FileUtils.getFileSize(context, uri)
        while (keptCopies.size > MAX_KEPT_COPIES) {
            val oldest = keptCopies.keys.first()
            keptCopies.remove(oldest)?.first?.delete()
        }
    }

    /** A private copy of [uri] that the caller owns (and deletes), reusing the one [checkAccess] made. */
    @Synchronized
    fun takeInputCopy(context: Context, uri: Uri): File {
        val kept = keptCopies.remove(uri.toString())
        if (kept != null) {
            val (file, sizeThen) = kept
            val sizeNow = FileUtils.getFileSize(context, uri)
            if (file.exists() && (sizeNow <= 0L || sizeNow == sizeThen)) return file
            file.delete()
        }
        return FileUtils.copyUriToCache(context, uri)
    }

    private fun openDocument(context: Context, file: File, password: String = ""): PDDocument =
        try {
            Loader.loadPDF(file, password, tempFileMemory(context))
        } catch (e: InvalidPasswordException) {
            throw PdfPasswordException(wrongPassword = password.isNotEmpty())
        }

    suspend fun checkAccess(context: Context, inputUri: Uri, password: String = ""): PdfAccess =
        withContext(Dispatchers.IO) {
            val cachedInput = try {
                takeInputCopy(context, inputUri)
            } catch (e: Exception) {
                Log.w(TAG, "checkAccess: could not copy $inputUri", e)
                return@withContext PdfAccess.Damaged("Could not read the selected file. Pick it again.")
            }
            val access = try {
                openDocument(context, cachedInput, password).use { PdfAccess.Open(it.numberOfPages, it.isEncrypted) }
            } catch (e: PdfPasswordException) {
                PdfAccess.NeedsPassword(e.wrongPassword)
            } catch (e: Exception) {
                Log.w(TAG, "checkAccess: could not open $inputUri as PDF", e)
                PdfAccess.Damaged("This file isn't a readable PDF (it may be damaged).")
            }
            if (access is PdfAccess.Damaged) cachedInput.delete() else keepInputCopy(context, inputUri, cachedInput)
            access
        }

    private fun decryptToTemp(context: Context, file: File, password: String): File {
        val out = File(context.cacheDir, "decrypted_${System.currentTimeMillis()}_${System.nanoTime()}.pdf")
        openDocument(context, file, password).use { doc ->
            doc.isAllSecurityToBeRemoved = true
            doc.save(out)
        }
        return out
    }

    suspend fun removePassword(context: Context, inputUri: Uri, password: String): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val cachedInput = takeInputCopy(context, inputUri)
            val outputFile = FileUtils.createTempOutputFile(context, "unlocked", ".pdf")
            val document = try {
                openDocument(context, cachedInput, password)
            } catch (e: PdfPasswordException) {
                cachedInput.delete(); outputFile.delete()
                throw IllegalArgumentException(
                    if (e.wrongPassword) "Incorrect password for this PDF" else "Password required to unlock this PDF"
                )
            } catch (e: Exception) {
                cachedInput.delete(); outputFile.delete()
                throw IllegalArgumentException("Corrupt or invalid PDF file: ${e.localizedMessage ?: "Unknown error"}")
            }
            try {
                if (document.isEncrypted) document.isAllSecurityToBeRemoved = true
                document.save(outputFile)
                outputFile
            } catch (t: Throwable) {
                outputFile.delete()
                throw t
            } finally {
                document.close()
                cachedInput.delete()
            }
        }
    }

    suspend fun compressPdf(context: Context, inputUri: Uri, imageQuality: Float = 0.6f, password: String = ""): Result<File> =
        withContext(Dispatchers.IO) {
            runCatching {
                val cachedInput = takeInputCopy(context, inputUri)
                val outputFile = FileUtils.createTempOutputFile(context, "compressed", ".pdf")
                try {
                    val document = openDocument(context, cachedInput, password)
                    try {
                        val stats = recompressImages(document, imageQuality.coerceIn(0.1f, 0.95f))
                        Log.i(TAG, "compressPdf: $stats")
                        document.save(outputFile)
                        outputFile
                    } finally {
                        document.close()
                    }
                } catch (t: Throwable) {
                    outputFile.delete()
                    throw t
                } finally {
                    cachedInput.delete()
                }
            }
        }

    /** Opens [file] for a tool that writes a copy, turning open failures into messages for the user. */
    private fun openForEdit(context: Context, file: File, password: String): PDDocument = try {
        openDocument(context, file, password)
    } catch (e: PdfPasswordException) {
        throw IllegalArgumentException(if (e.wrongPassword) "Wrong password for this PDF" else "This PDF is password-protected")
    } catch (e: Exception) {
        throw IllegalArgumentException("Corrupt or invalid PDF file: ${e.localizedMessage ?: "Unknown error"}")
    }

    /**
     * Saves a copy of [inputUri] that needs [newPassword] to open, encrypted with AES-256.
     * [currentPassword] opens a PDF that already has one; its old security is replaced.
     * The owner password is random, so the print/copy restrictions can't be lifted by
     * whoever knows the open password.
     */
    suspend fun addPassword(
        context: Context,
        inputUri: Uri,
        newPassword: String,
        allowPrinting: Boolean = true,
        allowCopying: Boolean = true,
        currentPassword: String = ""
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            require(newPassword.isNotEmpty()) { "Enter a password" }
            val cachedInput = takeInputCopy(context, inputUri)
            val outputFile = FileUtils.createTempOutputFile(context, "protected", ".pdf")
            var plainCopy: File? = null
            try {
                val wasEncrypted = try {
                    openDocument(context, cachedInput, currentPassword).use { it.isEncrypted }
                } catch (e: PdfPasswordException) {
                    throw IllegalArgumentException(
                        if (e.wrongPassword) "Wrong current password for this PDF"
                        else "This PDF already has a password. Enter it to change it."
                    )
                } catch (e: Exception) {
                    throw IllegalArgumentException("Corrupt or invalid PDF file: ${e.localizedMessage ?: "Unknown error"}")
                }
                // protect() on an already-encrypted document reuses its old encryption dictionary,
                // so strip that first and protect a clean copy.
                val source = if (wasEncrypted) decryptToTemp(context, cachedInput, currentPassword).also { plainCopy = it } else cachedInput
                openDocument(context, source).use { document ->
                    val permissions = AccessPermission().apply {
                        setCanPrint(allowPrinting)
                        setCanPrintFaithful(allowPrinting)
                        setCanExtractContent(allowCopying)
                    }
                    val policy = StandardProtectionPolicy(randomOwnerPassword(), newPassword, permissions).apply {
                        encryptionKeyLength = 256
                    }
                    document.protect(policy)
                    document.save(outputFile)
                }
                outputFile
            } catch (t: Throwable) {
                outputFile.delete()
                throw t
            } finally {
                plainCopy?.delete()
                cachedInput.delete()
            }
        }
    }

    private fun randomOwnerPassword(): String {
        val bytes = ByteArray(24).also { SecureRandom().nextBytes(it) }
        return bytes.joinToString("") { "%02x".format(it) }
    }

    /**
     * Saves a copy of [inputUri] with page numbers and/or a watermark drawn on every page.
     * [password] opens a protected PDF; the copy comes out without a password (stamping is
     * usually followed by sharing, and Protect PDF can add one back).
     */
    suspend fun stampPdf(
        context: Context,
        inputUri: Uri,
        pageNumbers: PageNumberOptions?,
        watermark: WatermarkOptions?,
        password: String = ""
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            require(pageNumbers != null || watermark != null) { "Turn on page numbers or a watermark" }
            watermark?.let { wm -> watermarkProblem(wm.text)?.let { throw IllegalArgumentException(it) } }
            val cachedInput = takeInputCopy(context, inputUri)
            val outputFile = FileUtils.createTempOutputFile(context, "stamped", ".pdf")
            try {
                openForEdit(context, cachedInput, password).use { doc ->
                    if (doc.isEncrypted) doc.isAllSecurityToBeRemoved = true
                    val numberFont = PDType1Font(Standard14Fonts.FontName.HELVETICA)
                    val markFont = PDType1Font(Standard14Fonts.FontName.HELVETICA_BOLD)
                    val markText = watermark?.text?.trim().orEmpty()
                    val markAlpha = watermark?.let { wm ->
                        PDExtendedGraphicsState().apply { nonStrokingAlphaConstant = wm.opacity.alpha }
                    }
                    val total = doc.numberOfPages
                    val lastNumber = (pageNumbers?.startAt ?: 1) + total - 1
                    doc.pages.forEachIndexed { index, page ->
                        val box = page.cropBox
                        val sideways = isSideways(page.rotation)
                        val visW = if (sideways) box.height else box.width
                        val visH = if (sideways) box.width else box.height
                        val m = visibleToUserMatrix(page.rotation, box.lowerLeftX, box.lowerLeftY, box.width, box.height)
                        // resetContext wraps the page's own content in q/Q, so its transforms don't leak into ours.
                        PDPageContentStream(doc, page, PDPageContentStream.AppendMode.APPEND, true, true).use { cs ->
                            cs.transform(Matrix(m[0], m[1], m[2], m[3], m[4], m[5]))
                            if (watermark != null && markAlpha != null) {
                                val layout = watermarkLayout(
                                    visW, visH, markFont.getStringWidth(markText) / 1000f, watermark.size, watermark.diagonal
                                )
                                val textWidth = markFont.getStringWidth(markText) / 1000f * layout.fontSize
                                cs.saveGraphicsState()
                                cs.setGraphicsStateParameters(markAlpha)
                                cs.setNonStrokingColor(0.45f, 0.45f, 0.45f)
                                cs.beginText()
                                cs.setFont(markFont, layout.fontSize)
                                val tm = Matrix.getRotateInstance(layout.angle.toDouble(), layout.centerX, layout.centerY)
                                tm.translate(-textWidth / 2f, -layout.fontSize * 0.36f)
                                cs.setTextMatrix(tm)
                                cs.showText(markText)
                                cs.endText()
                                cs.restoreGraphicsState()
                            }
                            if (pageNumbers != null && !(pageNumbers.skipFirst && index == 0)) {
                                val label = pageNumberLabel(pageNumbers.format, pageNumbers.startAt + index, lastNumber)
                                val fontSize = pageNumberFontSize(visW, visH, pageNumbers.size)
                                val textWidth = numberFont.getStringWidth(label) / 1000f * fontSize
                                val (x, y) = pageNumberOrigin(
                                    pageNumbers.position, visW, visH, textWidth, fontSize, pageNumberMargin(visW, visH)
                                )
                                cs.setNonStrokingColor(0.1f, 0.1f, 0.1f)
                                cs.beginText()
                                cs.setFont(numberFont, fontSize)
                                cs.newLineAtOffset(x, y)
                                cs.showText(label)
                                cs.endText()
                            }
                        }
                    }
                    doc.save(outputFile)
                }
                outputFile
            } catch (t: Throwable) {
                outputFile.delete()
                throw t
            } finally {
                cachedInput.delete()
            }
        }
    }

    /**
     * Saves a copy of [inputUri] with [signatureFile] (a PNG with transparency) drawn where
     * [placement] says, on one page or every page, with [dateText] under it when set.
     * [password] opens a protected PDF; the copy comes out without a password, as with [stampPdf].
     */
    suspend fun signPdf(
        context: Context,
        inputUri: Uri,
        signatureFile: File,
        placement: SignPlacement,
        dateText: String?,
        password: String = ""
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val signature: BufferedImage = runCatching { ImageIO.read(signatureFile) }.getOrNull()
                ?: throw IllegalArgumentException("Your saved signature couldn't be read. Draw it again.")
            val cachedInput = takeInputCopy(context, inputUri)
            val outputFile = FileUtils.createTempOutputFile(context, "signed", ".pdf")
            try {
                openForEdit(context, cachedInput, password).use { doc ->
                    if (doc.isEncrypted) doc.isAllSecurityToBeRemoved = true
                    require(placement.pageIndex in 0 until doc.numberOfPages) { "That page isn't in this PDF" }
                    // One image object shared by every page, so signing 100 pages doesn't add it 100 times.
                    val image = LosslessFactory.createFromImage(doc, signature)
                    val aspect = signature.width.toFloat() / signature.height
                    val font = PDType1Font(Standard14Fonts.FontName.HELVETICA)
                    doc.pages.forEachIndexed { index, page ->
                        if (!placement.everyPage && index != placement.pageIndex) return@forEachIndexed
                        val box = page.cropBox
                        val sideways = isSideways(page.rotation)
                        val visW = if (sideways) box.height else box.width
                        val visH = if (sideways) box.width else box.height
                        val m = visibleToUserMatrix(page.rotation, box.lowerLeftX, box.lowerLeftY, box.width, box.height)
                        val signBox = placeSignature(visW, visH, aspect, placement.widthFraction, placement.centerX, placement.centerY)
                        val rect = signBoxToPdf(signBox, visW, visH)
                        PDPageContentStream(doc, page, PDPageContentStream.AppendMode.APPEND, true, true).use { cs ->
                            cs.transform(Matrix(m[0], m[1], m[2], m[3], m[4], m[5]))
                            cs.drawImage(image, rect.x, rect.y, rect.width, rect.height)
                            if (dateText != null) {
                                val fontSize = signDateFontSize(rect.width)
                                val textWidth = font.getStringWidth(dateText) / 1000f * fontSize
                                val (x, y) = signDateOrigin(rect, textWidth, fontSize, visW, visH)
                                cs.setNonStrokingColor(0.15f, 0.15f, 0.15f)
                                cs.beginText()
                                cs.setFont(font, fontSize)
                                cs.newLineAtOffset(x, y)
                                cs.showText(dateText)
                                cs.endText()
                            }
                        }
                    }
                    doc.save(outputFile)
                }
                outputFile
            } catch (t: Throwable) {
                outputFile.delete()
                throw t
            } finally {
                cachedInput.delete()
            }
        }
    }

    /**
     * Saves a copy of [inputUri] with its pages in the order [ops] gives, each turned as it says.
     * Pages left out of [ops] are dropped. [password] opens a protected PDF; the copy comes out
     * without a password, as with [stampPdf].
     */
    suspend fun organizePdf(
        context: Context,
        inputUri: Uri,
        ops: List<PageOp>,
        password: String = ""
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val cachedInput = takeInputCopy(context, inputUri)
            val outputFile = FileUtils.createTempOutputFile(context, "organized", ".pdf")
            try {
                openForEdit(context, cachedInput, password).use { doc ->
                    if (doc.isEncrypted) doc.isAllSecurityToBeRemoved = true
                    checkPageOps(ops, doc.numberOfPages)
                    val kept = ops.map { it.sourceIndex }.toSet()
                    val dropped = (0 until doc.numberOfPages).filter { it !in kept }.map { doc.getPage(it) }
                    // Each page gets a new parent below, so pin what it inherited from the old one.
                    val pages = ops.map { op ->
                        doc.getPage(op.sourceIndex).also { page ->
                            page.setMediaBox(page.mediaBox)
                            page.setCropBox(page.cropBox)
                            page.resources?.let { page.setResources(it) }
                            page.rotation = addRotation(page.rotation, op.rotation)
                        }
                    }
                    val root = COSDictionary().apply {
                        setItem(COSName.TYPE, COSName.PAGES)
                        setItem(COSName.KIDS, COSArray())
                        setInt(COSName.COUNT, 0)
                    }
                    doc.documentCatalog.cosObject.setItem(COSName.PAGES, root)
                    pages.forEach { doc.addPage(it) }
                    // Bookmarks or links to a dropped page would otherwise carry it, and through its
                    // parent the whole old page tree, into the saved file.
                    dropped.forEach { it.cosObject.clear() }
                    doc.save(outputFile)
                }
                outputFile
            } catch (t: Throwable) {
                outputFile.delete()
                throw t
            } finally {
                cachedInput.delete()
            }
        }
    }

    /**
     * A password-free copy of [inputUri] for previewing pages with [renderPage]. It doesn't use
     * the copy [checkAccess] kept, which the tool run takes later. The caller deletes it.
     */
    suspend fun previewCopy(context: Context, inputUri: Uri, password: String = ""): Result<File> =
        withContext(Dispatchers.IO) {
            runCatching {
                val plain = FileUtils.copyUriToCache(context, inputUri)
                if (password.isEmpty()) {
                    plain
                } else {
                    try {
                        decryptToTemp(context, plain, password)
                    } finally {
                        plain.delete()
                    }
                }
            }
        }

    /** One page of [file] drawn [widthPx] wide, as the page looks (after /Rotate). */
    class PagePreview(val bitmap: Bitmap, val pageCount: Int, val widthPt: Float, val heightPt: Float)

    suspend fun renderPage(file: File, index: Int, widthPx: Int): Result<PagePreview> = withContext(Dispatchers.IO) {
        runCatching {
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                PdfRenderer(pfd).use { renderer ->
                    val count = renderer.pageCount
                    renderer.openPage(index.coerceIn(0, count - 1)).use { page ->
                        val w = widthPx.coerceIn(100, 2000)
                        val h = (w.toFloat() * page.height / page.width).toInt().coerceIn(1, 4000)
                        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                        Canvas(bitmap).drawColor(Color.WHITE)
                        page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        PagePreview(bitmap, count, page.width.toFloat(), page.height.toFloat())
                    }
                }
            }
        }
    }

    /** [fits]: under the limit; otherwise [file] is the smallest result any step produced. */
    data class PdfTargetResult(val file: File, val fits: Boolean, val rasterized: Boolean)

    /**
     * Shrinks a PDF until it is at most [targetBytes]. First re-compresses the embedded images
     * down [PDF_TARGET_RECOMPRESS_LADDER] (text stays text); if no step fits, renders every page to
     * a JPEG down [PDF_TARGET_RASTER_LADDER]. Stops at the first fit. A rasterized copy has no
     * password, since it is rebuilt from a decrypted render.
     */
    suspend fun compressPdfToTarget(
        context: Context,
        inputUri: Uri,
        targetBytes: Long,
        password: String = "",
        onProgress: (String) -> Unit = {}
    ): Result<PdfTargetResult> = withContext(Dispatchers.IO) {
        runCatching {
            val cachedInput = takeInputCopy(context, inputUri)
            var best: File? = null
            var bestRasterized = false

            /** Keeps [file] if it is the smallest so far, and says whether it fits. */
            fun consider(file: File, rasterized: Boolean): Boolean {
                val current = best
                if (current == null || file.length() < current.length()) {
                    current?.delete()
                    best = file
                    bestRasterized = rasterized
                } else {
                    file.delete()
                }
                return file.length() <= targetBytes && best === file
            }

            try {
                for ((i, step) in PDF_TARGET_RECOMPRESS_LADDER.withIndex()) {
                    ensureActive()
                    onProgress(context.getString(R.string.pdf_target_recompress, step.dpi.toInt(), i + 1, PDF_TARGET_RECOMPRESS_LADDER.size))
                    val out = FileUtils.createTempOutputFile(context, "compressed", ".pdf")
                    val stats = try {
                        openDocument(context, cachedInput, password).use { document ->
                            recompressImages(document, step.quality, step.dpi).also { document.save(out) }
                        }
                    } catch (t: Throwable) {
                        out.delete()
                        throw t
                    }
                    Log.i(TAG, "compressPdfToTarget: $step -> ${out.length()} B, $stats")
                    if (consider(out, rasterized = false)) return@runCatching PdfTargetResult(out, fits = true, rasterized = false)
                    // No image could be re-encoded (a vector-only PDF): lower steps won't change anything.
                    if (stats.replaced == 0 && stats.keptLarger == 0) break
                }

                var last: Pair<Float, Long>? = null
                for ((i, step) in PDF_TARGET_RASTER_LADDER.withIndex()) {
                    val previous = last
                    val isLastStep = i == PDF_TARGET_RASTER_LADDER.lastIndex
                    if (previous != null && !isLastStep &&
                        !pdfRasterStepWorthTrying(previous.second, previous.first, step.dpi, targetBytes)
                    ) continue
                    ensureActive()
                    val out = FileUtils.createTempOutputFile(context, "compressed", ".pdf")
                    try {
                        rasterizeToPdf(context, cachedInput, password, step, out) { page, pages ->
                            ensureActive()
                            onProgress(context.getString(R.string.pdf_target_raster, step.dpi.toInt(), page, pages))
                        }
                    } catch (t: Throwable) {
                        out.delete()
                        throw t
                    }
                    Log.i(TAG, "compressPdfToTarget: raster $step -> ${out.length()} B")
                    last = step.dpi to out.length()
                    if (consider(out, rasterized = true)) return@runCatching PdfTargetResult(out, fits = true, rasterized = true)
                }

                val smallest = best ?: error("Nothing was produced")
                PdfTargetResult(smallest, fits = false, rasterized = bestRasterized)
            } catch (t: Throwable) {
                best?.delete()
                throw t
            } finally {
                cachedInput.delete()
            }
        }
    }

    /**
     * Renders every page of [source] at [step]'s dpi onto white and rebuilds the PDF from those
     * JPEGs into [out], each page keeping its visible size in points. PDFBox renders straight from
     * the protected file, so unlike Android no decrypted copy is needed.
     */
    private fun rasterizeToPdf(
        context: Context,
        source: File,
        password: String,
        step: PdfTargetStep,
        out: File,
        onPage: (Int, Int) -> Unit
    ) {
        openDocument(context, source, password).use { input ->
            val renderer = PDFRenderer(input)
            PDDocument(tempFileMemory(context)).use { document ->
                val pages = input.numberOfPages
                for (index in 0 until pages) {
                    onPage(index + 1, pages)
                    val inPage = input.getPage(index)
                    val box = inPage.cropBox ?: inPage.mediaBox
                    val sideways = isSideways(inPage.rotation)
                    val widthPt = if (sideways) box.height else box.width
                    val heightPt = if (sideways) box.width else box.height
                    val scale = min(step.dpi / 72f, sqrt(MAX_DECODE_PIXELS / (widthPt * heightPt)))
                    // RGB renders onto white, so JPEGFactory adds no soft mask.
                    val image = renderer.renderImage(index, scale, ImageType.RGB)
                    val pdPage = PDPage(PDRectangle(widthPt, heightPt))
                    document.addPage(pdPage)
                    val pdImage = JPEGFactory.createFromImage(document, image, step.quality)
                    PDPageContentStream(document, pdPage).use { it.drawImage(pdImage, 0f, 0f, widthPt, heightPt) }
                }
                document.save(out)
            }
        }
    }

    suspend fun imagesToPdf(context: Context, imageUris: List<Uri>): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val outputFile = FileUtils.createTempOutputFile(context, "converted", ".pdf")
            val document = PDDocument(tempFileMemory(context))
            val margin = 20f
            try {
                for (uri in imageUris) {
                    // A4 at 300 DPI is ~8.7 MP: more only adds file size.
                    val bitmap = BitmapDecoder.decode(context, uri, maxPixels = 9_000_000L)
                    val image = AwtImages.toRgbOnWhite(bitmap)
                    bitmap.recycle()
                    val fit = calculateA4Fit(image.width, image.height, margin)
                    val page = PDPage(PDRectangle(fit.pageWidth, fit.pageHeight))
                    document.addPage(page)
                    val pdImage = JPEGFactory.createFromImage(document, image, 0.85f)
                    PDPageContentStream(document, page).use { it.drawImage(pdImage, fit.x, fit.y, fit.drawWidth, fit.drawHeight) }
                }
                document.save(outputFile)
                outputFile
            } catch (t: Throwable) {
                outputFile.delete()
                throw t
            } finally {
                document.close()
            }
        }
    }

    suspend fun mergePdfs(context: Context, inputs: List<PdfMergeInput>): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            require(inputs.size >= 2) { "Pick at least two PDFs to merge" }
            val outputFile = FileUtils.createTempOutputFile(context, "merged", ".pdf")
            val merger = PDFMergerUtility().apply { destinationFileName = outputFile.absolutePath }
            val tempFiles = mutableListOf<File>()
            try {
                for (input in inputs) {
                    val copied = takeInputCopy(context, input.uri)
                    tempFiles.add(copied)
                    val source = if (input.password.isNotEmpty()) {
                        decryptToTemp(context, copied, input.password).also { tempFiles.add(it) }
                    } else copied
                    merger.addSource(source)
                }
                try {
                    merger.mergeDocuments(tempFileMemory(context))
                } catch (e: InvalidPasswordException) {
                    throw IllegalArgumentException(
                        "One of the PDFs is password-protected. Remove it from the list and add it again to enter its password.", e
                    )
                }
                outputFile
            } catch (t: Throwable) {
                outputFile.delete()
                throw t
            } finally {
                tempFiles.forEach { it.delete() }
            }
        }
    }

    fun computeEveryNChunks(totalPages: Int, n: Int): List<IntRange> {
        if (totalPages <= 0 || n <= 0) return emptyList()
        val chunks = ArrayList<IntRange>((totalPages + n - 1) / n)
        var start = 1
        while (start <= totalPages) {
            val end = minOf(start + n - 1, totalPages)
            chunks.add(start..end)
            start += n
        }
        return chunks
    }

    suspend fun multiSplitPdf(context: Context, inputUri: Uri, ranges: List<IntRange>, password: String = ""): Result<List<File>> =
        withContext(Dispatchers.IO) {
            runCatching {
                val cachedInput = takeInputCopy(context, inputUri)
                val outputFiles = mutableListOf<File>()
                try {
                    openDocument(context, cachedInput, password).use { document ->
                        val totalPages = document.numberOfPages
                        val validRanges = ranges.filter { it.first in 1..totalPages && it.last >= it.first }
                        if (validRanges.isEmpty()) throw IllegalArgumentException("No valid page ranges within document (1..$totalPages)")
                        for ((index, range) in validRanges.withIndex()) {
                            val start = range.first - 1
                            val end = minOf(range.last, totalPages) - 1
                            val partFile = FileUtils.createTempOutputFile(
                                context, "part_${index + 1}_p${range.first}_p${minOf(range.last, totalPages)}", ".pdf"
                            )
                            try {
                                PDDocument(tempFileMemory(context)).use { newDoc ->
                                    for (p in start..end) newDoc.importPage(document.getPage(p))
                                    newDoc.save(partFile)
                                }
                                outputFiles.add(partFile)
                            } catch (e: Throwable) {
                                partFile.delete()
                                throw e
                            }
                        }
                    }
                    outputFiles
                } catch (t: Throwable) {
                    outputFiles.forEach { it.delete() }
                    throw t
                } finally {
                    cachedInput.delete()
                }
            }
        }

    data class RecompressStats(var replaced: Int = 0, var keptLarger: Int = 0, var skipped: Int = 0, var failed: Int = 0)

    /**
     * Re-encodes the embedded images of [document] as JPEG at about [dpi], walking page
     * resources and nested form XObjects. Each image stream is handled once (by object identity),
     * and the original is kept whenever the new stream isn't smaller.
     */
    private fun recompressImages(document: PDDocument, quality: Float, dpi: Float = TARGET_DPI): RecompressStats {
        val stats = RecompressStats()
        val done = java.util.IdentityHashMap<COSBase, PDImageXObject?>()
        val visitedResources = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<COSBase, Boolean>())

        fun walk(resources: PDResources, pageWidthPt: Float, pageHeightPt: Float) {
            if (!visitedResources.add(resources.cosObject)) return
            for (name in resources.xObjectNames.toList()) {
                val xObject = try { resources.getXObject(name) } catch (e: Exception) { null } ?: continue
                when (xObject) {
                    is PDFormXObject -> xObject.resources?.let { walk(it, pageWidthPt, pageHeightPt) }
                    is PDImageXObject -> {
                        val key = xObject.cosObject
                        val replacement = if (done.containsKey(key)) done[key] else
                            recompressImage(document, xObject, quality, dpi, pageWidthPt, pageHeightPt, stats).also { done[key] = it }
                        if (replacement != null) resources.put(name, replacement)
                    }
                }
            }
        }

        for (page in document.pages) {
            val box = page.cropBox ?: page.mediaBox
            val resources = page.resources ?: continue
            walk(resources, box?.width ?: PDRectangle.A4.width, box?.height ?: PDRectangle.A4.height)
        }
        return stats
    }

    private fun recompressImage(
        document: PDDocument,
        image: PDImageXObject,
        quality: Float,
        dpi: Float,
        pageWidthPt: Float,
        pageHeightPt: Float,
        stats: RecompressStats
    ): PDImageXObject? {
        val dict = image.cosObject
        val plan = planImageRecompression(
            width = image.width,
            height = image.height,
            bitsPerComponent = image.bitsPerComponent,
            isStencil = image.isStencil,
            hasMask = dict.containsKey(COSName.SMASK) || dict.containsKey(COSName.MASK),
            pageWidthPt = pageWidthPt,
            pageHeightPt = pageHeightPt,
            targetDpi = dpi
        )
        if (plan == null) {
            stats.skipped++
            return null
        }
        return try {
            val decoded: BufferedImage = image.getImage(null, plan.subsampling) ?: run { stats.failed++; return null }
            val opaque = BufferedImage(plan.targetWidth, plan.targetHeight, BufferedImage.TYPE_INT_RGB)
            opaque.createGraphics().apply {
                setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
                setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
                color = java.awt.Color.WHITE
                fillRect(0, 0, plan.targetWidth, plan.targetHeight)
                drawImage(decoded, 0, 0, plan.targetWidth, plan.targetHeight, null)
                dispose()
            }
            val candidate = JPEGFactory.createFromImage(document, opaque, quality)
            if (candidate.cosObject.length >= dict.length) {
                stats.keptLarger++
                null
            } else {
                stats.replaced++
                candidate
            }
        } catch (e: Exception) {
            Log.w(TAG, "compressPdf: kept an image that couldn't be re-encoded", e)
            stats.failed++
            null
        } catch (e: OutOfMemoryError) {
            Log.w(TAG, "compressPdf: image too large to re-encode, kept original", e)
            stats.failed++
            null
        }
    }
}
