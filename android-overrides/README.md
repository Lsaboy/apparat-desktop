# Desktop-only patches to Android files

A file here replaces the Android file at the same path **in the desktop build only**
(`android/app/src/main/java/<path>` is left untouched, so the Android app is never affected).

Use this sparingly, for a fix the desktop needs before the Android app takes it. Each override is
pinned in `overrides.lock` to the Android file it was made from (SHA-256). `./gradlew
checkAndroidOverrides` (also run by `test` and on CI) reports when:

- the Android original changed since the override was made → re-apply your desktop change on top
  of the new Android file, then update its hash in `overrides.lock`;
- the Android file now equals the override (Android took the fix) → delete the override and its line.

For small edits prefer `sourcePatches` in `app/build.gradle.kts`: an anchored find-and-replace
that only breaks when the exact spot it patches changes, not on every edit to the file.

| File | Why | Android follow-up |
|---|---|---|
| `com/omniforge/apparat/core/ui/SaveButtons.kt` | Ctrl+S / Ctrl+Shift+S save the newest result (`KeyboardShortcuts`) | None: desktop-only |
| `com/omniforge/apparat/feature/video/TrimPreview.kt` | No Media3 player on desktop: shows the frame under the moved handle (FFmpeg) instead of playing | None: desktop-only |
