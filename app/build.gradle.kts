import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import java.nio.ByteBuffer
import java.nio.ByteOrder

plugins {
    kotlin("jvm")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.compose")
}

kotlin {
    jvmToolchain(21)
}

val appVersion = "1.7.0"

// ---------------------------------------------------------------------------------------------
// Shared UI: the Android app's screens, theme and components compile here unchanged. They are
// copied from the Android submodule into build/ at compile time, so edit them in the Android repo.
// Desktop replacements for the few Android-only files live in src/main/kotlin.
//
// Two kinds of desktop-side adjustment are made to the copies, never to the Android files:
//  - android-overrides/<path> replaces the Android file at <path> (see
//    android-overrides/README.md and the checkAndroidOverrides task);
//  - sourcePatches below: small anchored edits, e.g. renaming ToolModels.kt's ALL_TOOLS to
//    ANDROID_TOOLS so the desktop can define ALL_TOOLS = ANDROID_TOOLS + desktop-only tools
//    (core/model/DesktopTools.kt), and hooking up the keyboard shortcuts.
// ---------------------------------------------------------------------------------------------
val androidRoot = rootProject.file(providers.gradleProperty("androidRoot").get())
val androidSources = androidRoot.resolve("app/src/main/java")
val overridesDir = rootProject.file("android-overrides")
val uiSourcePatterns = listOf(
    "com/omniforge/apparat/feature/**",
    "com/omniforge/apparat/core/model/**",
    "com/omniforge/apparat/core/theme/**",
    "com/omniforge/apparat/core/ui/**",
    "com/omniforge/apparat/core/jobs/ToolJobs.kt",
    "com/omniforge/apparat/core/jobs/RecentResults.kt",
    "com/omniforge/apparat/core/settings/AppLanguage.kt"
)
val overriddenPaths: List<String> = overridesDir.walkTopDown()
    .filter { it.isFile && it.extension == "kt" }
    .map { it.relativeTo(overridesDir).invariantSeparatorsPath }
    .toList()

// (file, pattern, replacement). Each pattern must match exactly once, so when the Android code
// moves on the build stops here instead of silently losing the desktop behaviour.
val sourcePatches: List<Triple<String, Regex, String>> = listOf(
    Triple(
        "com/omniforge/apparat/core/model/ToolModels.kt",
        Regex.fromLiteral("val ALL_TOOLS = listOf("),
        "val ANDROID_TOOLS = listOf("
    ),
    // Ctrl+F focuses Home's search box (core/ui/KeyboardShortcuts.kt).
    Triple(
        "com/omniforge/apparat/feature/home/HomeScreen.kt",
        Regex.fromLiteral("import androidx.compose.foundation.text.BasicTextField\n"),
        "import com.omniforge.apparat.core.ui.FindableTextField as BasicTextField\n"
    ),
    // Ctrl+O opens the first file picker on screen.
    Triple(
        "com/omniforge/apparat/core/ui/CommonComponents.kt",
        Regex("""fun FileSelectionCard\((?s:.*?)\)\s*\{\n"""),
        "\$0    ShortcutHandler(KeyboardShortcuts.Action.OPEN, handler = onClick)\n"
    )
)

val syncAndroidUiSources = tasks.register<Sync>("syncAndroidUiSources") {
    from(androidSources) {
        include(uiSourcePatterns)
        exclude(overriddenPaths)
    }
    from(overridesDir) { include(uiSourcePatterns) }
    into(layout.buildDirectory.dir("generated/androidShared"))
    inputs.property("sourcePatches", sourcePatches.map { (path, pattern, replacement) -> "$path|$pattern|$replacement" })
    doLast {
        for ((path, pattern, replacement) in sourcePatches) {
            val file = destinationDir.resolve(path)
            val text = file.readText().replace("\r\n", "\n")
            val matches = pattern.findAll(text).count()
            check(matches == 1) {
                "$path: desktop patch '$pattern' matched $matches times (expected 1). Update sourcePatches in app/build.gradle.kts"
            }
            file.writeText(pattern.replace(text, replacement))
        }
    }
}

