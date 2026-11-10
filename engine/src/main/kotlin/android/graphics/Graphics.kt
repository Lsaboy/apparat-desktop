package android.graphics

import com.omniforge.apparat.desktop.platform.SkiaImages
import java.io.OutputStream

/**
 * Desktop stand-in for android.graphics.Bitmap: non-premultiplied ARGB pixels in an [IntArray].
 * Encoding goes through Skia (JPEG/PNG/WEBP), like the Android original.
 */
class Bitmap private constructor(val width: Int, val height: Int, internal var data: IntArray, val config: Config) {

    enum class Config { ARGB_8888, RGB_565, ALPHA_8, HARDWARE, RGBA_F16 }

    enum class CompressFormat { JPEG, PNG, WEBP, WEBP_LOSSY, WEBP_LOSSLESS }

    var isRecycled: Boolean = false
        private set

    /** The raw pixel array (row by row, ARGB). */
    val pixels: IntArray get() = data

    fun recycle() {
        isRecycled = true
    }

    fun hasAlpha(): Boolean {
        for (p in data) if ((p ushr 24) != 0xFF) return true
        return false
    }

    /** Desktop bitmaps always keep their alpha; [hasAlpha] looks at the pixels. */
    fun setHasAlpha(hasAlpha: Boolean) {}

    /** As on Android for ARGB_8888: four bytes a pixel. */
    val byteCount: Int get() = width * height * 4

    fun getPixel(x: Int, y: Int): Int = data[y * width + x]

    fun setPixel(x: Int, y: Int, color: Int) {
        data[y * width + x] = color
    }

    fun getPixels(out: IntArray, offset: Int, stride: Int, x: Int, y: Int, w: Int, h: Int) {
        for (row in 0 until h) System.arraycopy(data, (y + row) * width + x, out, offset + row * stride, w)
    }

    fun setPixels(src: IntArray, offset: Int, stride: Int, x: Int, y: Int, w: Int, h: Int) {
        for (row in 0 until h) System.arraycopy(src, offset + row * stride, data, (y + row) * width + x, w)
    }

    fun eraseColor(color: Int) = data.fill(color)

    fun copy(config: Config, isMutable: Boolean): Bitmap = Bitmap(width, height, data.copyOf(), config)

    /** Writes the bitmap as [format]. [quality] (0-100) applies to JPEG and lossy WEBP. */
    fun compress(format: CompressFormat, quality: Int, stream: OutputStream): Boolean = runCatching {
        stream.write(SkiaImages.encode(this, format, quality))
        true
    }.getOrDefault(false)

    companion object {
        @JvmStatic
        fun createBitmap(width: Int, height: Int, config: Config): Bitmap {
            require(width > 0 && height > 0) { "width and height must be > 0" }
            return Bitmap(width, height, IntArray(width * height), config)
        }

        @JvmStatic
        fun createBitmap(pixels: IntArray, width: Int, height: Int, config: Config): Bitmap =
            Bitmap(width, height, pixels.copyOf(width * height), config)

        /** The [width] × [height] area of [source] at ([x], [y]), as a new bitmap. */
        @JvmStatic
        fun createBitmap(source: Bitmap, x: Int, y: Int, width: Int, height: Int): Bitmap {
            require(x >= 0 && y >= 0 && width > 0 && height > 0 && x + width <= source.width && y + height <= source.height) {
                "x + width and y + height must be inside the bitmap"
            }
            val out = IntArray(width * height)
            source.getPixels(out, 0, width, x, y, width, height)
            return Bitmap(width, height, out, source.config)
        }

        /** Wraps [pixels] without copying. */
        @JvmStatic
        fun wrap(pixels: IntArray, width: Int, height: Int): Bitmap = Bitmap(width, height, pixels, Config.ARGB_8888)

        @JvmStatic
        fun createScaledBitmap(src: Bitmap, dstWidth: Int, dstHeight: Int, filter: Boolean): Bitmap =
            if (src.width == dstWidth && src.height == dstHeight) src else SkiaImages.scale(src, dstWidth, dstHeight)
    }
}

