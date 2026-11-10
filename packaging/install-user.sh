#!/bin/sh
# Installs the app image from `./gradlew createDistributable` for the current user, without root:
# the app in ~/.local/opt/apparat, `apparat` in ~/.local/bin, a menu entry with "Open with" file
# types, and the icons. Run it again after a new build to update; `--uninstall` removes it all.
set -eu

root=$(cd "$(dirname "$0")/.." && pwd)
image="$root/app/build/compose/binaries/main/app/Apparat"
data="${XDG_DATA_HOME:-$HOME/.local/share}"
opt="$HOME/.local/opt/apparat"
bin="$HOME/.local/bin/apparat"
desktop="$data/applications/com.omniforge.Apparat.desktop"
icons="$data/icons/hicolor"

refresh() {
    update-desktop-database -q "$data/applications" 2>/dev/null || true
    gtk-update-icon-cache -q -t -f "$icons" 2>/dev/null || true
}

if [ "${1:-}" = "--uninstall" ]; then
    rm -rf "$opt"
    rm -f "$bin" "$desktop" "$icons/scalable/apps/com.omniforge.Apparat.svg"
    for size in 32 64 128 256 512; do rm -f "$icons/${size}x$size/apps/com.omniforge.Apparat.png"; done
    refresh
    echo "Apparat removed."
    exit 0
fi

[ -x "$image/bin/Apparat" ] || { echo "No app image at $image: run ./gradlew createDistributable first." >&2; exit 1; }

# Copy next to the old install first, so a failed copy leaves the old one working.
mkdir -p "$(dirname "$opt")" "$(dirname "$bin")" "$(dirname "$desktop")"
rm -rf "$opt.new"
cp -a "$image" "$opt.new"
rm -rf "$opt"
mv "$opt.new" "$opt"
ln -sfn "$opt/bin/Apparat" "$bin"

sed "s|^Exec=apparat |Exec=$opt/bin/Apparat |" "$root/packaging/flatpak/com.omniforge.Apparat.desktop" > "$desktop"

install -Dm644 "$root/packaging/icons/apparat.png" "$icons/512x512/apps/com.omniforge.Apparat.png"
for size in 32 64 128 256; do
    install -Dm644 "$root/packaging/icons/apparat-$size.png" "$icons/${size}x$size/apps/com.omniforge.Apparat.png"
done
install -Dm644 "$root/packaging/icons/apparat.svg" "$icons/scalable/apps/com.omniforge.Apparat.svg"
refresh

echo "Apparat installed in $opt. Start it from the app menu, or run: apparat"
