#!/bin/sh
# Linux: builds a portable Caving Manager as a single AppImage in dist/, with Qt bundled.
# Downloads linuxdeploy and its Qt plugin into ~/.cache/caving-manager-build the first time.
# Usage: ./appimage.sh
set -e
cd "$(dirname "$0")"
here="$PWD"
export QMAKE="${QMAKE:-$(command -v qmake6 || command -v qmake)}"
# Run the tool AppImages without FUSE.
export APPIMAGE_EXTRACT_AND_RUN=1

tools="${XDG_CACHE_HOME:-$HOME/.cache}/caving-manager-build"
mkdir -p "$tools"
for t in linuxdeploy/linuxdeploy linuxdeploy-plugin-qt/linuxdeploy-plugin-qt; do
    f="$tools/$(basename "$t")-x86_64.AppImage"
    if [ ! -x "$f" ]; then
        echo "Downloading $(basename "$f")"
        curl -fL -o "$f.part" "https://github.com/linuxdeploy/$(dirname "$t")/releases/download/continuous/$(basename "$t")-x86_64.AppImage"
        chmod +x "$f.part" && mv "$f.part" "$f"
    fi
done

cargo build --release

app="$here/target/appimage/AppDir"
rm -rf "$app"
mkdir -p "$app/usr/share/caving-manager"
# The route PDF converter (still needs Python with PyMuPDF on the PC).
cp ../tools/pdf_to_mobile.py "$app/usr/share/caving-manager/"

desktop="$here/target/appimage/caving-manager.desktop"
cat > "$desktop" <<EOF
[Desktop Entry]
Type=Application
Name=Caving Manager
Comment=Install the Caving app and manage its library over USB
Exec=caving-manager
Icon=caving-manager
Terminal=false
Categories=Utility;
StartupWMClass=caving-manager
EOF

icons=""
for s in 16 32 48 64 128 256; do
    mkdir -p "$here/target/appimage/icons/${s}x${s}"
    cp "icons/caving-manager-$s.png" "$here/target/appimage/icons/${s}x${s}/caving-manager.png"
    icons="$icons -i $here/target/appimage/icons/${s}x${s}/caving-manager.png"
done

# The Qt plugin folder of a desktop install also holds the desktop's own plugins (e.g. KDE's
# kimg_* image formats, icon engine and Plasma theme), which drag in many libraries or fail to
# deploy. linuxdeploy-plugin-qt takes every plugin it finds, so it gets a filtered copy that keeps
# only Qt's own (libq*) plugins in those folders, via a qmake wrapper.
real_qmake="$QMAKE"
qt_plugins="$("$real_qmake" -query QT_INSTALL_PLUGINS)"
filtered="$here/target/appimage/qt-plugins"
rm -rf "$filtered"
mkdir -p "$filtered"
for d in "$qt_plugins"/*/; do
    n="$(basename "$d")"
    case "$n" in
        imageformats|iconengines|platformthemes)
            mkdir -p "$filtered/$n"
            for f in "$d"libq*.so; do [ -e "$f" ] && ln -s "$f" "$filtered/$n/"; done ;;
        *) ln -s "${d%/}" "$filtered/$n" ;;
    esac
done
wrapper="$here/target/appimage/qmake"
cat > "$wrapper" <<EOF
#!/bin/sh
if [ "\$1" = "-query" ] && [ "\$2" = "QT_INSTALL_PLUGINS" ]; then echo "$filtered"; exit 0; fi
if [ "\$1" = "-query" ] && [ -z "\$2" ]; then
    "$real_qmake" -query | sed "s|^QT_INSTALL_PLUGINS:.*|QT_INSTALL_PLUGINS:$filtered|"; exit 0
fi
exec "$real_qmake" "\$@"
EOF
chmod +x "$wrapper"
export QMAKE="$wrapper"

# QML imports (QtQuick.Controls, Dialogs, Pdf, ...) are found by scanning qml/. Both X11 and
# Wayland are bundled.
export QML_SOURCES_PATHS="$here/qml"
# The app's own QML module is compiled into the exe; this lets the scanner resolve its import.
export QML_MODULES_PATHS="$here/target/cxxqt/qml_modules"
# linuxdeploy's bundled strip is too old for current distro libraries (.relr.dyn sections).
export NO_STRIP=1
export EXTRA_PLATFORM_PLUGINS="libqwayland.so"
mkdir -p "$here/dist"
cd "$here/dist"
rm -f Caving_Manager-x86_64.AppImage
# Start the exe by its real path: run through a symlinked AppRun inside the mounted image, Qt
# takes the image root as the app folder and misses qt.conf (and so every plugin).
apprun="$here/target/appimage/AppRun"
printf '%s\n' '#!/bin/sh' \
    'here="$(dirname "$(readlink -f "$0")")"' \
    'exec "$here/usr/bin/caving-manager" "$@"' > "$apprun"
chmod +x "$apprun"

"$tools/linuxdeploy-x86_64.AppImage" \
    --appdir "$app" \
    -e "$here/target/release/caving-manager" \
    -d "$desktop" $icons \
    --custom-apprun "$apprun" \
    --plugin qt

# The Qt plugin skips Wayland's EGL buffer integration, without which Qt Quick can't create an
# OpenGL context on Wayland and aborts. Add it, with its libraries, then pack.
gfx="$app/usr/plugins/wayland-graphics-integration-client"
mkdir -p "$gfx"
cp "$qt_plugins"/wayland-graphics-integration-client/*.so "$gfx/"
LDAI_OUTPUT="Caving_Manager-x86_64.AppImage" "$tools/linuxdeploy-x86_64.AppImage" \
    --appdir "$app" \
    --deploy-deps-only "$gfx" \
    --output appimage
echo "Done: $here/dist/Caving_Manager-x86_64.AppImage"