/** Desktop stand-in for android.graphics.Canvas over a [Bitmap] (only what the app uses). */
class Canvas(private val bitmap: Bitmap) {
    fun drawColor(color: Int) {
        val a = color ushr 24
        if (a == 0xFF) { bitmap.eraseColor(color); return }
        val d = bitmap.pixels
        for (i in d.indices) d[i] = Color.blend(color, d[i])
    }

    fun drawBitmap(src: Bitmap, left: Float, top: Float, paint: Paint?) {
        val dst = bitmap.pixels
        val sp = src.pixels
        val ox = left.toInt()
        val oy = top.toInt()
        val filter = paint?.colorFilter
        for (y in 0 until src.height) {
            val dy = y + oy
            if (dy < 0 || dy >= bitmap.height) continue
            for (x in 0 until src.width) {
                val dx = x + ox
                if (dx < 0 || dx >= bitmap.width) continue
                var c = sp[y * src.width + x]
                if (filter != null) c = filter.apply(c)
                val di = dy * bitmap.width + dx
                dst[di] = Color.blend(c, dst[di])
            }
        }
    }

    /** A dot of [radius] around ([cx], [cy]), filled or as a ring of [Paint.strokeWidth]. */
    fun drawCircle(cx: Float, cy: Float, radius: Float, paint: Paint) {
        val half = if (paint.style == Paint.Style.STROKE) paint.strokeWidth / 2 else 0f
        val outer = radius + half
        fill(paint, cx - outer, cy - outer, cx + outer, cy + outer) { x, y ->
            val d = kotlin.math.hypot(x - cx, y - cy)
            if (paint.style == Paint.Style.STROKE) half - kotlin.math.abs(d - radius) else radius - d
        }
    }

    /**
     * [path]'s lines stroked [Paint.strokeWidth] wide with round caps and joins (the only kind the
     * app draws), or its outline filled when the paint is FILL.
     */
    fun drawPath(path: Path, paint: Paint) {
        val pts = path.points
        if (pts.isEmpty()) return
        if (paint.style != Paint.Style.STROKE) {
            if (pts.size == 1) return
            drawPolygon(pts, paint)
            return
        }
        val r = paint.strokeWidth / 2
        val minX = pts.minOf { it.first } - r; val maxX = pts.maxOf { it.first } + r
        val minY = pts.minOf { it.second } - r; val maxY = pts.maxOf { it.second } + r
        fill(paint, minX, minY, maxX, maxY) { x, y ->
            var best = Float.MAX_VALUE
            if (pts.size == 1) best = kotlin.math.hypot(x - pts[0].first, y - pts[0].second)
            for (i in 1 until pts.size) best = minOf(best, segmentDistance(x, y, pts[i - 1], pts[i]))
            r - best
        }
    }

    private fun drawPolygon(pts: List<Pair<Float, Float>>, paint: Paint) {
        fill(paint, pts.minOf { it.first }, pts.minOf { it.second }, pts.maxOf { it.first }, pts.maxOf { it.second }) { x, y ->
            var inside = false
            var j = pts.size - 1
            for (i in pts.indices) {
                val (xi, yi) = pts[i]
                val (xj, yj) = pts[j]
                if ((yi > y) != (yj > y) && x < (xj - xi) * (y - yi) / (yj - yi) + xi) inside = !inside
                j = i
            }
            if (inside) 1f else 0f
        }
    }

    private fun segmentDistance(x: Float, y: Float, a: Pair<Float, Float>, b: Pair<Float, Float>): Float {
        val dx = b.first - a.first
        val dy = b.second - a.second
        val len2 = dx * dx + dy * dy
        val t = if (len2 == 0f) 0f else (((x - a.first) * dx + (y - a.second) * dy) / len2).coerceIn(0f, 1f)
        return kotlin.math.hypot(x - (a.first + t * dx), y - (a.second + t * dy))
    }