val androidTests = androidRoot.resolve("app/src/test/java")
val syncAndroidUiTests = tasks.register<Sync>("syncAndroidUiTests") {
    from(androidTests) {
        include(
            "com/omniforge/apparat/feature/**",
            "com/omniforge/apparat/core/theme/**",
            "com/omniforge/apparat/core/settings/**",
            "com/omniforge/apparat/core/util/OutputNamingTest.kt",
            "com/omniforge/apparat/core/jobs/RecentResultsTest.kt",
            "com/omniforge/apparat/engine/pdf/PdfSplitTest.kt"
        )
        // Checks the Android project's res/ and build.gradle.kts by relative path; Android CI runs it.
        exclude("**/TranslationsTest.kt")
        // Tests that read the English strings.xml by its path in the Android project.
        val androidAppDir = androidRoot.resolve("app").invariantSeparatorsPath
        filter { line -> line.replace("File(\"src/main/res/", "File(\"$androidAppDir/src/main/res/") }
        // These check the Android tool catalogue; on desktop that list is ANDROID_TOOLS.
        filesMatching(listOf("**/HomeSearchTest.kt", "**/LauncherShortcutsTest.kt")) {
            filter { line -> line.replace("ALL_TOOLS", "ANDROID_TOOLS") }
        }
    }
    into(layout.buildDirectory.dir("generated/androidSharedTests"))
}

sourceSets {
    main { kotlin.srcDir(syncAndroidUiSources) }
    test { kotlin.srcDir(syncAndroidUiTests) }
}

dependencies {
    implementation(project(":engine"))
    implementation(compose.desktop.currentOs)
    implementation("org.jetbrains.compose.material3:material3:1.9.0")
    implementation("org.jetbrains.compose.material:material-icons-extended:1.7.3")
    implementation("org.jetbrains.androidx.lifecycle:lifecycle-runtime-compose:2.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.11.0")

    testImplementation(kotlin("test"))
    testImplementation("junit:junit:4.13.2")
    @OptIn(org.jetbrains.compose.ExperimentalComposeLibrary::class)
    testImplementation(compose.desktop.uiTestJUnit4)
}

tasks.test {
    useJUnit()
    // Tests keep their settings, cache and "Downloads" in build/, never in the real home folder.
    systemProperty("apparat.home", layout.buildDirectory.dir("test-home").get().asFile.absolutePath)
    doFirst { layout.buildDirectory.dir("test-home").get().asFile.deleteRecursively() }
}

compose.desktop {
    application {
        mainClass = "com.omniforge.apparat.desktop.MainKt"
        jvmArgs += listOf(
            "-Dfile.encoding=UTF-8", "-XX:+UseG1GC", "-XX:MaxRAMPercentage=60",
            // Lets the app set its X11 window class on Linux (ignored elsewhere).
            "--add-opens=java.desktop/sun.awt.X11=ALL-UNNAMED"
        )

        nativeDistributions {
            // .deb for Debian/Ubuntu, .msi and .exe installers for Windows. Each is built on its own
            // OS (./gradlew -p desktop packageDeb on Linux, packageMsi/packageExe on Windows). The
            // Flatpak is built from packaging/flatpak. A private, trimmed Java runtime is bundled:
            // nothing else needs to be installed.
            targetFormats(TargetFormat.Deb, TargetFormat.Msi, TargetFormat.Exe)
            packageName = "Apparat"
            packageVersion = appVersion
            description = "Offline PDF, video, image and utility tools"
            vendor = "Omniforge"
            copyright = "© 2026 Omniforge"

            modules(
                "java.instrument", "java.management", "java.naming", "java.prefs", "java.sql",
                "jdk.unsupported", "jdk.crypto.ec", "jdk.zipfs", "jdk.accessibility"
            )

            val icons = rootProject.file("packaging/icons")
            for ((ext, mime) in listOf(
                "pdf" to "application/pdf",
                "jpg" to "image/jpeg", "jpeg" to "image/jpeg", "png" to "image/png", "webp" to "image/webp",
                "heic" to "image/heic", "mp4" to "video/mp4", "mkv" to "video/x-matroska",
                "webm" to "video/webm", "mov" to "video/quicktime",
                "mp3" to "audio/mpeg", "m4a" to "audio/mp4", "ogg" to "audio/ogg", "opus" to "audio/opus",
                "flac" to "audio/flac", "wav" to "audio/wav"
            )) {
                fileAssociation(mimeType = mime, extension = ext, description = "Open with Apparat")
            }

            linux {
                packageName = "apparat"
                iconFile.set(icons.resolve("apparat.png"))
                debMaintainer = "apparat@omniforge.app"
                menuGroup = "Utility"
                appCategory = "utils"
                appRelease = "1"
                shortcut = true
            }
            windows {
                iconFile.set(icons.resolve("apparat.ico"))
                menuGroup = "Apparat"
                menu = true
                shortcut = true
                // Installs for the current user: no administrator prompt.
                perUserInstall = true
                dirChooser = false
                // Fixed so new versions upgrade the old install instead of installing side by side.
                upgradeUuid = "6f1c3c3e-5a3e-4c55-9e57-1d0b0f5a7a21"
            }
        }
    }
}

