#!/bin/sh
# Linux: adds Caving Manager to the app menu with its icon (for this user only).
# Builds the release exe first unless --debug is given. Usage: ./install-desktop.sh [--debug]
set -e
cd "$(dirname "$0")"
export QMAKE="${QMAKE:-$(command -v qmake6 || command -v qmake)}"
if [ "$1" = "--debug" ]; then cargo build; exe="$PWD/target/debug/caving-manager"
else cargo build --release; exe="$PWD/target/release/caving-manager"; fi

data="${XDG_DATA_HOME:-$HOME/.local/share}"
for s in 16 24 32 48 64 128 256; do
    install -Dm644 "icons/caving-manager-$s.png" "$data/icons/hicolor/${s}x${s}/apps/caving-manager.png"
done
install -Dm644 icons/caving-manager.svg "$data/icons/hicolor/scalable/apps/caving-manager.svg"

# Run from the project folder so the manager finds local.properties, the APK and tools/.
mkdir -p "$data/applications"
cat > "$data/applications/caving-manager.desktop" <<DESKTOP
[Desktop Entry]
Type=Application
Name=Caving Manager
Comment=Install the Caving app and manage its library over USB
Exec="$exe"
Path=$PWD
Icon=caving-manager
Terminal=false
Categories=Utility;
StartupWMClass=caving-manager
DESKTOP
update-desktop-database "$data/applications" 2>/dev/null || true
gtk-update-icon-cache -q "$data/icons/hicolor" 2>/dev/null || true
echo "Installed: $data/applications/caving-manager.desktop -> $exe"
