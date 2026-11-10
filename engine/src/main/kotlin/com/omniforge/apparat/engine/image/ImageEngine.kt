package com.omniforge.apparat.engine.image

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.net.Uri
import com.drew.imaging.ImageMetadataReader
import com.drew.metadata.Directory
import com.drew.metadata.Metadata
import com.drew.metadata.exif.ExifIFD0Directory
import com.drew.metadata.exif.ExifSubIFDDirectory
import com.drew.metadata.exif.GpsDirectory
import com.omniforge.apparat.core.util.CodecSupport
import com.omniforge.apparat.core.util.FileUtils
import com.omniforge.apparat.desktop.platform.ImageChunks
import com.omniforge.apparat.desktop.platform.JpegExif
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream

// Desktop port of the Android ImageEngine: same functions, pixels through Skia, EXIF handled
// losslessly at the JPEG segment level.

enum class ImageOutputFormat(val extension: String, val mimeType: String) {
    JPEG(".jpg", "image/jpeg"),
    PNG(".png", "image/png"),
    WEBP(".webp", "image/webp"),
    /** Not offered on desktop (no HEIC encoder bundled). */
    HEIC(".heic", "image/heic");

    companion object {
        fun availableFor(canEncodeHeic: Boolean): List<ImageOutputFormat> = entries.filter { it != HEIC || canEncodeHeic }

        fun available(): List<ImageOutputFormat> = availableFor(CodecSupport.canEncodeHeic)

        fun fromExtension(ext: String): ImageOutputFormat =
            entries.firstOrNull { it.extension.removePrefix(".").equals(ext.removePrefix("."), ignoreCase = true) } ?: JPEG
    }
}

data class ExifInfo(
    val cameraMake: String? = null,
    val cameraModel: String? = null,
    val dateTime: String? = null,
    val iso: String? = null,
    val fNumber: String? = null,
    val exposureTime: String? = null,
    val latitude: Double? = null,
    val longitude: Double? = null
) {
    fun hasAnyMetadata(): Boolean =
        !cameraMake.isNullOrBlank() || !cameraModel.isNullOrBlank() || !dateTime.isNullOrBlank() ||
            !iso.isNullOrBlank() || !fNumber.isNullOrBlank() || !exposureTime.isNullOrBlank() ||
            (latitude != null && longitude != null)
}

object ImageEngine {

    /** Added to a result message when [BitmapDecoder.retryOnOutOfMemory] had to retry smaller. */
    const val REDUCED_RESOLUTION_NOTE = "Saved at about 24 MP because the phone ran low on memory."

    private fun flattenOnWhite(src: Bitmap): Bitmap {
        val out = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(Color.WHITE)
        canvas.drawBitmap(src, 0f, 0f, null)
        return out
    }

