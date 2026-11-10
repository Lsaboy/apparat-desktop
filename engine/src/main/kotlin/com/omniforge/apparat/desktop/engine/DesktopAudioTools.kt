package com.omniforge.apparat.desktop.engine

import android.content.Context
import android.net.Uri
import com.omniforge.apparat.core.util.FileUtils
import com.omniforge.apparat.desktop.platform.Ffmpeg
import com.omniforge.apparat.desktop.platform.MediaProbe
import kotlinx.coroutines.CancellationException
import java.io.File
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** A stretch of silence found by FFmpeg's silencedetect, in seconds. */
data class Silence(val start: Double, val end: Double)

/** Parts of a split, zipped. */
data class AudioSplit(val zip: File, val parts: Int)

/**
 * Desktop-only Audio Cut & Join: trim, join, and split at set times or at silences. With no
 * output format the source codec is kept (stream copy, no quality loss) where the container
 * allows it. Same conventions as [DesktopMediaTools].
 */
object DesktopAudioTools {

    /** Split at silence won't make more parts than this (a too-sensitive setting, not a real split). */
    const val MAX_PARTS = 500

    /** Used when the source codec can't be copied into an audio file (e.g. a video's PCM in MOV). */
    private val FALLBACK = AudioConvertFormat.MP3
    private const val KBPS = 192

    private suspend fun <T> catching(block: suspend () -> T): Result<T> = try {
        Result.success(block())
    } catch (c: CancellationException) {
        throw c
    } catch (t: Throwable) {
        Result.failure(t)
    }

    private fun probe(uri: Uri): MediaProbe {
        val p = MediaProbe.of(uri.file) ?: throw IllegalStateException("${uri.file.name} can't be read (it may be damaged).")
        if (!p.hasAudio) throw IllegalStateException("${uri.file.name} has no sound.")
        return p
    }

    private fun fmt(v: Double) = String.format(Locale.ROOT, "%.4f", v)

    /** File extension that can hold [codec] copied as is, or null if it must be re-encoded. */
    internal fun copyExtension(codec: String?): String? = when (codec) {
        "mp3" -> ".mp3"
        "aac", "alac" -> ".m4a"
        "opus" -> ".opus"
        "vorbis" -> ".ogg"
        "flac" -> ".flac"
        "pcm_s16le", "pcm_s24le", "pcm_s32le", "pcm_f32le", "pcm_u8" -> ".wav"
        else -> null
    }

    /**
     * Codec options and extension: [format] if given, else [source]'s codec, else [FALLBACK]. Lossy
     * codecs are stream-copied (cuts land on a frame, ~25 ms); lossless ones are re-encoded to the
     * same codec, which loses nothing and cuts on the exact sample.
     */
    private fun output(source: MediaProbe, format: AudioConvertFormat?): Pair<List<String>, String> {
        if (format == null) copyExtension(source.audioCodec)?.let { ext ->
            val codec = source.audioCodec!!
            val lossless = codec == "flac" || codec == "alac" || codec.startsWith("pcm_")
            return listOf("-c:a", if (lossless) codec else "copy") to ext
        }
        val f = format ?: FALLBACK
        return DesktopMediaTools.audioCodecArgs(f, KBPS) to f.extension
    }

    private suspend fun runInto(args: List<String>, output: File, duration: Double, onProgress: (Float) -> Unit) {
        try {
            Ffmpeg.run(args + output.absolutePath, duration, onProgress = onProgress)
            check(output.isFile && output.length() > 0) { "FFmpeg produced no output." }
        } catch (t: Throwable) {
            output.delete()
            throw t
        }
    }

    /** Writes [start]..[end] of [source]'s first audio track into [output]. */
    private suspend fun cut(source: File, start: Double, end: Double, codec: List<String>, output: File, onProgress: (Float) -> Unit) {
        runInto(
            listOf("-ss", fmt(start), "-i", source.absolutePath, "-t", fmt(end - start), "-map", "0:a:0", "-vn", "-sn", "-dn", "-map_metadata", "0") + codec,
            output, end - start, onProgress
        )
    }

    // ---------------------------------------------------------------- trim

    /** Keeps [startSec]..[endSec] of [uri]. [format] null keeps the source codec (no re-encoding). */
    suspend fun trimAudio(
        context: Context,
        uri: Uri,
        startSec: Double,
        endSec: Double,
        format: AudioConvertFormat? = null,
        onProgress: (Float, String) -> Unit = { _, _ -> }
    ): Result<File> = catching {
        val src = probe(uri)
        val start = startSec.coerceIn(0.0, src.durationSec)
        val end = endSec.coerceIn(0.0, src.durationSec)
        if (end - start < 0.05) throw IllegalArgumentException("The end must be after the start.")
        val (codec, ext) = output(src, format)
        val out = FileUtils.createTempOutputFile(context, "trimmed", ext)
        onProgress(0f, "Trimming...")
        cut(uri.file, start, end, codec, out) { p -> onProgress(p, "Trimming... ${(p * 100).toInt()}%") }
        out
    }

