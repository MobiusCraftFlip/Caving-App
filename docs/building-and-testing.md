# Building and testing

## Android app

**Needs:** the Android SDK (platform 36 and build-tools) and a JDK 17–25. Android Studio
installs both: its bundled JDK is the `jbr` folder in its install folder. Gradle finds the SDK
from `sdk.dir` in `local.properties` (Android Studio writes it; it's gitignored), else from
`ANDROID_HOME`. Android Studio's default SDK folder is `%LOCALAPPDATA%\Android\Sdk` on Windows,
`~/Android/Sdk` on Linux and `~/Library/Android/sdk` on macOS.

Windows (PowerShell):

```powershell
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"   # if java isn't on PATH
.\gradlew.bat assembleDebug          # app\build\outputs\apk\debug\app-debug.apk
.\gradlew.bat testDebugUnitTest      # JVM unit tests
.\gradlew.bat assembleRelease        # minified, signed with the debug key (personal sideload)
```

Linux and macOS:

```sh
export ANDROID_HOME=~/Android/Sdk     # if there's no local.properties
./gradlew assembleDebug               # app/build/outputs/apk/debug/app-debug.apk
./gradlew testDebugUnitTest
./gradlew assembleRelease
```

Install on a phone with USB debugging enabled:

```sh
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Or use the desktop manager's **Build debug APK & install**. Use the **debug** build if you want
the manager to manage files (see [management-app.md](management-app.md)).

**Low-memory machines:** Gradle, the Kotlin daemon and the test JVM can run out of memory (on
Windows: "paging file is too small"). Build one thing at a time, and if needed (use `./gradlew`
on Linux and macOS):

```powershell
.\gradlew.bat assembleDebug "-Dorg.gradle.jvmargs=-Xmx1200m -XX:+UseSerialGC" "-Pkotlin.compiler.execution.strategy=in-process"
```

**Signing:** each machine has its own debug key (`~/.android/debug.keystore`), and an APK signed
with one won't install over one signed with another ("signatures do not match"); uninstalling
first deletes the app's library. To build on several machines, share one debug key between them.
`app/build.gradle.kts` signs debug and release builds with `debug.keystore` in the project folder
(gitignored) or, failing that, the file named by `caving.debugKeystore` in
`~/.gradle/gradle.properties`, for example:

```properties
caving.debugKeystore=/home/you/.android/caving-app-debug.keystore
```

Without either, Gradle uses the machine's own debug key.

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

**Needs:** Rust, a C++ compiler, and Qt 6 (6.8 or newer) with the Qt Declarative (QML) and
**QtPdf** modules. The build finds Qt through `qmake`: set `QMAKE` to its path, or have `qmake6`
or `qmake` on `PATH`. **Convert route PDF…** also needs Python 3 with PyMuPDF
(`pip install pymupdf`), and text search needs Tesseract and poppler (see
[management-app.md](management-app.md#searching-text-in-images-and-pdfs-ocr)).

| Script | Windows | Linux |
|---|---|---|
| Build and run | `.\run.ps1 [-Release]` | `./run.sh [--release]` |
| Standalone build with Qt bundled, in `dist` | `.\deploy.ps1` (windeployqt) | `./appimage.sh` (AppImage) |
| Add to the app menu, for this user | `.\install-desktop.ps1` (Start menu) | `./install-desktop.sh` (app menu) |

### Windows

Needs Rust with the MSVC toolchain (`rustup default stable-msvc`), Visual Studio's C++ build
tools, and Qt 6 for MSVC (e.g. `msvc2022_64`) with the **`qtpdf`** module, from the Qt online
installer or aqtinstall. The scripts find Qt from `QT_DIR` (e.g. `C:\Qt\6.8.3\msvc2022_64`),
then `QMAKE`, then `qmake` on `PATH`, then the newest `C:\Qt\6.*\msvc*_64`; see `qt-env.ps1`.

Installing Qt with `qtpdf` using aqtinstall:

```powershell
pip install aqtinstall
python -m aqt install-qt windows desktop 6.8.3 win64_msvc2022_64 -m qtpdf -O C:\Qt
```

```powershell
cd management_app
.\run.ps1               # debug build + run
.\run.ps1 -Release      # optimised build + run
.\deploy.ps1            # release + windeployqt into .\dist (runs without Qt installed)
.\install-desktop.ps1   # deploy.ps1, then a Start menu shortcut to dist\caving-manager.exe
. .\qt-env.ps1; cargo test   # unit tests, with QMAKE and PATH set as the scripts do
```

The Start menu shortcut starts in the project folder, so the manager finds the APK, Gradle and
`tools\`.

### Linux

Builds against the system Qt 6 (6.11 tested on Arch). Needs Rust, a C++ compiler, and Qt 6's
base, Declarative and PDF modules. On Arch, QtPdf ships in `qt6-webengine`:

```sh
sudo pacman -S --needed qt6-base qt6-declarative qt6-webengine android-tools python-pymupdf
```

On other distros, install the Qt 6 base, Declarative (QML) and PDF development packages (QtPdf
is often packaged with Qt WebEngine), adb, and PyMuPDF (or `pip install pymupdf`).

```sh
cd management_app
./run.sh              # debug build + run
./run.sh --release    # optimised build + run
cargo test            # unit tests (set QMAKE if qmake6 isn't on PATH)
./install-desktop.sh  # release build + app-menu entry with the icon
./appimage.sh         # portable build: dist/Caving_Manager-x86_64.AppImage
```

`run.sh` also works on macOS with Qt 6 installed, but that isn't tested.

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

It bundles the build machine's libraries, so it needs a distro with an equally recent glibc. If
the system Qt is built for `x86-64-v3` (as on CachyOS), it also needs a CPU with AVX2 (Haswell /
2013 or newer).

If `local.properties` names an SDK that isn't on this machine (for example, a project folder
shared with Windows), adb is found on `PATH` instead (or set `$ADB` / `$ANDROID_HOME`). Without
adb, the manager's **Install adb…** downloads Google's platform-tools instead (see
[management-app.md](management-app.md#downloading-adb)). The phone needs a udev rule for non-root
access; Arch's `android-udev` package provides one.

The manager's **Build debug APK & install** sets `ANDROID_HOME` to Android Studio's default SDK
folder itself when it isn't set, and uses `$JAVA_HOME`, else Android Studio's bundled JDK, else
`java` from `PATH`.

### Both platforms

After editing `icons/caving-manager.svg`, re-render the PNGs and `.ico`:

```sh
cd management_app/icons
for s in 16 24 32 48 64 128 256; do rsvg-convert -w $s -h $s caving-manager.svg -o caving-manager-$s.png; done
magick caving-manager-{16,24,32,48,64,128,256}.png caving-manager.ico
```

In PowerShell (with `rsvg-convert` and ImageMagick on `PATH`):

```powershell
cd management_app\icons
$sizes = 16, 24, 32, 48, 64, 128, 256
foreach ($s in $sizes) { rsvg-convert -w $s -h $s caving-manager.svg -o "caving-manager-$s.png" }
magick ($sizes | ForEach-Object { "caving-manager-$_.png" }) caving-manager.ico
```

The Android app uses the same artwork as an adaptive icon (`app/src/main/res/mipmap-anydpi-v26/`):
`drawable/ic_launcher_background.xml` (the sky), `ic_launcher_foreground.xml` (the scene, in the
SVG's coordinates offset by 34 so the 256 tile fills the visible 72 dp) and
`ic_launcher_monochrome.xml` (Android 13 themed icons). Copy changes to the SVG's paths across by hand.

Some tests are ignored by default because they need a phone, a server, a network or files of
your own. Run one with `cargo test <name> -- --ignored`:

| Test | Needs |
|---|---|
| `device_round_trip` | a phone with the debug app installed, connected over USB |
| `real_download` | internet access (downloads platform-tools from Google into a temp folder) |
| `cloud_round_trip` | an S3 bucket: `CAVING_S3_TEST` set to the settings as JSON (see `src/cloud.rs`) |
| `real_files` | `CAVING_OCR_TEST` set to `;`-separated image or PDF paths, plus Tesseract and poppler |
| `app_written` | `CAVING_SIDECAR_TEST` set to the sidecar file written by the app's `SidecarTest` |

The `device_round_trip` test creates `__manager_test` in the phone's library, then:
uploads a file and a nested folder (including a name with an apostrophe), lists them, renames
(and checks that renaming onto an existing name fails), downloads and compares, and deletes.

If the manager is open, `cargo build` can't overwrite its exe. Close it first, or build into
another `CARGO_TARGET_DIR`.

## Tools

`tools/pdf_to_mobile.py` converts PDF route descriptions into mobile-friendly Markdown (see
[library-and-viewers.md](library-and-viewers.md#converting-pdf-route-descriptions)). It needs
`pip install pymupdf`. Run the tools with `python` on Windows and `python3` on Linux.

`tools/split_cncc_topos.py` was used once to split the CNCC combined rigging-topo PDF into one
file per cave. Ease Gill caves go to the Ease Gill folder as `Rigging Topo - <cave>.pdf`. It
needs `pypdf` and poppler's `pdftotext`. A page whose first line contains "Version:" starts a new
cave; pull-through safety pages attach to the following cave.

## Continuous integration (Jenkins)

The [Jenkinsfile](../Jenkinsfile) at the root is a declarative pipeline. For each platform it runs
`gradlew testDebugUnitTest` (with JUnit reports) and then `cargo test --locked` in
`management_app/`, on agents chosen by label:

| Label | Needs |
|---|---|
| `linux` | JDK 17–25, the Android SDK (`ANDROID_HOME`), Rust, a C++ compiler, Qt 6.8+ (`qmake6` or `qmake` on PATH, or `QMAKE`) |
| `windows` | The same, with Rust's MSVC toolchain, Visual Studio's C++ build tools and Qt for MSVC, found by `qt-env.ps1` (`QT_DIR`, `QMAKE`, PATH or `C:\Qt`) |

Set up a **Pipeline** (or **Multibranch Pipeline**) job that reads `Jenkinsfile` from the
repository. The build parameters **LINUX** and **WINDOWS** skip a platform, for example when
there's no Windows agent. Only the plugins in Jenkins' suggested set are used (Pipeline, JUnit).
The ignored tests, which need a phone or an S3 server, don't run.