// Windows: Apparat.exe is a windowed program, so Windows detaches it from the terminal and
// `--batch` output is lost. apparat-cli.exe is the same launcher marked as a console program
// (PE subsystem 2 -> 3); jpackage launchers read app/<own name>.cfg, so it gets a copy of the
// config that also tells the app it was started from a terminal. It's added to the app image
// that packageMsi/packageExe install.
tasks.matching { it.name == "createDistributable" }.configureEach {
    doLast {
        if (!System.getProperty("os.name").startsWith("Windows")) return@doLast
        val image = outputs.files.files.flatMap { it.walkTopDown().maxDepth(2).toList() }
            .firstOrNull { it.name == "Apparat.exe" }?.parentFile
            ?: throw GradleException("Apparat.exe not found in the app image")
        val exe = image.resolve("Apparat.exe").readBytes()
        val pe = ByteBuffer.wrap(exe).order(ByteOrder.LITTLE_ENDIAN).getInt(0x3C)
        val subsystemAt = pe + 24 + 68
        check(exe[pe].toInt() == 'P'.code && exe[pe + 1].toInt() == 'E'.code) { "Apparat.exe isn't a PE file" }
        check(exe[subsystemAt].toInt() == 2) { "Unexpected subsystem ${exe[subsystemAt]} in Apparat.exe" }
        exe[subsystemAt] = 3
        image.resolve("apparat-cli.exe").writeBytes(exe)
        val cfg = image.resolve("app/Apparat.cfg").readText()
        val cliCfg = if ("[JavaOptions]" in cfg) cfg.replaceFirst("[JavaOptions]", "[JavaOptions]\njava-options=-Dapparat.cli=true")
            else cfg + "\n[JavaOptions]\njava-options=-Dapparat.cli=true\n"
        image.resolve("app/apparat-cli.cfg").writeText(cliCfg)
        logger.lifecycle("Added console launcher: ${image.resolve("apparat-cli.exe")}")
        // Explorer "Send to" entries; sendto\install-sendto.cmd adds them for the user.
        rootProject.file("packaging/file-manager/windows").copyRecursively(image.resolve("sendto"), overwrite = true)
    }
}

// Offscreen screenshots of every screen (used on CI to check the UI without a display).
tasks.register<JavaExec>("screenshots") {
    group = "verification"
    dependsOn("testClasses")
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("com.omniforge.apparat.desktop.ScreenshotsKt")
    val dir = layout.buildDirectory.dir("screenshots").get().asFile
    args(dir.absolutePath)
    systemProperty("java.awt.headless", "true")
    systemProperty("apparat.home", layout.buildDirectory.dir("screenshot-home").get().asFile.absolutePath)
}
