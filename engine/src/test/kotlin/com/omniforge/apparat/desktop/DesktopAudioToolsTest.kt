package com.omniforge.apparat.desktop

import android.content.Context
import com.omniforge.apparat.desktop.engine.AudioConvertFormat
import com.omniforge.apparat.desktop.engine.DesktopAudioTools
import com.omniforge.apparat.desktop.engine.JoinMode
import com.omniforge.apparat.desktop.engine.Silence
import com.omniforge.apparat.desktop.platform.MediaProbe
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.zip.ZipFile

class DesktopAudioToolsTest {
    private val ctx = Context.app

    @Test fun segmentsIgnoreCutsAtTheEnds() {
        assertEquals(listOf(0.0 to 2.0, 2.0 to 5.0, 5.0 to 10.0), DesktopAudioTools.segmentsFrom(listOf(5.0, 2.0, 0.0, 10.0, 9.99), 10.0))
        assertEquals(listOf(0.0 to 10.0), DesktopAudioTools.segmentsFrom(emptyList(), 10.0))
    }

    @Test fun silencesAreParsedFromTheLog() {
        val log = listOf(
            "[Parsed_silencedetect_0 @ 0x1] silence_start: -0.01",
            "[Parsed_silencedetect_0 @ 0x1] silence_end: 0.8 | silence_duration: 0.81",
            "size=N/A time=00:00:03.00",
            "[Parsed_silencedetect_0 @ 0x1] silence_start: 2",
            "[Parsed_silencedetect_0 @ 0x1] silence_end: 3.500023 | silence_duration: 1.500023",
            "[Parsed_silencedetect_0 @ 0x1] silence_start: 9.5"
        )
        val s = DesktopAudioTools.parseSilences(log, 10.0)
        assertEquals(listOf(Silence(0.0, 0.8), Silence(2.0, 3.500023), Silence(9.5, 10.0)), s)
        // Leading and trailing silences aren't cut points.
        val cuts = DesktopAudioTools.silenceCuts(s, 10.0)
        assertEquals(1, cuts.size); assertEquals(2.75, cuts[0], 0.001)
    }

    @Test fun trimKeepsTheCodec() = runBlocking {
        val out = DesktopAudioTools.trimAudio(ctx, TestMedia.uri(TestMedia.gapMp3), 1.0, 4.0).getOrThrow()
        assertEquals("mp3", out.extension)
        val p = MediaProbe.of(out)!!
        assertEquals("mp3", p.audioCodec); assertEquals(3.0, p.durationSec, 0.1)
    }

    @Test fun trimFromVideoToChosenFormat() = runBlocking {
        val out = DesktopAudioTools.trimAudio(ctx, TestMedia.uri(TestMedia.mp4), 0.5, 2.5, AudioConvertFormat.FLAC).getOrThrow()
        val p = MediaProbe.of(out)!!
        assertEquals("flac", p.audioCodec); assertTrue(!p.hasVideo); assertEquals(2.0, p.durationSec, 0.1)
    }

    @Test fun matchingFilesJoinLosslessly() = runBlocking {
        val mp3 = TestMedia.uri(TestMedia.gapMp3)
        val (out, mode) = DesktopAudioTools.joinAudio(ctx, listOf(mp3, mp3)).getOrThrow()
        assertEquals(JoinMode.LOSSLESS, mode); assertEquals("mp3", out.extension)
        assertEquals(11.0, MediaProbe.of(out)!!.durationSec, 0.2)
    }

    @Test fun differentFilesJoinByReencoding() = runBlocking {
        val (out, mode) = DesktopAudioTools.joinAudio(
            ctx, listOf(TestMedia.uri(TestMedia.gapWav), TestMedia.uri(TestMedia.monoFlac), TestMedia.uri(TestMedia.mp4)), AudioConvertFormat.M4A
        ).getOrThrow()
        assertEquals(JoinMode.REENCODED, mode); assertEquals("m4a", out.extension)
        val p = MediaProbe.of(out)!!
        assertEquals("aac", p.audioCodec); assertEquals(2, p.audioChannels); assertEquals(10.5, p.durationSec, 0.2)
    }

    @Test fun splitAtTimesMakesNumberedParts() = runBlocking {
        val split = DesktopAudioTools.splitAudioAtTimes(ctx, TestMedia.uri(TestMedia.gapWav), listOf(1.0, 4.0)).getOrThrow()
        assertEquals(3, split.parts)
        assertEquals(listOf("gap_01.wav", "gap_02.wav", "gap_03.wav"), entries(split.zip).map { it.name })
        assertEquals(listOf(1.0, 3.0, 1.5), entries(split.zip).map { MediaProbe.of(it)!!.durationSec }.map { Math.round(it * 10) / 10.0 })
    }

    @Test fun splitAtSilenceCutsInTheGap() = runBlocking {
        val split = DesktopAudioTools.splitAudioAtSilence(ctx, TestMedia.uri(TestMedia.gapMp3)).getOrThrow()
        assertEquals(2, split.parts)
        val parts = entries(split.zip)
        assertEquals(listOf("gap_01.mp3", "gap_02.mp3"), parts.map { it.name })
        parts.forEach { assertEquals(2.75, MediaProbe.of(it)!!.durationSec, 0.15) }
    }

    @Test fun splitAtSilenceExplainsWhenThereIsNone() = runBlocking {
        val r = DesktopAudioTools.splitAudioAtSilence(ctx, TestMedia.uri(TestMedia.gapWav), minSilenceSec = 3.0)
        assertTrue(r.exceptionOrNull()?.message.orEmpty().startsWith("No silence"))
    }

    private fun entries(zip: File): List<File> {
        val dir = File(zip.parentFile, zip.nameWithoutExtension + "_x").apply { deleteRecursively(); mkdirs() }
        ZipFile(zip).use { z ->
            return z.entries().toList().map { e -> File(dir, e.name).also { f -> z.getInputStream(e).use { i -> f.outputStream().use { i.copyTo(it) } } } }
        }
    }
}