    suspend fun shrinkImage(
        context: Context,
        inputUri: Uri,
        quality: Int = 80,
        maxDimension: Int = 1920,
        stripExif: Boolean = true,
        targetFormat: ImageOutputFormat = ImageOutputFormat.JPEG
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val original = BitmapDecoder.decode(context, inputUri, maxDimension = maxDimension)
            val outputFile = FileUtils.createTempOutputFile(context, "shrunk", targetFormat.extension)
            val toWrite = if (targetFormat == ImageOutputFormat.JPEG && original.hasAlpha()) flattenOnWhite(original) else original
            writeBitmap(toWrite, outputFile, targetFormat, quality)
            if (!stripExif && targetFormat == ImageOutputFormat.JPEG) {
                runCatching { copyCameraExif(inputUri.file, outputFile) }
            }
            outputFile
        }
    }

    /**
     * Compresses to strictly <= targetKb (JPEG), searching quality first and then dimensions. The
     * file is kept under targetKb * 1000 bytes, which satisfies both KB readings.
     */
    suspend fun shrinkToTargetKb(
        context: Context,
        inputUri: Uri,
        targetKb: Int,
        maxDimension: Int = 1920,
        stripExif: Boolean = true
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            require(targetKb > 0) { "Target size must be greater than 0 KB" }

            // A JPEG that already fits is kept: encoding it again makes it bigger and worse.
            keepFittingJpeg(context, inputUri, targetKb * 1000L, stripExif)?.let { return@runCatching it }

            val decoded = BitmapDecoder.decode(context, inputUri, maxDimension = maxDimension)
            val current = if (decoded.hasAlpha()) flattenOnWhite(decoded) else decoded
            val limitBytes = targetKb * 1000L
            val searchKb = (limitBytes / 1024L).toInt().coerceAtLeast(1)
            val config = TargetKbSearchEngine.SearchConfig(targetKb = searchKb, initialWidth = current.width, initialHeight = current.height)

            var scaled: Bitmap = current
            val result = TargetKbSearchEngine.findOptimalParameters(config) { width, height, quality ->
                if (scaled.width != width || scaled.height != height) scaled = Bitmap.createScaledBitmap(current, width, height, true)
                val stream = ByteArrayOutputStream()
                scaled.compress(Bitmap.CompressFormat.JPEG, quality, stream)
                stream.size().toLong()
            }
            val outputFile = FileUtils.createTempOutputFile(context, "target_${targetKb}kb", ".jpg")
            val finalBitmap = if (current.width == result.width && current.height == result.height) current
            else Bitmap.createScaledBitmap(current, result.width, result.height, true)
            FileOutputStream(outputFile).use { finalBitmap.compress(Bitmap.CompressFormat.JPEG, result.quality, it) }

            if (!stripExif) {
                val before = outputFile.readBytes()
                runCatching { copyCameraExif(inputUri.file, outputFile) }
                // Keeping camera details must never push the file over the portal's limit.
                if (outputFile.length() > limitBytes) outputFile.writeBytes(before)
            }
            outputFile
        }
    }

    private fun keepFittingJpeg(context: Context, inputUri: Uri, limitBytes: Long, stripExif: Boolean): File? {
        val mime = context.contentResolver.getType(inputUri)?.lowercase()
        val ext = FileUtils.getFileName(context, inputUri).substringAfterLast('.', "").lowercase()
        val isJpeg = mime in listOf("image/jpeg", "image/jpg") || ext in listOf("jpg", "jpeg", "jpe")
        if (!isJpeg || FileUtils.getFileSize(context, inputUri) !in 1..limitBytes) return null

        val outputFile = if (stripExif) {
            stripExifAt(context, inputUri, BitmapDecoder.effectivePixelBudget(context))
        } else {
            FileUtils.createTempOutputFile(context, "target_kept", ".jpg").also { inputUri.file.copyTo(it, overwrite = true) }
        }
        return outputFile.takeIf { it.length() <= limitBytes } ?: run { outputFile.delete(); null }
    }

    data class PortalResult(
        val file: File,
        val bytes: Long,
        /** Filler was added to reach the minimum; the picture is the same. */
        val padded: Boolean,
        /** The crop had fewer pixels than the preset, so it was enlarged. */
        val upscaled: Boolean
    )

    /**
     * Crops [crop] out of the photo, resizes it to exactly the preset's pixel size, flattens it onto
     * white and saves a JPEG inside the preset's KB range. No EXIF is kept.
     */
    suspend fun makePortalPhoto(
        context: Context,
        inputUri: Uri,
        crop: CropFrac,
        preset: PortalPreset
    ): Result<PortalResult> = withContext(Dispatchers.IO) {
        runCatching {
            val source = BitmapDecoder.decode(context, inputUri, maxDimension = 4096)
            val left = (crop.left * source.width).toInt().coerceIn(0, source.width - 1)
            val top = (crop.top * source.height).toInt().coerceIn(0, source.height - 1)
            val cropW = ((crop.right - crop.left) * source.width).toInt().coerceIn(1, source.width - left)
            val cropH = ((crop.bottom - crop.top) * source.height).toInt().coerceIn(1, source.height - top)
            val upscaled = cropW < preset.widthPx || cropH < preset.heightPx

            var working = Bitmap.createBitmap(cropW, cropH, Bitmap.Config.ARGB_8888)
            working.setPixels(IntArray(cropW * cropH).also { source.getPixels(it, 0, cropW, left, top, cropW, cropH) }, 0, cropW, 0, 0, cropW, cropH)
            // Halve first so a big crop isn't shrunk in one blurry, aliased step.
            while (working.width >= preset.widthPx * 2 && working.height >= preset.heightPx * 2) {
                working = Bitmap.createScaledBitmap(working, working.width / 2, working.height / 2, true)
            }
            val scaled = Bitmap.createScaledBitmap(working, preset.widthPx, preset.heightPx, true)
            val sized = if (scaled.hasAlpha()) flattenOnWhite(scaled) else scaled

            val encode = { q: Int ->
                ByteArrayOutputStream().also { sized.compress(Bitmap.CompressFormat.JPEG, q, it) }.toByteArray()
            }
            val pick = pickPortalQuality(preset.minBytes, preset.maxBytes) { q -> encode(q).size.toLong() }
                ?: throw IllegalStateException(
                    "Can't get a ${preset.widthPx} × ${preset.heightPx} photo under ${preset.maxKb} KB. " +
                        "Try a plainer background or a different photo."
                )
            val jpeg = encode(pick.quality)
            val padded = pick.belowMin
            val encoded = if (padded) padJpeg(jpeg, portalPadTarget(preset.minBytes!!, preset.maxBytes)) else jpeg

            preset.maxBytes?.let { max ->
                check(encoded.size <= max) { "Couldn't fit the photo under ${preset.maxKb} KB" }
            }
            val outputFile = FileUtils.createTempOutputFile(context, "portal_${portalSlug(preset.name)}", ".jpg")
            FileOutputStream(outputFile).use { it.write(encoded) }
            PortalResult(file = outputFile, bytes = encoded.size.toLong(), padded = padded, upscaled = upscaled)
        }
    }

    suspend fun convertFormat(
        context: Context,
        inputUri: Uri,
        targetFormat: ImageOutputFormat,
        quality: Int = 90,
        stripExif: Boolean = true,
        onReducedResolution: () -> Unit = {}
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val outputFile = BitmapDecoder.retryOnOutOfMemory(BitmapDecoder.effectivePixelBudget(context), onReducedResolution) { maxPixels ->
                val original = BitmapDecoder.decode(context, inputUri, maxPixels = maxPixels)
                val file = FileUtils.createTempOutputFile(context, "converted", targetFormat.extension)
                val toWrite = if (targetFormat == ImageOutputFormat.JPEG && original.hasAlpha()) flattenOnWhite(original) else original
                writeBitmap(toWrite, file, targetFormat, quality)
                file
            }
            // As on Android: with stripping off, the date taken, camera tags and location are kept.
            if (!stripExif) runCatching { copyCameraExif(inputUri.file, outputFile, includeLocation = true) }
            outputFile
        }
    }

    private fun writeBitmap(bitmap: Bitmap, outputFile: File, format: ImageOutputFormat, quality: Int) {
        val compressFormat = when (format) {
            ImageOutputFormat.JPEG -> Bitmap.CompressFormat.JPEG
            ImageOutputFormat.PNG -> Bitmap.CompressFormat.PNG
            ImageOutputFormat.WEBP -> if (quality >= 100) Bitmap.CompressFormat.WEBP_LOSSLESS else Bitmap.CompressFormat.WEBP_LOSSY
            ImageOutputFormat.HEIC -> throw UnsupportedOperationException("Saving as HEIC isn't available on desktop. Pick JPEG, PNG or WEBP instead.")
        }
        FileOutputStream(outputFile).use { out ->
            if (!bitmap.compress(compressFormat, quality.coerceIn(1, 100), out)) {
                throw IllegalStateException("Could not encode the image as ${format.name}")
            }
        }
    }

    /**
     * Copies Make/Model/DateTime/DateTimeOriginal/WhiteBalance/FocalLength/Flash (and with
     * [includeLocation] the GPS position) from [source] (HEIC too) into [target], a JPEG, PNG or
     * WEBP this engine wrote.
     */
    private fun copyCameraExif(source: File, target: File, includeLocation: Boolean = false) {
        val meta = ImageMetadataReader.readMetadata(source)
        val ifd0 = meta.getFirstDirectoryOfType(ExifIFD0Directory::class.java)
        val sub = meta.getFirstDirectoryOfType(ExifSubIFDDirectory::class.java)
        val focal = sub?.takeIf { it.containsTag(ExifSubIFDDirectory.TAG_FOCAL_LENGTH) }
            ?.getRational(ExifSubIFDDirectory.TAG_FOCAL_LENGTH)?.let { it.numerator to it.denominator }
        val fields = JpegExif.ExifFields(
            make = ifd0?.getString(ExifIFD0Directory.TAG_MAKE)?.trim(),
            model = ifd0?.getString(ExifIFD0Directory.TAG_MODEL)?.trim(),
            dateTime = ifd0?.getString(ExifIFD0Directory.TAG_DATETIME)?.trim(),
            dateTimeOriginal = sub?.getString(ExifSubIFDDirectory.TAG_DATETIME_ORIGINAL)?.trim(),
            whiteBalance = sub?.getInteger(ExifSubIFDDirectory.TAG_WHITE_BALANCE_MODE),
            flash = sub?.getInteger(ExifSubIFDDirectory.TAG_FLASH),
            focalLength = focal,
            // Orientation is deliberately not copied: the decoder already rotated the pixels.
            gps = if (includeLocation) meta.getFirstDirectoryOfType(GpsDirectory::class.java)?.let(::gpsOf) else null
        )
        if (fields.isEmpty) return
        val bytes = target.readBytes()
        target.writeBytes(
            when {
                JpegExif.isJpeg(bytes) -> JpegExif.rewrite(bytes, fields)
                ImageChunks.isPng(bytes) -> ImageChunks.pngWithExif(bytes, JpegExif.tiff(fields))
                ImageChunks.isWebp(bytes) -> ImageChunks.webpWithExif(bytes, JpegExif.tiff(fields))
                else -> return
            }
        )
    }

    private fun gpsOf(dir: GpsDirectory): JpegExif.Gps? {
        val lat = dir.getRationalArray(GpsDirectory.TAG_LATITUDE)?.takeIf { it.size == 3 } ?: return null
        val lon = dir.getRationalArray(GpsDirectory.TAG_LONGITUDE)?.takeIf { it.size == 3 } ?: return null
        val latRef = dir.str(GpsDirectory.TAG_LATITUDE_REF) ?: return null
        val lonRef = dir.str(GpsDirectory.TAG_LONGITUDE_REF) ?: return null
        return JpegExif.Gps(
            latitudeRef = latRef,
            latitude = lat.map { it.numerator to it.denominator },
            longitudeRef = lonRef,
            longitude = lon.map { it.numerator to it.denominator },
            altitudeRef = dir.getInteger(GpsDirectory.TAG_ALTITUDE_REF),
            altitude = dir.takeIf { it.containsTag(GpsDirectory.TAG_ALTITUDE) }?.getRational(GpsDirectory.TAG_ALTITUDE)
                ?.let { it.numerator to it.denominator }
        )
    }

    /**
     * Strips all metadata (camera, location, timestamps). JPEGs are cleaned losslessly (the image
     * data is copied untouched and only the orientation tag is kept); PNG and WEBP are re-saved in
     * their own format; other formats become JPEG.
     */
    suspend fun stripExif(
        context: Context,
        inputUri: Uri,
        onReducedResolution: () -> Unit = {}
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            BitmapDecoder.retryOnOutOfMemory(BitmapDecoder.effectivePixelBudget(context), onReducedResolution) { maxPixels ->
                stripExifAt(context, inputUri, maxPixels)
            }
        }
    }

    private fun stripExifAt(context: Context, inputUri: Uri, maxPixels: Long): File {
            val name = FileUtils.getFileName(context, inputUri)
            val mime = context.contentResolver.getType(inputUri)?.lowercase()
            val ext = name.substringAfterLast('.', "").lowercase()
            val bytes = inputUri.file.readBytes()
            val isJpeg = JpegExif.isJpeg(bytes) || mime in listOf("image/jpeg", "image/jpg") || ext in listOf("jpg", "jpeg", "jpe")
            val isPng = mime == "image/png" || ext == "png"
            val isWebp = mime == "image/webp" || ext == "webp"

            fun reencode(prefix: String, format: Bitmap.CompressFormat, extension: String, quality: Int): File {
                val outputFile = FileUtils.createTempOutputFile(context, prefix, extension)
                val bitmap = BitmapDecoder.decode(context, inputUri, maxPixels = maxPixels)
                val toWrite = if (format == Bitmap.CompressFormat.JPEG && bitmap.hasAlpha()) flattenOnWhite(bitmap) else bitmap
                FileOutputStream(outputFile).use { toWrite.compress(format, quality, it) }
                return outputFile
            }

            return when {
                isJpeg -> {
                    val outputFile = FileUtils.createTempOutputFile(context, "clean_exif", ".jpg")
                    try {
                        val orientation = BitmapDecoder.orientationOf(inputUri.file).takeIf { it != 1 }
                        outputFile.writeBytes(JpegExif.rewrite(bytes, JpegExif.ExifFields(orientation = orientation)))
                        val verify = readExif(outputFile)
                        if (verify.latitude != null || verify.cameraMake != null) {
                            throw java.io.IOException("Metadata could not be stripped losslessly")
                        }
                        outputFile
                    } catch (e: Exception) {
                        outputFile.delete()
                        reencode("clean_exif_fallback", Bitmap.CompressFormat.JPEG, ".jpg", 95)
                    }
                }
                isPng -> reencode("clean_exif", Bitmap.CompressFormat.PNG, ".png", 100)
                isWebp -> reencode("clean_exif", Bitmap.CompressFormat.WEBP_LOSSLESS, ".webp", 100)
                else -> reencode("clean_exif", Bitmap.CompressFormat.JPEG, ".jpg", 95)
            }
    }

    suspend fun getExifData(context: Context, inputUri: Uri): ExifInfo = withContext(Dispatchers.IO) {
        runCatching { readExif(inputUri.file) }.getOrDefault(ExifInfo())
    }

    private fun Directory.str(tag: Int): String? = if (containsTag(tag)) getString(tag)?.trim()?.takeIf { it.isNotEmpty() } else null

    /** Number formatting close to Android's ExifInterface (e.g. "1.8", "0.008", "100"). */
    private fun Directory.decimal(tag: Int): String? = if (!containsTag(tag)) null else runCatching {
        val r = getRational(tag)
        val v = r.toDouble()
        if (v == Math.floor(v)) v.toLong().toString() else "%.6f".format(java.util.Locale.ROOT, v).trimEnd('0').trimEnd('.')
    }.getOrNull() ?: str(tag)

    internal fun readExif(file: File): ExifInfo {
        val meta: Metadata = ImageMetadataReader.readMetadata(file)
        val ifd0 = meta.getFirstDirectoryOfType(ExifIFD0Directory::class.java)
        val sub = meta.getFirstDirectoryOfType(ExifSubIFDDirectory::class.java)
        val gps = meta.getFirstDirectoryOfType(GpsDirectory::class.java)?.geoLocation?.takeIf { !it.isZero }
        return ExifInfo(
            cameraMake = ifd0?.str(ExifIFD0Directory.TAG_MAKE),
            cameraModel = ifd0?.str(ExifIFD0Directory.TAG_MODEL),
            dateTime = ifd0?.str(ExifIFD0Directory.TAG_DATETIME) ?: sub?.str(ExifSubIFDDirectory.TAG_DATETIME_ORIGINAL),
            iso = sub?.str(ExifSubIFDDirectory.TAG_ISO_EQUIVALENT),
            fNumber = sub?.decimal(ExifSubIFDDirectory.TAG_FNUMBER),
            exposureTime = sub?.decimal(ExifSubIFDDirectory.TAG_EXPOSURE_TIME),
            latitude = gps?.latitude,
            longitude = gps?.longitude
        )
    }

    /**
     * Scans a page: cuts out the four [corners] (as fractions of the photo, TL, TR, BR, BL),
     * straightens it into a rectangle and cleans it up with [DocScan.clean] in [mode].
     */
    suspend fun scanDocument(
        context: Context,
        inputUri: Uri,
        corners: List<ScanPoint> = DocScan.FULL_PAGE,
        mode: ScanMode = ScanMode.BLACK_WHITE,
        strength: Float = 0.5f,
        onProgress: (Float) -> Unit = {}
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            require(DocScan.isValidQuad(corners)) { "The corners don't make a page" }
            // The photo and the straightened page are alive together, so use a smaller budget.
            val original = BitmapDecoder.decode(context, inputUri, maxPixels = 16_000_000L)
            val (w, h) = DocScan.outputSize(corners, original.width, original.height)
            val page = Bitmap.wrap(warpQuad(original, corners, w, h), w, h)
            onProgress(0.2f)

            DocScan.clean(
                width = w,
                height = h,
                mode = mode,
                strength = strength,
                readRow = { y, row -> page.getPixels(row, 0, w, 0, y, w, 1) },
                writeRow = { y, row -> page.setPixels(row, 0, w, 0, y, w, 1) },
                onProgress = { onProgress(0.2f + 0.7f * it) }
            )

            val outputFile = FileUtils.createTempOutputFile(context, "scanned_doc", ".jpg")
            FileOutputStream(outputFile).use { out ->
                page.compress(Bitmap.CompressFormat.JPEG, 92, out)
            }
            outputFile
        }
    }

    /**
     * The quad [corners] of [src] (TL, TR, BR, BL as fractions) straightened into a [w] × [h]
     * rectangle, flattened on white. Each output pixel is mapped back into the photo through the
     * square-to-quad projection (Heckbert) and sampled bilinearly, as Android's setPolyToPoly does.
     */
    private fun warpQuad(src: Bitmap, corners: List<ScanPoint>, w: Int, h: Int): IntArray {
        val x0 = corners[0].x * src.width; val y0 = corners[0].y * src.height
        val x1 = corners[1].x * src.width; val y1 = corners[1].y * src.height
        val x2 = corners[2].x * src.width; val y2 = corners[2].y * src.height
        val x3 = corners[3].x * src.width; val y3 = corners[3].y * src.height
        val dx1 = x1 - x2; val dx2 = x3 - x2; val dx3 = x0 - x1 + x2 - x3
        val dy1 = y1 - y2; val dy2 = y3 - y2; val dy3 = y0 - y1 + y2 - y3
        val det = dx1 * dy2 - dx2 * dy1
        check(det != 0f) { "The corners don't make a page" }
        val g = (dx3 * dy2 - dx2 * dy3) / det
        val hh = (dx1 * dy3 - dx3 * dy1) / det
        val a = x1 - x0 + g * x1; val b = x3 - x0 + hh * x3
        val d = y1 - y0 + g * y1; val e = y3 - y0 + hh * y3

        val sp = src.pixels
        val sw = src.width
        val sh = src.height
        val out = IntArray(w * h)
        for (oy in 0 until h) {
            val v = (oy + 0.5f) / h
            for (ox in 0 until w) {
                val u = (ox + 0.5f) / w
                val z = g * u + hh * v + 1f
                val fx = ((a * u + b * v + x0) / z - 0.5f).coerceIn(0f, (sw - 1).toFloat())
                val fy = ((d * u + e * v + y0) / z - 0.5f).coerceIn(0f, (sh - 1).toFloat())
                val ix = fx.toInt().coerceAtMost(sw - 2).coerceAtLeast(0)
                val iy = fy.toInt().coerceAtMost(sh - 2).coerceAtLeast(0)
                val tx = if (sw > 1) fx - ix else 0f
                val ty = if (sh > 1) fy - iy else 0f
                val i00 = iy * sw + ix
                val i10 = if (sw > 1) i00 + 1 else i00
                val i01 = if (sh > 1) i00 + sw else i00
                val i11 = if (sh > 1) i10 + sw else i10
                out[oy * w + ox] = Color.blend(lerp(sp[i00], sp[i10], sp[i01], sp[i11], tx, ty), Color.WHITE)
            }
        }
        return out
    }

    private fun lerp(c00: Int, c10: Int, c01: Int, c11: Int, tx: Float, ty: Float): Int {
        fun ch(shift: Int): Int {
            val top = ((c00 ushr shift) and 0xFF) * (1 - tx) + ((c10 ushr shift) and 0xFF) * tx
            val bottom = ((c01 ushr shift) and 0xFF) * (1 - tx) + ((c11 ushr shift) and 0xFF) * tx
            return (top * (1 - ty) + bottom * ty + 0.5f).toInt().coerceIn(0, 255)
        }
        return (ch(24) shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    suspend fun extractColorPalette(context: Context, inputUri: Uri, count: Int = 6): Result<List<String>> = withContext(Dispatchers.IO) {
        runCatching {
            val original = BitmapDecoder.decode(context, inputUri, maxDimension = 256)
            val scaled = Bitmap.createScaledBitmap(original, 64, 64, true)
            // Buckets group near-identical colours; each is reported as the average of what fell in it.
            class Bucket(var count: Int = 0, var r: Long = 0, var g: Long = 0, var b: Long = 0)
            val buckets = mutableMapOf<Int, Bucket>()
            for (x in 0 until scaled.width step 2) {
                for (y in 0 until scaled.height step 2) {
                    val pixel = scaled.getPixel(x, y)
                    if ((pixel ushr 24) < 128) continue
                    val r = pixel shr 16 and 0xFF
                    val g = pixel shr 8 and 0xFF
                    val b = pixel and 0xFF
                    val bucket = buckets.getOrPut((r / 16 shl 8) or (g / 16 shl 4) or (b / 16)) { Bucket() }
                    bucket.count++
                    bucket.r += r
                    bucket.g += g
                    bucket.b += b
                }
            }
            buckets.values
                .sortedByDescending { it.count }
                .take(count)
                .map { String.format("#%02X%02X%02X", it.r / it.count, it.g / it.count, it.b / it.count) }
        }
    }
}
