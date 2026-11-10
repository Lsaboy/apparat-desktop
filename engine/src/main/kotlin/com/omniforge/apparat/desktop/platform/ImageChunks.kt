package com.omniforge.apparat.desktop.platform

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import java.util.zip.Deflater

/**
 * Adds metadata to the PNG and WEBP files Skia writes, without touching the image data: EXIF
 * (a [JpegExif.tiff] block) in PNG's eXIf or WebP's EXIF chunk, and a colour profile in PNG's
 * iCCP chunk.
 */
object ImageChunks {

    private val PNG_SIGNATURE = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)

    fun isPng(bytes: ByteArray): Boolean = bytes.size > 8 && bytes.copyOf(8).contentEquals(PNG_SIGNATURE)

    fun isWebp(bytes: ByteArray): Boolean = bytes.size > 12 && fourCc(bytes, 0) == "RIFF" && fourCc(bytes, 8) == "WEBP"

    /** [png] with [tiff] as its EXIF (eXIf chunk), replacing any it had. */
    fun pngWithExif(png: ByteArray, tiff: ByteArray): ByteArray = pngWithChunk(png, "eXIf", tiff, replaces = setOf("eXIf"))

    /** [png] tagged with the ICC colour profile [icc], replacing any profile or sRGB tag it had. */
    fun pngWithIcc(png: ByteArray, icc: ByteArray): ByteArray {
        val deflater = Deflater()
        val compressed = try {
            deflater.setInput(icc)
            deflater.finish()
            val out = ByteArrayOutputStream(icc.size)
            val buf = ByteArray(8192)
            while (!deflater.finished()) out.write(buf, 0, deflater.deflate(buf))
            out.toByteArray()
        } finally {
            deflater.end()
        }
        // Profile name, NUL, compression method 0 (zlib), then the profile.
        val payload = "ICC Profile".toByteArray(Charsets.ISO_8859_1) + byteArrayOf(0, 0) + compressed
        return pngWithChunk(png, "iCCP", payload, replaces = setOf("iCCP", "sRGB"))
    }

    /** Inserts a [type] chunk right after IHDR (so before the image data) and drops chunks of the [replaces] types. */
    private fun pngWithChunk(png: ByteArray, type: String, data: ByteArray, replaces: Set<String>): ByteArray {
        require(isPng(png)) { "Not a PNG file" }
        val out = ByteArrayOutputStream(png.size + data.size + 12)
        out.write(PNG_SIGNATURE)
        var i = 8
        while (i + 12 <= png.size) {
            val len = ByteBuffer.wrap(png, i, 4).int
            val chunkType = fourCc(png, i + 4)
            require(len >= 0 && i + 12 + len <= png.size) { "Malformed PNG chunk" }
            if (chunkType !in replaces) out.write(png, i, 12 + len)
            if (chunkType == "IHDR") writePngChunk(out, type, data)
            i += 12 + len
            if (chunkType == "IEND") break
        }
        return out.toByteArray()
    }

    private fun writePngChunk(out: ByteArrayOutputStream, type: String, data: ByteArray) {
        val typeBytes = type.toByteArray(Charsets.ISO_8859_1)
        val crc = CRC32().apply { update(typeBytes); update(data) }
        out.write(ByteBuffer.allocate(4).putInt(data.size).array())
        out.write(typeBytes)
        out.write(data)
        out.write(ByteBuffer.allocate(4).putInt(crc.value.toInt()).array())
    }

    /**
     * [webp] with [tiff] as its EXIF chunk, replacing any it had. A simple (VP8/VP8L) file is
     * turned into the extended layout with a VP8X header, which EXIF needs.
     */
    fun webpWithExif(webp: ByteArray, tiff: ByteArray): ByteArray {
        require(isWebp(webp)) { "Not a WEBP file" }
        val end = minOf(webp.size.toLong(), 8L + le32(webp, 4)).toInt()
        val chunks = mutableListOf<Pair<String, ByteArray>>()
        var i = 12
        while (i + 8 <= end) {
            val size = le32(webp, i + 4)
            require(size >= 0 && i + 8L + size <= end) { "Malformed WEBP chunk" }
            chunks += fourCc(webp, i) to webp.copyOfRange(i + 8, i + 8 + size)
            i += 8 + size + (size and 1)
        }
        require(chunks.isNotEmpty()) { "Malformed WEBP file" }
        chunks.removeAll { it.first == "EXIF" }
        val vp8x = chunks.indexOfFirst { it.first == "VP8X" }
        if (vp8x >= 0) {
            val header = chunks[vp8x].second.copyOf()
            header[0] = (header[0].toInt() or EXIF_FLAG).toByte()
            chunks[vp8x] = "VP8X" to header
        } else {
            val (width, height, alpha) = simpleWebpSize(chunks.first())
            val header = ByteArray(10)
            header[0] = (EXIF_FLAG or if (alpha) ALPHA_FLAG else 0).toByte()
            putLe24(header, 4, width - 1)
            putLe24(header, 7, height - 1)
            chunks.add(0, "VP8X" to header)
        }
        // EXIF comes after the image data and before XMP.
        val xmp = chunks.indexOfFirst { it.first == "XMP " }
        chunks.add(if (xmp >= 0) xmp else chunks.size, "EXIF" to tiff)

        val body = ByteArrayOutputStream(webp.size + tiff.size + 32)
        body.write("WEBP".toByteArray(Charsets.ISO_8859_1))
        for ((type, data) in chunks) {
            body.write(type.toByteArray(Charsets.ISO_8859_1))
            body.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(data.size).array())
            body.write(data)
            if (data.size and 1 == 1) body.write(0)
        }
        val bytes = body.toByteArray()
        return "RIFF".toByteArray(Charsets.ISO_8859_1) +
            ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(bytes.size).array() + bytes
    }

    private const val EXIF_FLAG = 0x08
    private const val ALPHA_FLAG = 0x10

    /** Width, height and whether it has transparency, from a simple file's VP8 or VP8L chunk. */
    private fun simpleWebpSize(chunk: Pair<String, ByteArray>): Triple<Int, Int, Boolean> {
        val d = chunk.second
        return when (chunk.first) {
            "VP8 " -> {
                require(d.size >= 10 && d[3] == 0x9D.toByte() && d[4] == 0x01.toByte() && d[5] == 0x2A.toByte()) { "Malformed VP8 data" }
                Triple(le16(d, 6) and 0x3FFF, le16(d, 8) and 0x3FFF, false)
            }
            "VP8L" -> {
                require(d.size >= 5 && d[0] == 0x2F.toByte()) { "Malformed VP8L data" }
                val bits = le32(d, 1)
                Triple((bits and 0x3FFF) + 1, ((bits shr 14) and 0x3FFF) + 1, (bits shr 28) and 1 == 1)
            }
            else -> throw IllegalArgumentException("Unsupported WEBP layout")
        }
    }

    private fun fourCc(b: ByteArray, at: Int) = String(b, at, 4, Charsets.ISO_8859_1)
    private fun le16(b: ByteArray, at: Int) = (b[at].toInt() and 0xFF) or ((b[at + 1].toInt() and 0xFF) shl 8)
    private fun le32(b: ByteArray, at: Int) = ByteBuffer.wrap(b, at, 4).order(ByteOrder.LITTLE_ENDIAN).int
    private fun putLe24(b: ByteArray, at: Int, v: Int) {
        b[at] = v.toByte(); b[at + 1] = (v shr 8).toByte(); b[at + 2] = (v shr 16).toByte()
    }
}
