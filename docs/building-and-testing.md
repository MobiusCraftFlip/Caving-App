# Building and testing

## Android app

**Needs:** Android SDK (path in `local.properties` as `sdk.dir`) and JDK 17+. Android Studio's
bundled `jbr` works.

```powershell
$env:JAVA_HOME = "D:\Program Files\Android\Android Studio\jbr"
.\gradlew.bat assembleDebug          # app\build\outputs\apk\debug\app-debug.apk
.\gradlew.bat testDebugUnitTest      # JVM unit tests
.\gradlew.bat assembleRelease        # minified, signed with the debug key (personal sideload)
```

Install on a phone with USB debugging enabled:

```powershell
adb install -r app\build\outputs\apk\debug\app-debug.apk
```

Or use the desktop manager's **Build debug APK & install**. Use the **debug** build if you want
the manager to manage files (see [management-app.md](management-app.md)).

**Low-memory machines:** Gradle, the Kotlin daemon and the test JVM can run out of commit memory
("paging file is too small"). Build one thing at a time, and if needed:

```powershell
.\gradlew.bat assembleDebug "-Dorg.gradle.jvmargs=-Xmx1200m -XX:+UseSerialGC" "-Pkotlin.compiler.execution.strategy=in-process"
```

### Unit tests (`app/src/test`)

| Test | Covers |
|---|---|
| `LibraryRepositoryTest` | create/rename/move/delete, name sanitising and de-duplication, path escape rejection, notes, one trip note per trip |
| `PrefsPathTest` | favourites following renames and moves, and dropping on delete |

### On-device checks worth repeating after changes

1. Import a PDF, image and `.md` file; turn aeroplane mode on; all open.
2. Enter cave mode, lock, press power: the app appears without unlocking. Press Home, then tap
   the notification on the lock screen: back in.
3. Queue an SMS in aeroplane mode, turn aeroplane mode off from the lock screen: the status goes
   through searching → signal found, and the message sends.
4. Zoom into a large survey scan: it sharpens about ¼ s after you stop moving.
5. Exit asks for an unlock; the trip summary lists the trip notes.

## Desktop manager

**Needs:** Rust (MSVC toolchain), Visual Studio C++ build tools, Qt 6.8 for MSVC 2022 with the
**`qtpdf`** module (expected at `D:\Qt\6.8.3\msvc2022_64`; set `QT_DIR` to override). The
**Convert route PDF…** button also needs Python with PyMuPDF (`pip install pymupdf`).

Adding `qtpdf` to an existing Qt install with aqtinstall:

```powershell
pip install aqtinstall
python -m aqt install-qt windows desktop 6.8.3 win64_msvc2022_64 -m qtpdf -O D:\Qt
```

```powershell
cd management_app
.\run.ps1             # debug build + run
.\run.ps1 -Release    # optimised build + run
.\deploy.ps1          # release + windeployqt into .\dist (runs without Qt installed)
cargo test            # unit tests (set QMAKE and PATH as run.ps1 does)
cargo test -- --ignored   # round trip against a connected phone, and a real platform-tools download (Linux)
```

### Linux

Builds against the system Qt 6 (6.11 tested on CachyOS/Arch, where QtPdf ships in
`qt6-webengine`). Needs Rust, a C++ compiler, and:

```sh
sudo pacman -S --needed qt6-base qt6-declarative qt6-webengine android-tools python-pymupdf
cd management_app
./run.sh              # debug build + run
./run.sh --release    # optimised build + run
QMAKE=qmake6 cargo test
./install-desktop.sh  # release build + app-menu entry with the icon
./appimage.sh         # portable build: dist/Caving_Manager-x86_64.AppImage
```

**Portable AppImage** (`appimage.sh`): one file with Qt, the QML modules (including QtPdf) and the
X11 and Wayland plugins bundled; copy it anywhere and run it. It downloads linuxdeploy and its Qt
plugin into `~/.cache/caving-manager-build` the first time. Outside the project folder it has no
default APK and can't build one, but everything else works; **Convert route PDF…** uses the
`pdf_to_mobile.py` shipped inside (Python with PyMuPDF is still needed on the PC), and
**Install adb…** covers PCs without adb. Workarounds in the script, each commented there:

- desktop plugins in the system Qt (KDE's `kimg_*` etc.) are filtered out via a `qmake` wrapper
- the app's own QML module is compiled in, so `QML_MODULES_PATHS` points the scanner at it
- `NO_STRIP=1`, as linuxdeploy's `strip` is older than current distro libraries
- Wayland's EGL buffer plugin (`wayland-graphics-integration-client`) is added by hand
- a script `AppRun` starts the exe by its real path, or Qt misses `qt.conf` inside the mount

It bundles this machine's libraries, so it needs a distro with an equally recent glibc, and with
CachyOS's `x86-64-v3` Qt packages a CPU with AVX2 (Haswell / 2013 or newer).

After editing `icons/caving-manager.svg`, re-render the PNGs and `.ico`:

```sh
cd management_app/icons
for s in 16 24 32 48 64 128 256; do rsvg-convert -w $s -h $s caving-manager.svg -o caving-manager-$s.png; done
magick caving-manager-{16,24,32,48,64,128,256}.png caving-manager.ico
```

The Android app uses the same artwork as an adaptive icon (`app/src/main/res/mipmap-anydpi-v26/`):
`drawable/ic_launcher_background.xml` (the sky), `ic_launcher_foreground.xml` (the scene, in the
SVG's coordinates offset by 34 so the 256 tile fills the visible 72 dp) and
`ic_launcher_monochrome.xml` (Android 13 themed icons). Copy changes to the SVG's paths across by hand.

The Windows `sdk.dir` in `local.properties` doesn't exist on Linux, so adb is found on `PATH`
(or set `$ADB` / `$ANDROID_HOME`). Without `android-tools`, the manager's **Install adb…** downloads
Google's platform-tools instead (see [management-app.md](management-app.md#downloading-adb)). The phone needs a udev rule for non-root access; Arch's
`android-udev` package provides one.

Building the Android app on Linux needs a JDK 17–25 (`sudo pacman -S jdk21-openjdk`) and the
Android SDK (platform 36, build-tools), e.g. Android Studio's default `~/Android/Sdk`.
`local.properties` names the Windows SDK and is shared with Windows, so leave it alone: Gradle
falls back to `$ANDROID_HOME` when that path doesn't exist.

```sh
ANDROID_HOME=~/Android/Sdk ./gradlew assembleDebug
ANDROID_HOME=~/Android/Sdk ./gradlew testDebugUnitTest
```

The manager's **Build debug APK & install** sets `ANDROID_HOME` to Android Studio's default SDK
folder itself when it isn't set, and uses `java` from `PATH`.

**Signing:** each machine has its own debug key (`~/.android/debug.keystore`), and an APK signed
with one won't install over the other ("signatures do not match"); uninstalling first deletes the
app's library. So `app/build.gradle.kts` signs with the shared key (the Windows machine's), taken from
`debug.keystore` in the project folder (gitignored) or, failing that, the file named by
`caving.debugKeystore` in `~/.gradle/gradle.properties` (on the Linux machine:
`~/.android/caving-app-debug.keystore`). Without either, Gradle uses the machine's own key.

The ignored `device_round_trip` test creates `__manager_test` in the phone's library, then:
uploads a file and a nested folder (including a name with an apostrophe), lists them, renames
(and checks that renaming onto an existing name fails), downloads and compares, and deletes.

If the manager is open, `cargo build` can't overwrite its exe. Close it first, or build into
another `CARGO_TARGET_DIR`.

## Tools

`tools/pdf_to_mobile.py` converts PDF route descriptions into mobile-friendly Markdown (see
[library-and-viewers.md](library-and-viewers.md#converting-pdf-route-descriptions)). It needs
`pip install pymupdf`.

`tools/split_cncc_topos.py` was used once to split the CNCC combined rigging-topo PDF into one
file per cave. Ease Gill caves go to the Ease Gill folder as `Rigging Topo - <cave>.pdf`. It
needs `pypdf` and poppler's `pdftotext`. A page whose first line contains "Version:" starts a new
cave; pull-through safety pages attach to the following cave.