    /**
     * Blends [Paint.color] into the pixels in the box, each covered by how far inside the shape its
     * centre is ([inside] gives that distance in pixels; half a pixel either side is antialiased).
     */
    private inline fun fill(paint: Paint, left: Float, top: Float, right: Float, bottom: Float, inside: (Float, Float) -> Float) {
        val d = bitmap.pixels
        val x0 = kotlin.math.floor(left - 1).toInt().coerceAtLeast(0)
        val y0 = kotlin.math.floor(top - 1).toInt().coerceAtLeast(0)
        val x1 = kotlin.math.ceil(right + 1).toInt().coerceAtMost(bitmap.width - 1)
        val y1 = kotlin.math.ceil(bottom + 1).toInt().coerceAtMost(bitmap.height - 1)
        val alpha = paint.color ushr 24
        for (y in y0..y1) {
            for (x in x0..x1) {
                val distance = inside(x + 0.5f, y + 0.5f)
                val coverage = if (paint.isAntiAlias) (distance + 0.5f).coerceIn(0f, 1f) else if (distance >= 0f) 1f else 0f
                if (coverage <= 0f) continue
                val a = (alpha * coverage + 0.5f).toInt()
                val i = y * bitmap.width + x
                d[i] = Color.blend((a shl 24) or (paint.color and 0xFFFFFF), d[i])
            }
        }
    }
}

class Paint(flags: Int = 0) {
    enum class Style { FILL, STROKE, FILL_AND_STROKE }
    enum class Cap { BUTT, ROUND, SQUARE }
    enum class Join { MITER, ROUND, BEVEL }

    var colorFilter: ColorMatrixColorFilter? = null
    var isAntiAlias: Boolean = flags and ANTI_ALIAS_FLAG != 0
    var isFilterBitmap: Boolean = true
    var color: Int = Color.BLACK
    var style: Style = Style.FILL
    var strokeWidth: Float = 0f
    var strokeCap: Cap = Cap.BUTT
    var strokeJoin: Join = Join.MITER

    companion object {
        const val ANTI_ALIAS_FLAG = 1
        const val FILTER_BITMAP_FLAG = 2
    }
}

/** Straight lines only, which is all the app draws. */
class Path {
    internal val points = mutableListOf<Pair<Float, Float>>()

    fun moveTo(x: Float, y: Float) {
        points.clear()
        points += x to y
    }

    fun lineTo(x: Float, y: Float) {
        if (points.isEmpty()) points += 0f to 0f
        points += x to y
    }

    fun reset() = points.clear()
}

object BitmapFactory {
    /** The image at [pathName], or null if it can't be read. */
    @JvmStatic
    fun decodeFile(pathName: String): Bitmap? =
        runCatching { SkiaImages.decode(java.io.File(pathName).readBytes()) }.getOrNull()
}

/** 4x5 colour matrix, same layout and semantics as android.graphics.ColorMatrix. */
class ColorMatrix(values: FloatArray? = null) {
    val array: FloatArray = values?.copyOf(20) ?: floatArrayOf(
        1f, 0f, 0f, 0f, 0f,
        0f, 1f, 0f, 0f, 0f,
        0f, 0f, 1f, 0f, 0f,
        0f, 0f, 0f, 1f, 0f
    )

    fun setSaturation(sat: Float) {
        val invSat = 1 - sat
        val r = 0.213f * invSat
        val g = 0.715f * invSat
        val b = 0.072f * invSat
        val m = floatArrayOf(
            r + sat, g, b, 0f, 0f,
            r, g + sat, b, 0f, 0f,
            r, g, b + sat, 0f, 0f,
            0f, 0f, 0f, 1f, 0f
        )
        m.copyInto(array)
    }

