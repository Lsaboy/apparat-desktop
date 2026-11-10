# Android first: how the desktop app lives next to it

## The rule

**The Android app is the product. The desktop app follows it and never pushes back on it.**

- Two repositories. The Android app (github.com/Lsaboy/apparat) knows nothing about the desktop:
  no desktop files, no desktop hooks, nothing extra in the Play build.
- This repository holds only the desktop app. The Android app is a git submodule at `android/`,
  pinned to one Android commit (ideally a release). The desktop build *reads* Android source files
  from it (screens, theme, pure logic) and never writes to them.
- Desktop changes to shared Android code are made to the desktop's copies at build time, never in
  the Android repo: `sourcePatches` in `app/build.gradle.kts` for small anchored edits,
  `android-overrides/` for whole-file replacements.
- When an Android change breaks the desktop build, the fix goes in this repo. Never revert or hold
  back an Android change for the desktop's sake.

## Following a new Android version

```
cd android && git fetch && git checkout <tag or commit> && cd ..
./gradlew test
git commit -am "Follow Android <version>"
```

Do this when you want the desktop to pick up Android's changes (after each Android release is a
good rhythm). Until you move the pin, Android commits can't break the desktop build.

To build against another Android checkout without moving the pin (e.g. an unpushed branch):
`./gradlew test -PandroidRoot=/path/to/apparat`.

## When the desktop build breaks after moving the pin

The desktop compiles the Android screens, so the failure is a compile error that names the problem:

| Error | Cause | Fix |
|---|---|---|
| `Unresolved reference` to an `android.*` / `androidx.*` API | A screen started using a new Android API | Add a small stand-in under `engine/src/main/kotlin/android/…` or `app/src/main/kotlin/androidx/…` |
| A function in `PdfEngine`, `ImageEngine`, `VideoEngine`, `FileUtils`, `OutputSaver`, `AppSettings`… has new parameters | The Android engine API changed | Make the same change in its desktop version |
| `desktop patch '…' matched 0 times` | The exact spot a `sourcePatches` entry edits changed | Update that entry in `app/build.gradle.kts` |
| `checkAndroidOverrides` warning | An Android file the desktop replaces has changed | See `android-overrides/README.md` |

Other traps:
- skiko must be the exact version the Compose Multiplatform release uses (Compose 1.12.2 →
  skiko 0.150.2, `engine/build.gradle.kts`). A newer skiko compiles but crashes at startup, so
  bump both together.
- Properties from `:engine` can't be smart-cast in `:app` (different module): use `?.let` or a
  local `val`.
- Call `BraunSegmentedControl` with named arguments; its positional order is easy to get wrong.
- A new tool, desktop-only or from Android, changes the count in `EndToEndUiTest`
  (`desktopToolsAreListedOnHome`: `ALL_TOOLS.size` and the "N Instruments" text).
- The `ALL_TOOLS` → `ANDROID_TOOLS` rename is a text substitution in `app/build.gradle.kts`; a
  restructured `ToolModels.kt` on Android breaks it first.

## Not tested yet

- **Windows**: the .msi/.exe, `apparat-cli.exe`, D3D12/Media Foundation encoding and the
  `%LOCALAPPDATA%` paths have never been built or run. Run **Desktop Release** once by hand,
  then try the installer on a Windows machine.
- **GPU video beyond one AMD card**: VA-API passed `apparat --self-test` on an AMD Radeon
  (Pop!_OS, H.264 and HEVC on the full GPU path; that card has no AV1 encoder). Intel VA-API,
  NVENC and QSV have only been tested by CI's fallback to the CPU (`vainfo` first if VA-API
  fails).
- **The newer desktop screens** (page tools, video join/crop/frames/resolution, watch folder)
  have engine tests and a screenshot each, but no end-to-end click-through test; the only UI test
  for them is the home listing.
- **Indian-language fonts in the Flatpak**: Skia falls back to system fonts, and the Freedesktop
  runtime may not cover Devanagari, Tamil and the rest. Bundle Noto if they show as boxes.

## Where the platforms deliberately differ

| | Android | Desktop |
|---|---|---|
| Video engine | Media3 Transformer: hardware codecs, small APK, no GPL | Bundled FFmpeg (GPL build: x264/x265/SVT-AV1, MP3, Opus, FLAC…) |
| PDF | PDFBox-Android | Apache PDFBox 3 |
| Images | Android Bitmap/ImageDecoder, HEIC output | Skia; HEIC opened via FFmpeg, not written |
| Extra tools | — | Desktop-only tools (below) |
| Sharing, launcher shortcuts, icon variants | Yes | Drag-and-drop, "Open with", file-manager reveal |

