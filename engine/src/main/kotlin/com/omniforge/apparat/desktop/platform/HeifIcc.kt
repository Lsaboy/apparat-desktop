package com.omniforge.apparat.desktop.platform

import java.nio.ByteBuffer

/**
 * Reads the ICC colour profile of a HEIF/HEIC/AVIF file (its `colr` property). FFmpeg decodes the
 * pixels but drops the profile, and iPhones shoot in Display P3, so without it the colours come
 * out dull.
 */
object HeifIcc {

    private class Box(val type: String, val start: Int, val end: Int)

    /** The first ICC profile in meta/iprp/ipco, or null if there is none or the file isn't HEIF. */
    fun iccProfile(bytes: ByteArray): ByteArray? = runCatching {
        val meta = boxes(bytes, 0, bytes.size).firstOrNull { it.type == "meta" } ?: return@runCatching null
        // meta is a "full box": version and flags come before its children.
        val iprp = boxes(bytes, meta.start + 4, meta.end).firstOrNull { it.type == "iprp" } ?: return@runCatching null
        val ipco = boxes(bytes, iprp.start, iprp.end).firstOrNull { it.type == "ipco" } ?: return@runCatching null
        boxes(bytes, ipco.start, ipco.end).filter { it.type == "colr" && it.end - it.start > 4 }.firstNotNullOfOrNull { colr ->
            val kind = String(bytes, colr.start, 4, Charsets.ISO_8859_1)
            if (kind == "prof" || kind == "rICC") bytes.copyOfRange(colr.start + 4, colr.end) else null
        }
    }.getOrNull()

    /** The boxes between [from] and [to], each with the range of its contents. */
    private fun boxes(b: ByteArray, from: Int, to: Int): List<Box> {
        val list = mutableListOf<Box>()
        var i = from
        while (i + 8 <= to) {
            var size = ByteBuffer.wrap(b, i, 4).int.toLong() and 0xFFFFFFFFL
            val type = String(b, i + 4, 4, Charsets.ISO_8859_1)
            var header = 8
            when (size) {
                1L -> { size = ByteBuffer.wrap(b, i + 8, 8).long; header = 16 }
                0L -> size = (to - i).toLong() // runs to the end
            }
            require(size >= header && i + size <= to) { "Malformed HEIF box" }
            list += Box(type, i + header, (i + size).toInt())
            i += size.toInt()
        }
        return list
    }
}
