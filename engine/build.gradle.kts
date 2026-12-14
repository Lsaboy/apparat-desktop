// Platform layer + processing engines for the desktop app. Pure JVM (no Compose), so it builds and
// tests on its own. Classes here mirror the Android app's APIs so its screens compile unchanged.
plugins {
    kotlin("jvm")
}

kotlin {
    jvmToolchain(21)
}

/** Native classifier for the OS doing the build (packages are built per OS). */
val hostOs = System.getProperty("os.name").lowercase()
val hostArch = System.getProperty("os.arch").lowercase()
val javacppPlatform = when {
    hostOs.contains("win") -> "windows-x86_64"
    hostOs.contains("mac") -> if (hostArch.contains("aarch64")) "macosx-arm64" else "macosx-x86_64"
    else -> if (hostArch.contains("aarch64")) "linux-arm64" else "linux-x86_64"
}
val skikoPlatform = when {
    hostOs.contains("win") -> "windows-x64"
    hostOs.contains("mac") -> if (hostArch.contains("aarch64")) "macos-arm64" else "macos-x64"
    else -> if (hostArch.contains("aarch64")) "linux-arm64" else "linux-x64"
}

val ffmpegVersion = "8.1.2-1.5.14"
val javacppVersion = "1.5.14"
// Must match the Skia (skiko) version that the Compose Multiplatform release uses (1.12.2 → 0.150.2).
val skikoVersion = "0.150.2"