**Don't add FFmpeg to the Android app.** It would add ~30-60 MB per ABI and GPL obligations,
and software encoding drains phone batteries. Media3 uses the phone's hardware encoders, which is
the right tool there.

### Desktop-only tools

- Listed in `app/src/main/kotlin/com/omniforge/apparat/core/model/DesktopTools.kt`
  (`DESKTOP_ONLY_TOOLS`). The desktop build renames Android's `ALL_TOOLS` to `ANDROID_TOOLS` in
  its copy and defines `ALL_TOOLS = ANDROID_TOOLS + DESKTOP_ONLY_TOOLS`. Home, search and
  categories pick them up with no Android change.
- Screens live in `app/src/main/kotlin/.../desktop/feature/`, and engines in
  `engine/src/main/kotlin/.../desktop/engine/`. Register the route in `ApparatDesktopApp.kt`.
- Their text goes in `desktop-res/values/strings.xml`, never in the Android res. Names start with
  `desktop_`; a name Android already uses fails the build. The build generates one `R` for both
  files (`generateAndroidR` in `engine/build.gradle.kts`) and bundles both, so `R.string.desktop_…`
  works in `stringResource` and `getString` like an Android string. A translation goes in
  `desktop-res/values-xx/strings.xml`; without one the string shows in English.
- Screens are written against the same APIs as Android screens (shared components,
  `ToolJobs`, `retained`, the activity-result pickers). If you ever want one on Android, the
  screen moves over almost unchanged and only its engine needs an Android version.

Done so far:
- **Batch Processor**: many PDFs/photos/videos/audio files, one operation (compress PDFs,
  shrink photos, photos under N KB, convert photos, strip metadata, shrink/convert videos,
  convert audio), results written straight into a folder. Dropping a folder on the window opens
  it. Also on the command line: `apparat --batch compress-pdf ~/Scans` (`apparat --help`).
- **Audio Converter**: MP3/M4A/Opus/FLAC/WAV, bitrate, loudness levelling.
- **Rotate, Flip & Speed**: lossless rotation, mirror/flip, 0.25×-4× with pitch kept.
- **Watch Folder**: a batch operation on every new file in a folder, once it stops growing;
  a ledger in the output folder stops repeats after a restart.
- **Video**: join clips, crop, frames / contact sheet, resolution and frame rate.
- **Keyboard shortcuts**: Ctrl+O/S/Shift+S/F, Esc/Alt+Left (`core/ui/KeyboardShortcuts.kt`). The
  shared screens are hooked up by `sourcePatches` and the `SaveButtons.kt` override.
- **Windows console launcher**: `apparat-cli.exe`, a copy of `Apparat.exe` with the PE
  subsystem set to console, made in `createDistributable` (`app/build.gradle.kts`).

### More desktop ideas, most valuable first

1. ~~Batch mode~~ and ~~command line~~: done (see above). Next step for batch: more operations
   (split every PDF, PDF→images, merge per folder) and per-operation quality settings.
2. ~~Windows console~~, ~~video join/crop/frames/resolution~~, ~~watch
   folder~~, ~~keyboard shortcuts~~: done (see above). Next: `apparat-cli` on PATH.
3. ~~Hardware video encoding~~: done. VA-API (AMD/Intel on Linux), NVENC, QSV, D3D12/Media
   Foundation (AMD on Windows), with step-by-step fallback to the CPU. Pitfalls: README.md,
   "Hardware video". Code: `platform/HwAccel.kt`, `engine/video/VideoEncodePlan.kt`.

## An Android finding

**Sharing several PDFs or photos into the app may lose them.** `MainActivity` clears the shared
payload in a `LaunchedEffect` while Merge PDFs / Photos to PDF are still importing it. Clearing
it changes `shareToken`, which restarts their `LaunchedEffect(shareToken)` and cancels the
import halfway. The desktop app had the identical bug and was fixed in its own navigation by
keeping the payload until the user leaves the screen. Fixed on Android master in `13779dc`
(Merge PDFs adds shared files one batch at a time); the desktop gets it when the pin moves past it.

## If the desktop app grows

If the desktop becomes a product in its own right, or following Android releases gets heavy, the
next step is Kotlin Multiplatform: one repo with a shared module and Android and desktop apps,
using expect/actual instead of stand-ins. The Play build would still contain only shared and
Android code. It means restructuring the Android app, so it's worth it only then.

## Versions and releases

- Desktop version: `appVersion` in `app/build.gradle.kts` (plus `APP_VERSION` in `Main.kt` and
  the Flatpak metainfo). It is independent of the Android `versionName`; matching numbers are
  nice but not required.
- Desktop releases: push a `v*` tag in this repo, or run **Desktop Release** by hand from the
  Actions tab. It builds the .deb, the .flatpak, and the Windows .msi/.exe.