    // ---------------------------------------------------------------- join

    /** True when [clips] can be joined by copying: one codec, sample rate, channel count and container. */
    fun canJoinLosslessly(clips: List<MediaProbe>): Boolean {
        val first = clips.firstOrNull() ?: return false
        if (copyExtension(first.audioCodec) == null) return false
        return clips.all {
            !it.hasVideo && it.audioCodec == first.audioCodec && it.audioSampleRate == first.audioSampleRate &&
                it.audioChannels == first.audioChannels && it.formatName == first.formatName
        }
    }

    private fun concatPath(file: File): String = file.absolutePath.replace('\\', '/').replace("'", "'\\''")

    /**
     * Joins [uris] in order. Files from the same source (same codec, rate and channels) are joined
     * without re-encoding when [format] is null; otherwise everything is resampled to 48 kHz stereo
     * and encoded to [format] (MP3 if null).
     */
    suspend fun joinAudio(
        context: Context,
        uris: List<Uri>,
        format: AudioConvertFormat? = null,
        onProgress: (Float, String) -> Unit = { _, _ -> }
    ): Result<Pair<File, JoinMode>> = catching {
        if (uris.size < 2) throw IllegalArgumentException("Pick at least two audio files to join.")
        val clips = uris.map { probe(it) }
        val total = clips.sumOf { it.durationSec }

        if (format == null && canJoinLosslessly(clips)) {
            val out = FileUtils.createTempOutputFile(context, "joined", copyExtension(clips.first().audioCodec)!!)
            val list = File(context.cacheDir, "join_${System.nanoTime()}.txt")
            try {
                list.writeText("ffconcat version 1.0\n" + uris.joinToString("") { "file '${concatPath(it.file)}'\n" })
                onProgress(0f, "Joining (no re-encoding)...")
                runInto(
                    listOf("-f", "concat", "-safe", "0", "-i", list.absolutePath, "-map", "0:a:0", "-c", "copy"),
                    out, total
                ) { p -> onProgress(p, "Joining... ${(p * 100).toInt()}%") }
            } finally {
                list.delete()
            }
            return@catching out to JoinMode.LOSSLESS
        }

        val f = format ?: FALLBACK
        val out = FileUtils.createTempOutputFile(context, "joined", f.extension)
        val inputs = uris.flatMap { listOf("-i", it.file.absolutePath) }
        val graph = uris.indices.joinToString("") { "[$it:a:0]aresample=48000,aformat=sample_fmts=fltp:channel_layouts=stereo[a$it];" } +
            uris.indices.joinToString("") { "[a$it]" } + "concat=n=${uris.size}:v=0:a=1[a]"
        onProgress(0f, "Joining...")
        runInto(
            inputs + listOf("-filter_complex", graph, "-map", "[a]", "-map_metadata", "0") + DesktopMediaTools.audioCodecArgs(f, KBPS),
            out, total
        ) { p -> onProgress(p, "Joining and converting... ${(p * 100).toInt()}%") }
        out to JoinMode.REENCODED
    }

    // ---------------------------------------------------------------- split

    /** Parts between [cuts] (seconds, any order), from 0 to [duration]. Cuts at the very ends are ignored. */
    internal fun segmentsFrom(cuts: List<Double>, duration: Double): List<Pair<Double, Double>> {
        val inside = cuts.filter { it > 0.05 && it < duration - 0.05 }.sorted()
        val edges = listOf(0.0) + inside + duration
        return edges.zipWithNext().filter { (a, b) -> b - a >= 0.05 }
    }

    /** Silences from silencedetect's log lines. A silence still open at the end runs to [duration]. */
    internal fun parseSilences(log: List<String>, duration: Double): List<Silence> {
        val number = Regex("""-?\d+(?:\.\d+)?""")
        val found = mutableListOf<Silence>()
        var start: Double? = null
        for (line in log) {
            if ("silence_start:" in line) {
                start = number.find(line.substringAfter("silence_start:"))?.value?.toDouble()
            } else if ("silence_end:" in line) {
                val end = number.find(line.substringAfter("silence_end:"))?.value?.toDouble() ?: continue
                found += Silence((start ?: 0.0).coerceAtLeast(0.0), end)
                start = null
            }
        }
        start?.let { if (it < duration) found += Silence(it.coerceAtLeast(0.0), duration) }
        return found
    }