    /** this = [post] × this */
    fun postConcat(post: ColorMatrix) {
        val a = post.array
        val b = array.copyOf()
        val out = FloatArray(20)
        for (row in 0 until 4) {
            for (col in 0 until 5) {
                var v = 0f
                for (k in 0 until 4) v += a[row * 5 + k] * b[k * 5 + col]
                if (col == 4) v += a[row * 5 + 4]
                out[row * 5 + col] = v
            }
        }
        out.copyInto(array)
    }
}

class ColorMatrixColorFilter(matrix: ColorMatrix) {
    private val m = matrix.array.copyOf()

    fun apply(color: Int): Int {
        val a = (color ushr 24) and 0xFF
        val r = (color shr 16) and 0xFF
        val g = (color shr 8) and 0xFF
        val b = color and 0xFF
        fun ch(i: Int): Int = (m[i] * r + m[i + 1] * g + m[i + 2] * b + m[i + 3] * a + m[i + 4]).toInt().coerceIn(0, 255)
        return (ch(15) shl 24) or (ch(0) shl 16) or (ch(5) shl 8) or ch(10)
    }
}

class RectF(var left: Float = 0f, var top: Float = 0f, var right: Float = 0f, var bottom: Float = 0f)

object Color {
    const val BLACK: Int = 0xFF000000.toInt()
    const val WHITE: Int = 0xFFFFFFFF.toInt()
    const val GRAY: Int = 0xFF888888.toInt()
    const val DKGRAY: Int = 0xFF444444.toInt()
    const val LTGRAY: Int = 0xFFCCCCCC.toInt()
    const val RED: Int = 0xFFFF0000.toInt()
    const val GREEN: Int = 0xFF00FF00.toInt()
    const val BLUE: Int = 0xFF0000FF.toInt()
    const val TRANSPARENT: Int = 0

    @JvmStatic fun alpha(color: Int): Int = color ushr 24
    @JvmStatic fun red(color: Int): Int = (color shr 16) and 0xFF
    @JvmStatic fun green(color: Int): Int = (color shr 8) and 0xFF
    @JvmStatic fun blue(color: Int): Int = color and 0xFF
    @JvmStatic fun rgb(r: Int, g: Int, b: Int): Int = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    @JvmStatic fun argb(a: Int, r: Int, g: Int, b: Int): Int = (a shl 24) or (r shl 16) or (g shl 8) or b

    /** "#RRGGBB" or "#AARRGGBB"; throws IllegalArgumentException like Android. */
    @JvmStatic
    fun parseColor(colorString: String): Int {
        if (colorString.startsWith("#")) {
            val hex = colorString.substring(1)
            val v = hex.toLongOrNull(16) ?: throw IllegalArgumentException("Unknown color")
            return when (hex.length) {
                6 -> (v or 0xFF000000L).toInt()
                8 -> v.toInt()
                else -> throw IllegalArgumentException("Unknown color")
            }
        }
        return when (colorString.lowercase()) {
            "black" -> BLACK; "white" -> WHITE; "gray", "grey" -> GRAY; "red" -> RED
            "green" -> GREEN; "blue" -> BLUE; "transparent" -> TRANSPARENT
            else -> throw IllegalArgumentException("Unknown color")
        }
    }

    /** Source-over blend of [src] onto [dst] (both non-premultiplied ARGB). */
    internal fun blend(src: Int, dst: Int): Int {
        val sa = src ushr 24
        if (sa == 0xFF) return src
        if (sa == 0) return dst
        val da = dst ushr 24
        val outA = sa + da * (255 - sa) / 255
        if (outA == 0) return 0
        fun mix(s: Int, d: Int): Int = ((s * sa + d * da * (255 - sa) / 255) / outA).coerceIn(0, 255)
        return (outA shl 24) or
            (mix((src shr 16) and 0xFF, (dst shr 16) and 0xFF) shl 16) or
            (mix((src shr 8) and 0xFF, (dst shr 8) and 0xFF) shl 8) or
            mix(src and 0xFF, dst and 0xFF)
    }
}
