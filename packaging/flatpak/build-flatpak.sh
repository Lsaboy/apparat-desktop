#!/usr/bin/env bash
# Builds build/Apparat.flatpak. Needs: JDK 17+, flatpak, flatpak-builder and the Flathub
# remote (flatpak remote-add --user --if-not-exists flathub https://dl.flathub.org/repo/flathub.flatpakrepo).
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
cd "$ROOT"
./gradlew createDistributable
OUT="$ROOT/build/flatpak"
mkdir -p "$OUT"
flatpak-builder --user --force-clean --install-deps-from=flathub \
  --repo="$OUT/repo" "$OUT/build-dir" packaging/flatpak/com.omniforge.Apparat.yml
flatpak build-bundle "$OUT/repo" "$ROOT/build/Apparat.flatpak" com.omniforge.Apparat \
  --runtime-repo=https://dl.flathub.org/repo/flathub.flatpakrepo
echo "Built $ROOT/build/Apparat.flatpak"
echo "Install with: flatpak install --user $ROOT/build/Apparat.flatpak"