dependencies {
    api("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
    // PDF: upstream Apache PDFBox (the Android app uses its Android port, same API)
    api("org.apache.pdfbox:pdfbox:3.0.8")
    // QR codes
    api("com.google.zxing:core:3.5.4")
    // Offline ZIP & AES-256 archives
    api("net.lingala.zip4j:zip4j:2.11.5")
    // EXIF/GPS reading for every image format (JPEG, PNG, WEBP, HEIC...)
    implementation("com.drewnoakes:metadata-extractor:2.22.0")
    // Image decode/encode/resize (JPEG, PNG, WEBP) through Skia, which Compose Desktop ships anyway
    api("org.jetbrains.skiko:skiko-awt:$skikoVersion")
    runtimeOnly("org.jetbrains.skiko:skiko-awt-runtime-$skikoPlatform:$skikoVersion")
    // FFmpeg (GPL build: libx264) as a bundled executable, used for all video/audio tools
    implementation("org.bytedeco:javacpp:$javacppVersion")
    implementation("org.bytedeco:ffmpeg:$ffmpegVersion")
    implementation("org.bytedeco:javacpp:$javacppVersion:$javacppPlatform")
    implementation("org.bytedeco:ffmpeg:$ffmpegVersion:$javacppPlatform-gpl")

    testImplementation(kotlin("test"))
    testImplementation("junit:junit:4.13.2")
}

tasks.test {
    useJUnit()
    systemProperty("apparat.home", layout.buildDirectory.dir("test-home").get().asFile.absolutePath)
    // Android wording ("This phone can't play…"); the desktop message says "computer".
    filter { excludeTestsMatching("*VideoCodecChoiceTest.unsupported message names the codec") }
    testLogging {
        events("failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}

// Pure-logic files used unchanged from the Android app (single source of truth). They are copied
// into build/ at compile time; edit them in app/src/main/java, not in the copy.
val androidRoot = rootProject.file(providers.gradleProperty("androidRoot").get())
val androidSources = androidRoot.resolve("app/src/main/java")
val overridesDir = rootProject.file("android-overrides")
val engineSourceFiles = listOf(
    "com/omniforge/apparat/engine/common/UtilityEngine.kt",
    "com/omniforge/apparat/engine/common/JsonFormatter.kt",
    "com/omniforge/apparat/engine/common/ZipEngine.kt",
    "com/omniforge/apparat/engine/video/GifEncoder.kt",
    "com/omniforge/apparat/engine/image/SignatureCleaner.kt",
    "com/omniforge/apparat/engine/image/TargetKbSearchEngine.kt",
    "com/omniforge/apparat/core/jobs/ExclusiveRunner.kt",
    "com/omniforge/apparat/core/util/CrashLog.kt",
    "com/omniforge/apparat/engine/image/BatchShrink.kt",
    "com/omniforge/apparat/engine/image/DocScan.kt",
    "com/omniforge/apparat/engine/image/PageEdges.kt",
    "com/omniforge/apparat/engine/image/PortalPresets.kt",
    "com/omniforge/apparat/engine/pdf/PageThumbnails.kt",
    "com/omniforge/apparat/engine/pdf/PdfOrganize.kt",
    "com/omniforge/apparat/engine/pdf/PdfSignature.kt",
    "com/omniforge/apparat/engine/pdf/PdfStamp.kt",
    "com/omniforge/apparat/engine/pdf/PdfTarget.kt",
    "com/omniforge/apparat/engine/video/VideoTargetSize.kt"
)
val syncAndroidEngineSources = tasks.register<Sync>("syncAndroidEngineSources") {
    // A file in android-overrides/ replaces its Android original (desktop-only patch).
    from(androidSources) {
        include(engineSourceFiles)
        exclude(engineSourceFiles.filter { overridesDir.resolve(it).isFile })
    }
    from(overridesDir) { include(engineSourceFiles) }
    into(layout.buildDirectory.dir("generated/androidShared"))
}
// The Android app's strings (res/values*/strings.xml, every language) ship as resources, and an R
// class with their IDs is generated, so shared code calling getString(R.string.x) or
// stringResource(...) works unchanged. The lookup is in android/content/res/Resources.kt.
// Desktop-only strings (desktop-res/) are bundled the same way, and their IDs come after Android's.
val androidRes = androidRoot.resolve("app/src/main/res")
val desktopRes = rootProject.file("desktop-res")
val syncAndroidStrings = tasks.register<Sync>("syncAndroidStrings") {
    from(androidRes) {
        include("values*/strings.xml")
        into("android-res")
    }
    from(desktopRes) {
        include("values*/strings.xml")
        into("desktop-res")
    }
    into(layout.buildDirectory.dir("generated/androidRes"))
}
val generateAndroidR = tasks.register("generateAndroidR") {
    val res = androidRes
    val out = layout.buildDirectory.dir("generated/androidR").get().asFile
    val desktopStrings = desktopRes.resolve("values/strings.xml")
    inputs.files(fileTree(res) { include("values/strings.xml", "drawable*/*", "mipmap*/*") }, desktopStrings)
    outputs.dir(out)
    doLast {
        val roots = listOf(res.resolve("values/strings.xml"), desktopStrings).map {
            javax.xml.parsers.DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(it).documentElement
        }
        fun names(tag: String) = roots.flatMap { root ->
            root.getElementsByTagName(tag).let { nodes ->
                (0 until nodes.length).map { nodes.item(it).attributes.getNamedItem("name").nodeValue }
            }
        }.also { all ->
            val clashes = all.groupBy { it }.filterValues { it.size > 1 }.keys
            check(clashes.isEmpty()) { "desktop-res/ reuses Android string names: $clashes" }
        }
        fun files(prefix: String) = res.listFiles().orEmpty().filter { it.isDirectory && it.name.startsWith(prefix) }
            .flatMap { it.listFiles().orEmpty().map { f -> f.nameWithoutExtension } }.distinct().sorted()
        // aapt's type numbering, so the IDs look familiar in a debugger.
        val types = listOf(
            Triple("drawable", 0x7f080000, files("drawable")),
            Triple("mipmap", 0x7f0d0000, files("mipmap")),
            Triple("plurals", 0x7f110000, names("plurals")),
            Triple("string", 0x7f120000, names("string"))
        )
        out.deleteRecursively()
        out.resolve("com/omniforge/apparat").mkdirs()
        // Java, as on Android: only int fields, which tests that list R.string's fields rely on.
        out.resolve("com/omniforge/apparat/R.java").writeText(buildString {
            appendLine("// Generated by generateAndroidR (engine/build.gradle.kts) from the Android app's res/. Do not edit.")
            appendLine("package com.omniforge.apparat;\n")
            appendLine("public final class R {")
            for ((type, base, ids) in types) {
                appendLine("    public static final class $type {")
                ids.forEachIndexed { i, name -> appendLine("        public static final int $name = 0x${(base + i).toString(16)};") }
                appendLine("    }")
            }
            appendLine("}")
        })
        out.resolve("android/content/res").mkdirs()
        out.resolve("android/content/res/ResourceNames.kt").writeText(buildString {
            appendLine("// Generated by generateAndroidR (engine/build.gradle.kts). Do not edit.")
            appendLine("package android.content.res\n")
            appendLine("/** The names behind the generated R IDs: an ID is its type's base plus the name's index. */")
            appendLine("internal object ResourceNames {")
            for ((type, base, ids) in types.filter { it.first == "string" || it.first == "plurals" }) {
                appendLine("    const val ${type.uppercase()}_BASE = 0x${base.toString(16)}")
                appendLine("    val $type = arrayOf(")
                ids.forEach { appendLine("        \"$it\",") }
                appendLine("    )")
            }
            appendLine("}")
        })
    }
}

sourceSets.main {
    kotlin.srcDir(syncAndroidEngineSources)
    kotlin.srcDir(generateAndroidR)
    java.srcDir(generateAndroidR)
    resources.srcDir(syncAndroidStrings)
}

// The Android app's JVM unit tests for engines and utilities run against the desktop versions too.
val androidTests = androidRoot.resolve("app/src/test/java")
val syncAndroidEngineTests = tasks.register<Sync>("syncAndroidEngineTests") {
    from(androidTests) {
        include("com/omniforge/apparat/engine/**", "com/omniforge/apparat/core/util/**", "com/omniforge/apparat/core/jobs/**")
        // These also test screen code; they run in the app module instead.
        exclude("**/OutputNamingTest.kt", "**/PdfSplitTest.kt", "**/RecentResultsTest.kt")
    }
    into(layout.buildDirectory.dir("generated/androidSharedTests"))
}
sourceSets.test {
    kotlin.srcDir(syncAndroidEngineTests)
}
