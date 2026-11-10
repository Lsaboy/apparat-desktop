package android.media

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import com.omniforge.apparat.desktop.platform.DesktopPaths
import com.omniforge.apparat.desktop.platform.Ffmpeg
import com.omniforge.apparat.desktop.platform.MediaProbe
import com.omniforge.apparat.desktop.platform.SkiaImages
import kotlinx.coroutines.runBlocking
import java.io.File
import java.util.Locale

/** Desktop stand-in for android.media.MediaMetadataRetriever, answering from ffprobe (frames from FFmpeg). */
class MediaMetadataRetriever : AutoCloseable {
    private var probe: MediaProbe? = null
    private var source: File? = null

    fun setDataSource(context: Context, uri: Uri) = setDataSource(uri.file)

    fun setDataSource(path: String) = setDataSource(File(path))

    fun setDataSource(file: File) {
        source = file
        probe = MediaProbe.of(file) ?: throw IllegalArgumentException("Could not read media: ${file.name}")
    }

    fun extractMetadata(keyCode: Int): String? {
        val p = probe ?: return null
        return when (keyCode) {
            METADATA_KEY_DURATION -> (p.durationSec * 1000).toLong().toString()
            METADATA_KEY_VIDEO_WIDTH -> p.width.takeIf { p.hasVideo }?.toString()
            METADATA_KEY_VIDEO_HEIGHT -> p.height.takeIf { p.hasVideo }?.toString()
            METADATA_KEY_VIDEO_ROTATION -> p.rotation.toString()
            METADATA_KEY_BITRATE -> p.bitrate?.toString()
            METADATA_KEY_HAS_VIDEO -> if (p.hasVideo) "yes" else null
            METADATA_KEY_HAS_AUDIO -> if (p.hasAudio) "yes" else null
            METADATA_KEY_MIMETYPE -> source?.let { com.omniforge.apparat.desktop.platform.MimeTypes.forName(it.name) }
            else -> null
        }
    }

    /** The frame at [timeUs], upright. [option] is ignored: FFmpeg always seeks to the exact frame. */
    fun getFrameAtTime(timeUs: Long, option: Int = OPTION_CLOSEST): Bitmap? = frame(timeUs, null)

    /** The frame at [timeUs], scaled to fit inside [dstWidth] x [dstHeight] keeping its shape. */
    fun getScaledFrameAtTime(timeUs: Long, option: Int, dstWidth: Int, dstHeight: Int): Bitmap? =
        frame(timeUs, "scale=w=$dstWidth:h=$dstHeight:force_original_aspect_ratio=decrease")

    private fun frame(timeUs: Long, filter: String?): Bitmap? {
        val file = source ?: throw IllegalStateException("setDataSource wasn't called")
        if (probe?.hasVideo != true) return null
        val out = File(DesktopPaths.cacheDir, "work_frame_${System.nanoTime()}.png")
        return try {
            val seek = String.format(Locale.ROOT, "%.3f", timeUs.coerceAtLeast(0L) / 1_000_000.0)
            val vf = filter?.let { listOf("-vf", it) }.orEmpty()
            runBlocking { Ffmpeg.run(listOf("-ss", seek, "-i", file.absolutePath, "-frames:v", "1", "-an") + vf + out.absolutePath) }
            out.takeIf { it.length() > 0 }?.let { SkiaImages.decode(it.readBytes()) }
        } catch (e: Exception) {
            null
        } finally {
            out.delete()
        }
    }

    fun release() {
        probe = null
    }

    override fun close() = release()

    companion object {
        const val METADATA_KEY_DURATION = 9
        const val METADATA_KEY_MIMETYPE = 12
        const val METADATA_KEY_HAS_AUDIO = 16
        const val METADATA_KEY_HAS_VIDEO = 17
        const val METADATA_KEY_VIDEO_WIDTH = 18
        const val METADATA_KEY_VIDEO_HEIGHT = 19
        const val METADATA_KEY_BITRATE = 20
        const val METADATA_KEY_VIDEO_ROTATION = 24
        const val OPTION_PREVIOUS_SYNC = 0
        const val OPTION_NEXT_SYNC = 1
        const val OPTION_CLOSEST_SYNC = 2
        const val OPTION_CLOSEST = 3
    }
}
