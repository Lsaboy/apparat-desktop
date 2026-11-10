package com.omniforge.apparat.desktop

import android.content.Context
import android.graphics.Bitmap
import com.drew.imaging.ImageMetadataReader
import com.drew.metadata.exif.ExifSubIFDDirectory
import com.omniforge.apparat.desktop.platform.HeifIcc
import com.omniforge.apparat.desktop.platform.ImageChunks
import com.omniforge.apparat.desktop.platform.JpegExif
import com.omniforge.apparat.desktop.platform.SkiaImages
import com.omniforge.apparat.engine.image.BitmapDecoder
import com.omniforge.apparat.engine.image.ImageEngine
import com.omniforge.apparat.engine.image.ImageOutputFormat
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer

class ImageConvertDesktopTest {
    private val ctx = Context.app
    private fun uri(f: File) = TestMedia.uri(f)

    /** 51°30'36" N, 0°7'39" W, 35 m up. */
    private val gps = JpegExif.Gps(
        latitudeRef = "N", latitude = listOf(51L to 1L, 30L to 1L, 3600L to 100L),
        longitudeRef = "W", longitude = listOf(0L to 1L, 7L to 1L, 3900L to 100L),
        altitudeRef = 0, altitude = 35L to 1L
    )

    private fun photoWithExif(): File {
        val f = File(TestMedia.dir, "exif_gps.jpg")
        val fields = JpegExif.ExifFields(
            orientation = 6, make = "TestCam", model = "X1", dateTime = "2024:05:01 10:00:00",
            dateTimeOriginal = "2024:05:01 09:59:58", flash = 1, focalLength = 50L to 10L, gps = gps
        )
        f.writeBytes(JpegExif.rewrite(TestMedia.jpeg.readBytes(), fields))
        return f
    }

    @Test fun convertStripsExifUnlessAskedToKeepIt(): Unit = runBlocking {
        val photo = photoWithExif()
        for (fmt in listOf(ImageOutputFormat.JPEG, ImageOutputFormat.PNG, ImageOutputFormat.WEBP)) {
            val kept = ImageEngine.convertFormat(ctx, uri(photo), fmt, stripExif = false).getOrThrow()
            val info = ImageEngine.getExifData(ctx, uri(kept))
            assertEquals("$fmt make", "TestCam", info.cameraMake)
            assertEquals("$fmt model", "X1", info.cameraModel)
            assertEquals("$fmt date", "2024:05:01 10:00:00", info.dateTime)
            assertEquals("$fmt latitude", 51.51, info.latitude!!, 1e-6)
            assertEquals("$fmt longitude", -0.1275, info.longitude!!, 1e-6)
            val sub = ImageMetadataReader.readMetadata(kept).getFirstDirectoryOfType(ExifSubIFDDirectory::class.java)
            assertEquals("$fmt date taken", "2024:05:01 09:59:58", sub?.getString(ExifSubIFDDirectory.TAG_DATETIME_ORIGINAL))
            // The pixels were turned upright, so the orientation tag isn't copied.
            assertEquals(1, BitmapDecoder.orientationOf(kept))
            assertEquals("$fmt still decodes", 1200 to 1600, SkiaImages.size(kept.readBytes()))

            val stripped = ImageEngine.convertFormat(ctx, uri(photo), fmt).getOrThrow()
            assertFalse("$fmt stripped", ImageEngine.getExifData(ctx, uri(stripped)).hasAnyMetadata())
        }
    }

    @Test fun webpExifKeepsPictureAndTransparency() {
        val bmp = Bitmap.createBitmap(40, 30, Bitmap.Config.ARGB_8888) // transparent
        for (y in 0 until 30) for (x in 0 until 20) bmp.setPixel(x, y, 0xFF2060A0.toInt())
        val tiff = JpegExif.tiff(JpegExif.ExifFields(make = "TestCam"))
        // Lossless is a simple VP8L file; lossy with transparency already has a VP8X header.
        for (format in listOf(Bitmap.CompressFormat.WEBP_LOSSLESS, Bitmap.CompressFormat.WEBP_LOSSY)) {
            val tagged = ImageChunks.webpWithExif(SkiaImages.encode(bmp, format, 90), tiff)
            val back = SkiaImages.decode(tagged)!!
            assertEquals(40 to 30, back.width to back.height)
            assertEquals("$format transparent half", 0, back.getPixel(30, 15) ushr 24)
            assertEquals("$format opaque half", 0xFF, back.getPixel(5, 15) ushr 24)
            val f = File(TestMedia.dir, "tagged.webp").apply { writeBytes(tagged) }
            assertEquals("$format", "TestCam", ImageEngine.readExif(f).cameraMake)
        }
    }

    @Test fun colourProfileIsApplied() {
        val grey = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFF808080.toInt()) }
        val png = SkiaImages.encode(grey, Bitmap.CompressFormat.PNG, 100)
        assertEquals(0x80, SkiaImages.decode(png)!!.getPixel(0, 0) and 0xFF)
        // Mid grey in linear light is about 188 in sRGB.
        val linear = java.awt.color.ICC_Profile.getInstance(java.awt.color.ColorSpace.CS_LINEAR_RGB).data
        val tagged = ImageChunks.pngWithIcc(png, linear)
        val blue = SkiaImages.decode(tagged)!!.getPixel(0, 0) and 0xFF
        assertTrue("got $blue", blue in 180..195)
    }

    private fun box(type: String, vararg parts: ByteArray): ByteArray {
        val body = parts.fold(ByteArray(0)) { acc, b -> acc + b }
        return ByteBuffer.allocate(8).putInt(8 + body.size).put(type.toByteArray(Charsets.ISO_8859_1)).array() + body
    }

    @Test fun heifColourProfileIsFound() {
        val icc = byteArrayOf(1, 2, 3, 4, 5, 6)
        val heif = box("ftyp", "heic".toByteArray(), ByteArray(4), "mif1heic".toByteArray()) +
            box(
                "meta", ByteArray(4), box("hdlr", ByteArray(24)),
                box(
                    "iprp",
                    box("ipco", box("ispe", ByteArray(12)), box("colr", "nclx".toByteArray(), ByteArray(7)), box("colr", "prof".toByteArray(), icc)),
                    box("ipma", ByteArray(8))
                )
            ) + box("mdat", ByteArray(16))
        assertArrayEquals(icc, HeifIcc.iccProfile(heif))
        assertNull(HeifIcc.iccProfile(TestMedia.jpeg.readBytes()))
        assertNull(HeifIcc.iccProfile(heif.copyOf(40)))
    }
}
