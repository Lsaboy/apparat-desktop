#!/bin/sh
# Installs the app image from `./gradlew createDistributable` for the current user, without root:
# the app in ~/.local/opt/apparat, `apparat` in ~/.local/bin, a menu entry with "Open with" file
# types, the icons, and "Send to Apparat" right-click entries in the file managers it finds
# (Nautilus, Nemo, Dolphin, COSMIC Files). Run it again after a new build to update;
# `--uninstall` removes it all.
set -eu

root=$(cd "$(dirname "$0")/.." && pwd)
image="$root/app/build/compose/binaries/main/app/Apparat"
data="${XDG_DATA_HOME:-$HOME/.local/share}"
opt="$HOME/.local/opt/apparat"
bin="$HOME/.local/bin/apparat"
desktop="$data/applications/com.omniforge.Apparat.desktop"
icons="$data/icons/hicolor"
send="$opt/bin/send-to-apparat"
actions="$root/packaging/file-manager/actions"
cosmic="${XDG_CONFIG_HOME:-$HOME/.config}/cosmic/com.system76.CosmicFiles/v1/context_actions"

# COSMIC Files keeps all context actions in one file: only touch it if it holds nothing but ours.
cosmic_is_ours() {
    [ ! -e "$cosmic" ] || ! grep 'name:' "$cosmic" | grep -qv 'name: "Apparat: '
}

remove_file_manager_entries() {
    rm -rf "$data/nautilus/scripts/Send to Apparat" "$data/nemo/scripts/Send to Apparat"
    rm -f "$data/kio/servicemenus/apparat-"*.desktop
    if [ -e "$cosmic" ] && cosmic_is_ours; then rm -f "$cosmic"; fi
}

# The actions list without comments: kind|label|batch arguments.
each_action() { grep -v '^#' "$actions" | grep .; }

install_file_manager_entries() {
    remove_file_manager_entries
    added=""
    for fm in nautilus nemo; do
        command -v "$fm" >/dev/null 2>&1 || [ -d "$data/$fm/scripts" ] || continue
        dir="$data/$fm/scripts/Send to Apparat"
        mkdir -p "$dir"
        each_action | while IFS='|' read -r kind label args; do
            printf '#!/bin/sh\nexec "%s" %s -- "$@"\n' "$send" "$args" > "$dir/$label"
            chmod +x "$dir/$label"
        done
        added="$added $fm"
    done
    if command -v dolphin >/dev/null 2>&1 || [ -d "$data/kio/servicemenus" ]; then
        mkdir -p "$data/kio/servicemenus"
        for kind in pdf image video audio; do
            case $kind in pdf) mime=application/pdf ;; *) mime="$kind/*" ;; esac
            menu="$data/kio/servicemenus/apparat-$kind.desktop"
            ids=$(each_action | awk -F'|' -v k="$kind" '$1 == k { printf "%s%d;", k, NR }')
            {
                printf '[Desktop Entry]\nType=Service\nX-KDE-ServiceTypes=KonqPopupMenu/Plugin\n'
                printf 'MimeType=%s;\nX-KDE-Submenu=Send to Apparat\nIcon=com.omniforge.Apparat\nActions=%s\n' "$mime" "$ids"
                each_action | awk -F'|' -v k="$kind" -v send="$send" '$1 == k {
                    printf "\n[Desktop Action %s%d]\nName=%s\nIcon=com.omniforge.Apparat\nExec=\"%s\" %s -- %%F\n", k, NR, $2, send, $3 }'
            } > "$menu"
            # Plasma 6 only runs service menus that are executable.
            chmod +x "$menu"
        done
        added="$added dolphin"
    fi
    if command -v cosmic-files >/dev/null 2>&1; then
        if cosmic_is_ours; then
            mkdir -p "$(dirname "$cosmic")"
            {
                echo "["
                each_action | while IFS='|' read -r kind label args; do
                    printf '    (\n        name: "Apparat: %s",\n        confirm: false,\n        selection: Files,\n        steps: ["\\"%s\\" %s -- %%F"],\n    ),\n' "$label" "$send" "$args"
                done
                echo "]"
            } > "$cosmic"
            added="$added cosmic-files"
        else
            echo "COSMIC Files already has context actions of your own in $cosmic; left it alone." >&2
        fi
    fi
    [ -z "$added" ] || echo "Right-click \"Send to Apparat\" entries added for:$added"
}

refresh() {
    update-desktop-database -q "$data/applications" 2>/dev/null || true
    gtk-update-icon-cache -q -t -f "$icons" 2>/dev/null || true
}

if [ "${1:-}" = "--uninstall" ]; then
    remove_file_manager_entries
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
install -m755 "$root/packaging/file-manager/send-to-apparat" "$send"

sed "s|^Exec=apparat |Exec=$opt/bin/Apparat |" "$root/packaging/flatpak/com.omniforge.Apparat.desktop" > "$desktop"

install -Dm644 "$root/packaging/icons/apparat.png" "$icons/512x512/apps/com.omniforge.Apparat.png"
for size in 32 64 128 256; do
    install -Dm644 "$root/packaging/icons/apparat-$size.png" "$icons/${size}x$size/apps/com.omniforge.Apparat.png"
done
install -Dm644 "$root/packaging/icons/apparat.svg" "$icons/scalable/apps/com.omniforge.Apparat.svg"
refresh
install_file_manager_entries

echo "Apparat installed in $opt. Start it from the app menu, or run: apparat"
