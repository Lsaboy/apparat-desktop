# Apparat for Linux and Windows

**Apparat** is a fast, privacy-first, completely offline toolbox of **40 PDF, video, audio, photo, and developer utilities** — with zero accounts, zero cloud uploads, zero ads, and zero telemetry.

Designed with a Braun / Dieter Rams-inspired precision interface (`Classic Ivory` and `Atelier Charcoal` themes, 6 accent colours, 10 UI languages), Apparat shares its core Compose screens and pure logic with the [Android app](https://github.com/Lsaboy/apparat) while running natively on desktop with Apache PDFBox 3, Skia, zip4j, and a bundled GPU-accelerated FFmpeg.

> **Repo relationship:** `android/` is a read-only git submodule pointing to the Android product. For how desktop follows Android releases, see [STRATEGY.md](STRATEGY.md).

---

## Install & Download

Prebuilt installers are published on the [**GitHub Releases**](https://github.com/Lsaboy/apparat-desktop/releases) page:

| System | Package | How to install |
|---|---|---|
| **Ubuntu / Debian / Mint / Pop!_OS** | `apparat_1.7.0-1_amd64.deb` | `sudo apt install ./apparat_1.7.0-1_amd64.deb` (or double-click). Launches from the app menu as **Apparat**. |
| **Any Linux (Flatpak)** | `Apparat.flatpak` | `flatpak install --user Apparat.flatpak`, then `flatpak run com.omniforge.Apparat` (uses Flathub Freedesktop runtime). |
| **Windows 10 / 11** | `Apparat-1.7.0.msi` or `Apparat-1.7.0.exe` | One-click per-user installer (no admin prompt). Adds Start Menu and Desktop shortcuts plus `apparat-cli.exe`. |
| **Any Linux (from source build)** | `packaging/install-user.sh` | After `./gradlew createDistributable`: installs without root into `~/.local/opt/apparat`, links `apparat` in `~/.local/bin`, adds app menu + icons + right-click **"Send to Apparat"** file-manager entries. Update by re-running; remove with `--uninstall`. |

Nothing else needs to be installed. Every installer bundles a private trimmed Java runtime and FFmpeg — it does not touch or require a system-wide Java or FFmpeg installation.

### Verify your installation (`--self-test`)

Run a headless diagnostic check of FFmpeg, GPU/CPU encoders, image decoding/encoding, and PDF processing:

```bash
apparat --self-test                                # user install (install-user.sh)
/opt/apparat/bin/Apparat --self-test               # .deb install
flatpak run com.omniforge.Apparat --self-test      # Flatpak
```

On Windows (in Command Prompt or PowerShell):

```bat
"%LOCALAPPDATA%\Apparat\apparat-cli.exe" --self-test
```

---

## Features & All 40 Instruments

Everything runs locally on your machine. Files are never sent anywhere, and original files are never overwritten unless you explicitly enable *Modify Original* in Settings.

### PDF Tools (9)

| Instrument | What it does |
|---|---|
| **Remove PDF Password** | Decrypts a password-protected PDF or strips printing/copying restrictions so you can export an unlocked copy. |
| **Protect PDF with Password** | Encrypts a PDF with AES-256 and optionally restricts printing or copying text. |
| **Page Numbers & Watermark** | Adds page numbers (`1`, `1 / 10`, `Page 1 of 10`, 6 positions, Small/Medium/Large size, custom start number, skip cover) and/or diagonal or straight watermarks. |
| **Sign PDF** | Draw your signature or load a signature image, optionally stamp today's date, and place it on any page (or every page). |
| **Organize PDF Pages** | Visual page grid to rotate, reorder, or delete pages from a PDF. |
| **Compress PDF** | Shrinks PDFs by recompressing embedded scans/images — by quality preset or to a **target size in KB/MB**. |
| **Split PDF** | Splits a PDF by custom page ranges (e.g. `1-3, 4-6`) or fixed page intervals. |
| **Merge PDFs** | Combines multiple PDFs in the order you choose, including password-protected files. |
| **PDF to Images** | Renders all pages or a page range to JPEG or PNG at 150 or 300 DPI. |

### Photo & Image (10)

| Instrument | What it does |
|---|---|
| **Photos to PDF** | Combines multiple photos into a single A4 PDF in your chosen order. |
| **Shrink Photo** | Reduces a photo under a target KB limit (e.g. `50 KB` for web/exam forms) or by quality and max resolution. |
| **Batch Photo Shrink** | Shrinks many photos at once, each under the same KB limit. |
| **Portal Photo Maker** | Crops and resizes photos or signatures to exact pixel dimensions and KB ranges for exam/KYC/passport forms (with built-in presets or custom specs). |
| **Document Scanner** | Automatically detects page edges (with draggable corner adjustment), perspective-straightens the page, and removes shadows in B&W, Grey, or Colour mode. |
| **Palette & Color Extractor** | Extracts dominant colours and copyable HEX codes from any photo. |
| **Convert Image** | Batch-converts photos between JPEG, PNG, and WEBP, with optional EXIF preservation. Opens AVIF and HEIC photos too. |
| **EXIF Metadata Stripper** | Inspects hidden camera, timestamp, and GPS location tags and strips all metadata before sharing. |
| **Stitch Images** | Combines screenshots or photos vertically, side-by-side, or in a 2×2 grid with configurable spacing and background — no watermarks. |
| **Signature Cleaner** | Turns a photo of a handwritten signature on paper into a crisp **transparent PNG** (for signing PDFs) or **white JPEG** (optionally under 20/50/100 KB for portals), with auto-crop and ink colour selection. |

### Video & Audio (13 — 6 Core + 7 Desktop-Only)

| Instrument | What it does |
|---|---|
| **Video Shrinker** | Compresses videos for Discord, WhatsApp, Email, custom resolution, or a **target size in MB** (H.264, HEVC, or AV1; hardware-accelerated when available). |
| **Trim & Mute** | Cuts a clip with preview or removes its audio track via fast stream copy. |
| **Burn Subtitles & Captions** | Hardcodes `.srt` or `.vtt` subtitles into a video with adjustable text size. |
| **Video to GIF** | Turns a video clip into a smooth animated GIF with configurable FPS, width, start offset, and duration. |
| **Convert to MP4** | Transcodes MKV, WEBM, MOV, 3GP, and other containers to MP4 (H.264/HEVC/AV1 + AAC). |
| **Extract Audio from Video** | Extracts audio to M4A (stream-copied when AAC) or uncompressed PCM WAV. |
| **Audio Converter** *(Desktop)* | Converts audio or video soundtracks to **MP3, M4A, Opus, FLAC, or WAV** with bitrate control and optional loudness levelling. |
| **Audio Cut & Join** *(Desktop)* | Trims audio, joins multiple tracks (lossless stream copy when codecs match), or splits at set times or silences. |
| **Rotate, Flip & Speed** *(Desktop)* | Losslessly rotates/mirrors video or changes playback speed (`0.25×–4×`) with pitch preserved. |
| **Join Videos** *(Desktop)* | Concatenates multiple clips in order (lossless stream copy when formats match). |
| **Crop Video** *(Desktop)* | Crops video centred to `1:1`, `9:16`, `16:9`, `4:5`, or `4:3`. |
| **Resolution & Frame Rate** *(Desktop)* | Scales video (`4K` down to `360p`) or changes frame rate (`60`/`30`/`24` fps). |
| **Frames & Contact Sheet** *(Desktop)* | Extracts evenly spaced still frames as JPG/PNG or builds a single thumbnail contact-sheet image. |

### Quick Utilities & Desktop Automation (8 — 6 Core + 2 Desktop-Only)

| Instrument | What it does |
|---|---|
| **QR Code Studio** | Generates high-resolution QR codes for Wi-Fi, URLs, UPI payments, and plain text. |
| **Checksum & Hash Verifier** | Computes MD5, SHA-1, SHA-256, and SHA-512 for any file or text and verifies against an expected digest. |
| **JSON Formatter & Validator** | Prettifies, minifies, and syntax-validates JSON locally. |
| **Base64 Studio** | Encodes/decodes standard or URL-safe Base64; decoded images and PDFs can be saved directly as files. |
| **Redact & Censor** | Permanently paints blackout, mosaic, or whiteout boxes over sensitive regions in images or PDFs (redacted PDF pages are flattened into images so hidden text cannot be copied, and PDF metadata is stripped). |
| **ZIP Archive Studio** | Creates `.zip` archives (with optional **AES-256** password encryption) or inspects and extracts existing `.zip` archives offline. |
| **Batch Processor** *(Desktop)* | Runs one operation (compress PDF, shrink/convert/strip photos, shrink/convert video, convert audio) over many files straight into an output folder. Dropping a folder onto the window opens Batch Processor. |
| **Watch Folder** *(Desktop)* | Watches a chosen folder and automatically runs a batch operation on every new PDF, photo, video, or audio file dropped into it. |

---

## Desktop Workflows, CLI & Shortcuts

- **Drag & drop:** Drop a single file onto the window to pick a compatible tool, drop multiple photos/PDFs/videos/audio files to jump straight into *Photos to PDF*, *Merge PDFs*, *Join Videos*, or *Audio Cut & Join*, or drop a folder to open *Batch Processor*.
- **Command line (`--batch`):**
  ```bash
  apparat --batch compress-pdf ~/Scans
  apparat --help
  ```
  On Windows, use `apparat-cli.exe` next to `Apparat.exe` (`Apparat.exe` is a GUI binary and does not attach a console).
- **Right-click "Send to Apparat":**
  - On Linux, `packaging/install-user.sh` automatically registers context actions in **Nautilus**, **Nemo**, **Dolphin**, and **COSMIC Files** (`packaging/file-manager/actions`). *(COSMIC Files keeps all user context actions in one config file, so the installer leaves it untouched if custom actions already exist.)*
  - On Windows, run `%LOCALAPPDATA%\Apparat\sendto\install-sendto.cmd` once to add the same actions to Explorer's **Send to** menu.
- **Keyboard shortcuts:**
  - `Ctrl+O`: Open file picker
  - `Ctrl+S` / `Ctrl+Shift+S`: Save / Save as…
  - `Ctrl+F`: Focus search bar on Home
  - `Esc` or `Alt+Left`: Back

---

## Hardware Video Acceleration

Video tools (`Video Shrinker`, `Convert to MP4`, `Burn Subtitles`, `Rotate/Flip/Speed`, `Crop`, `Resolution & Frame Rate`, and re-encoding trims) automatically use your GPU when supported (configurable in **Settings → Hardware video encoding**):

| System | GPU | API |
|---|---|---|
| Linux | AMD (Radeon), Intel | VA-API (`h264_vaapi`, `hevc_vaapi`, `av1_vaapi`) |
| Linux | NVIDIA | NVENC (+ CUDA decode) |
| Windows | NVIDIA | NVENC |
| Windows | Intel | Quick Sync (QSV) |
| Windows | AMD | D3D12 video encode, then Media Foundation |

Each encode tries full GPU pipeline → GPU decode + GPU encode → CPU decode + GPU encode → CPU in the selected codec → CPU H.264. Any broken driver step triggers an automatic CPU fallback and displays a short notice rather than failing the job.

**Linux GPU notes:**
- **VA-API drivers:** AMD/Intel require `mesa-va-drivers` (on Fedora, `mesa-va-drivers-freeworld` from RPM Fusion for H.264/HEVC) and `intel-media-va-driver` for Intel.
- **Permissions:** `/dev/dri/renderD*` must be readable (your user in the `render` or `video` group).
- **Multi-GPU overrides:** Set `APPARAT_VAAPI_DEVICE=/dev/dri/renderD129` to force a specific render node, or `APPARAT_HWACCEL=off|vaapi|nvenc|qsv|d3d12va|mf` to restrict the backend.
- **NVIDIA on Linux:** Requires driver 570+ for NVENC.
- **Flatpak:** Includes `--device=dri` so GPU acceleration works inside the sandbox.

---

## Desktop vs. Android Differences

| Area | Android | Desktop |
|---|---|---|
| **File I/O & Sharing** | System picker, Share sheet, MediaStore (`Downloads/Apparat`) | Native dialogs, window drag-and-drop, right-click *Send to Apparat*, saves to `~/Downloads/Apparat` (`%USERPROFILE%\Downloads\Apparat`) or chosen folder |
| **Share button** | Android Share sheet | Reveals the output file in your file manager |
| **Video engine** | Media3 Transformer | Bundled FFmpeg (GPU VA-API/NVENC/QSV/D3D12/MF + x264/x265/SVT-AV1) |
| **HEIC output** | Supported on capable devices | Not offered (HEIC & AVIF inputs are still decoded and converted to JPG/PNG/WEBP) |
| **Background tasks** | Foreground Service + Android notifications | Runs while window is open; desktop notification on completion if you leave the tool screen |

Settings and cache live in `~/.config/apparat` and `~/.cache/apparat` on Linux (`~/.var/app/com.omniforge.Apparat/` for Flatpak) and `%APPDATA%\Apparat` / `%LOCALAPPDATA%\Apparat` on Windows.

---

## Building from Source & Testing

Requires **JDK 21**. Because the Android app is a git submodule, clone recursively:

```bash
git clone --recurse-submodules https://github.com/Lsaboy/apparat-desktop.git
# Or inside an existing clone:
git submodule update --init --recursive
```

Common Gradle commands from the repository root:

```bash
./gradlew run                          # launch the desktop app directly
./gradlew test                         # run :engine:test + :app:test (unit + Compose E2E tests)
./gradlew createDistributable          # build standalone app image (for packaging/install-user.sh)
./gradlew packageDeb                   # Linux .deb  -> app/build/compose/binaries/main/deb/
./gradlew packageMsi packageExe        # Windows .msi/.exe -> app/build/compose/binaries/main/{msi,exe}/
packaging/flatpak/build-flatpak.sh     # Linux Flatpak -> build/Apparat.flatpak
./gradlew :app:screenshots             # render all screens offscreen -> app/build/screenshots/
```

---

## Architecture

```text
.
├── android/                  # Android app (git submodule, read-only from here)
├── android-overrides/        # Desktop whole-file replacements (see android-overrides/README.md)
├── engine/                   # Pure JVM engines + Android API stand-ins (no Compose UI)
│   ├── android/…             # Stand-ins: Uri, Context, Bitmap, Canvas, PdfRenderer, Toast, etc.
│   ├── engine/pdf/           # PdfEngine on Apache PDFBox 3
│   ├── engine/image/         # BitmapDecoder, ImageEngine, ImageStitcher (Skia + FFmpeg HEIC/AVIF)
│   ├── engine/common/        # RedactEngine (PDFBox 3 + Skia), ZipEngine (shared from Android)
│   ├── engine/video/         # VideoEngine on bundled FFmpeg
│   └── desktop/engine/       # BatchRunner, FolderWatcher, Audio/Video desktop engines
├── app/                      # Compose Desktop application window, CLI, and E2E UI tests
├── desktop-res/              # Desktop-only strings (merged with Android strings into one R class)
└── packaging/                # Icons, install-user.sh, file-manager actions, Flatpak manifest
```

---

## Licence Note

The bundled FFmpeg executable is a GPL build (including `libx264`). Distributing the compiled installers is subject to the terms of the GNU General Public License; see [ffmpeg.org/legal.html](https://ffmpeg.org/legal.html).
