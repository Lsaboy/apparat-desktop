package com.omniforge.apparat.desktop

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ImageComposeScene
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.unit.Density
import com.omniforge.apparat.core.settings.AppLanguage
import com.omniforge.apparat.core.settings.AppSettings
import com.omniforge.apparat.core.settings.ThemeStyle
import com.omniforge.apparat.desktop.platform.MimeTypes
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.PDPageContentStream
import org.apache.pdfbox.pdmodel.common.PDRectangle
import org.apache.pdfbox.pdmodel.font.PDType1Font
import org.apache.pdfbox.pdmodel.font.Standard14Fonts
import org.jetbrains.skia.EncodedImageFormat
import java.io.File

/**
 * Renders every screen offscreen (no window needed) to PNGs, for checking the desktop UI on CI:
 *   ./gradlew -p desktop :app:screenshots   →   desktop/app/build/screenshots/
 */
fun main(args: Array<String>) {
    val out = File(args.firstOrNull() ?: "build/screenshots").apply { mkdirs() }
    val settings = AppSettings(Context.app)

    fun shoot(name: String, route: String, theme: ThemeStyle, w: Int = 560, h: Int = 900, open: File? = null) {
        settings.themeStyle = theme
        val controller = AppController()
        if (open != null) controller.payload = SharedPayload(uri = Uri.fromFile(open), mimeType = MimeTypes.forName(open.name))
        if (route != "home") controller.navigate(route)
        val scene = ImageComposeScene(w, h, Density(1f)) {
            // A real window provides a lifecycle; an offscreen scene doesn't.
            CompositionLocalProvider(LocalLifecycleOwner provides ShotLifecycle) { ApparatDesktopApp(controller, settings) }
        }
        try {
            var t = 0L
            repeat(if (open != null) 120 else 40) { scene.render(t); t += 50_000_000L; if (open != null) Thread.sleep(10) } // let animations and effects settle
            val image = scene.render(t)
            val data = image.encodeToData(EncodedImageFormat.PNG) ?: error("encode failed")
            File(out, "$name.png").writeBytes(data.bytes)
            println("wrote $name.png")
        } catch (e: Throwable) {
            System.err.println("FAILED $name: $e")
            e.printStackTrace()
        } finally {
            scene.close()
        }
    }

    settings.hasSeenAppearancePrompt = false
    shoot("00-first-boot", "home", ThemeStyle.LIGHT)
    settings.hasSeenAppearancePrompt = true
    shoot("01-home-light", "home", ThemeStyle.LIGHT)
    shoot("02-home-dark", "home", ThemeStyle.DARK)
    shoot("03-home-wide", "home", ThemeStyle.LIGHT, w = 1280, h = 800)
    // Other languages, whose scripts come from the computer's fonts. Desktop-only tools stay English.
    for (tag in listOf("hi", "ta", "bn")) {
        AppLanguage.set(Context.app, tag)
        AppLanguage.wrap(Context.app)
        shoot("04-home-$tag", "home", ThemeStyle.LIGHT, w = 1280, h = 800)
    }
    shoot("05-settings-bn", "settings", ThemeStyle.DARK)
    shoot("06-batch-bn", "batch_process", ThemeStyle.LIGHT)
    AppLanguage.set(Context.app, AppLanguage.SYSTEM)
    AppLanguage.wrap(Context.app)
    // The page screens with a PDF open (renders take a moment, so render more frames).
    val pdf = samplePdf(File(out.parentFile, "screenshot-home/sample.pdf"))
    for (route in listOf("pdf_organize", "pdf_stamp", "pdf_sign")) shoot("07-$route-open", route, ThemeStyle.LIGHT, open = pdf)
    // Audio Cut & Join with a file open, so its probe and trim range show.
    val tone = File(out.parentFile, "screenshot-home/tone.mp3").apply { parentFile.mkdirs() }
    if (!tone.exists()) kotlinx.coroutines.runBlocking {
        com.omniforge.apparat.desktop.platform.Ffmpeg.run(listOf("-f", "lavfi", "-i", "sine=duration=95", "-c:a", "libmp3lame", tone.absolutePath))
    }
    shoot("08-audio_cut_join-open", "audio_cut_join", ThemeStyle.DARK, open = tone)
    var i = 10
    for (route in TOOL_ROUTES.sorted()) {
        shoot("${i++}-$route", route, if (i % 2 == 0) ThemeStyle.LIGHT else ThemeStyle.DARK)
    }
    kotlin.system.exitProcess(0)
}

/** Four numbered A4 pages. */
private fun samplePdf(file: File): File {
    file.parentFile.mkdirs()
    PDDocument().use { doc ->
        repeat(4) { n ->
            val page = PDPage(PDRectangle.A4)
            doc.addPage(page)
            PDPageContentStream(doc, page).use { c ->
                c.beginText()
                c.setFont(PDType1Font(Standard14Fonts.FontName.HELVETICA_BOLD), 160f)
                c.newLineAtOffset(240f, 380f)
                c.showText("${n + 1}")
                c.endText()
            }
        }
        doc.save(file)
    }
    return file
}

private object ShotLifecycle : LifecycleOwner {
    private val registry = LifecycleRegistry.createUnsafe(this).apply { currentState = Lifecycle.State.RESUMED }
    override val lifecycle: Lifecycle get() = registry
}