    /** Cut points for split at silence: the middle of every silence that has sound on both sides. */
    internal fun silenceCuts(silences: List<Silence>, duration: Double): List<Double> =
        silences.filter { it.start > 0.05 && it.end < duration - 0.05 }.map { (it.start + it.end) / 2 }

    /** Finds silences quieter than [noiseDb] lasting at least [minSilenceSec]. */
    suspend fun findSilences(
        uri: Uri,
        noiseDb: Int = -35,
        minSilenceSec: Double = 0.5,
        onProgress: (Float) -> Unit = {}
    ): Result<List<Silence>> = catching {
        val src = probe(uri)
        val log = mutableListOf<String>()
        Ffmpeg.run(
            listOf("-i", uri.file.absolutePath, "-map", "0:a:0", "-vn", "-af", "silencedetect=noise=${noiseDb}dB:d=${fmt(minSilenceSec)}", "-f", "null", "-"),
            src.durationSec,
            onLog = { line -> if ("silence_" in line) synchronized(log) { log += line } },
            onProgress = onProgress
        )
        parseSilences(synchronized(log) { log.toList() }, src.durationSec)
    }

    /** Splits [uri] at [cutsSec] into a ZIP of parts. */
    suspend fun splitAudioAtTimes(
        context: Context,
        uri: Uri,
        cutsSec: List<Double>,
        format: AudioConvertFormat? = null,
        onProgress: (Float, String) -> Unit = { _, _ -> }
    ): Result<AudioSplit> = catching {
        val src = probe(uri)
        val parts = segmentsFrom(cutsSec, src.durationSec)
        if (parts.size < 2) throw IllegalArgumentException("Add a split point between the start and the end.")
        splitInto(context, uri, src, parts, format, 0f, onProgress)
    }

    /**
     * Splits [uri] wherever it is quieter than [noiseDb] for at least [minSilenceSec], cutting in
     * the middle of each silence, into a ZIP of parts.
     */
    suspend fun splitAudioAtSilence(
        context: Context,
        uri: Uri,
        noiseDb: Int = -35,
        minSilenceSec: Double = 0.5,
        format: AudioConvertFormat? = null,
        onProgress: (Float, String) -> Unit = { _, _ -> }
    ): Result<AudioSplit> = catching {
        val src = probe(uri)
        onProgress(0f, "Listening for silences...")
        val silences = findSilences(uri, noiseDb, minSilenceSec) { p ->
            onProgress(p * 0.3f, "Listening for silences... ${(p * 100).toInt()}%")
        }.getOrThrow()
        val parts = segmentsFrom(silenceCuts(silences, src.durationSec), src.durationSec)
        if (parts.size < 2) {
            throw IllegalStateException("No silence of ${fmtShort(minSilenceSec)} s or longer below $noiseDb dB. Try a shorter silence or a higher level.")
        }
        if (parts.size > MAX_PARTS) {
            throw IllegalStateException("That would make ${parts.size} parts. Try a longer silence or a lower level.")
        }
        splitInto(context, uri, src, parts, format, 0.3f, onProgress)
    }

    private fun fmtShort(v: Double) = String.format(Locale.ROOT, "%.1f", v)

    private suspend fun splitInto(
        context: Context,
        uri: Uri,
        src: MediaProbe,
        parts: List<Pair<Double, Double>>,
        format: AudioConvertFormat?,
        progressStart: Float,
        onProgress: (Float, String) -> Unit
    ): AudioSplit {
        val (codec, ext) = output(src, format)
        val base = uri.file.nameWithoutExtension.ifBlank { "audio" }
        val digits = parts.size.toString().length.coerceAtLeast(2)
        val work = File(context.cacheDir, "split_${System.nanoTime()}").apply { mkdirs() }
        val zip = FileUtils.createTempOutputFile(context, "split", ".zip")
        try {
            val total = parts.sumOf { (a, b) -> b - a }
            var done = 0.0
            ZipOutputStream(zip.outputStream().buffered()).use { out ->
                parts.forEachIndexed { i, (start, end) ->
                    val name = "${base}_${(i + 1).toString().padStart(digits, '0')}$ext"
                    val part = File(work, name)
                    cut(uri.file, start, end, codec, part) { p ->
                        val overall = ((done + p * (end - start)) / total).toFloat()
                        onProgress(progressStart + (1 - progressStart) * overall, "Part ${i + 1} of ${parts.size}...")
                    }
                    out.putNextEntry(ZipEntry(name))
                    part.inputStream().use { it.copyTo(out) }
                    out.closeEntry()
                    part.delete()
                    done += end - start
                }
            }
            return AudioSplit(zip, parts.size)
        } catch (t: Throwable) {
            zip.delete()
            throw t
        } finally {
            work.deleteRecursively()
        }
    }
}
