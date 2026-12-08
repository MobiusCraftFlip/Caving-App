# Building and testing

## Android app

**Needs:** the Android SDK (platform 37.1 and build-tools) and a JDK 17–25. Android Studio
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

Or use the desktop manager's **Build debug APK & install** or **Build release APK & install**. The manager can manage the files of
a debug or a release build (see [management-app.md](management-app.md)).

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
| `LibraryLocationTest` | moving an old private library to shared storage, and falling back when shared storage can't be written |

### Integration tests on an emulator

These run the real app on an Android emulator. They **reinstall the app, clear its library and
change device settings** (a PIN lock, aeroplane mode), so the scripts refuse to run on a phone (set `CAVING_TEST_ALLOW_PHONE=1` to override).
Start an emulator (Android Studio's Device Manager, or `emulator -avd <name>`), then:

```sh
tools/integration-tests.sh       # Linux and macOS
.\tools\integration-tests.ps1    # Windows
```

The script picks the emulator from `ANDROID_SERIAL` or the only `emulator-*` in `adb devices`,
so a phone can stay plugged in. It turns off animations, runs the app's instrumented tests, then
installs the app and its test APK and runs the manager's emulator tests.

**App, instrumented** (`app/src/androidTest`, `gradlew connectedDebugAndroidTest`). Test files
are made on the device (PNGs drawn on a bitmap, PDFs from `PdfDocument`), for a fictional cave.

| Test | Covers |
|---|---|
| `LibraryUiTest` | through the real UI: browsing with document types, new folder, rename keeping the mark and sidecar, Mark as, Move (mark, sidecar and rewritten topo path), Delete, Markdown, PDF, a survey's topo marker opening the topo, the cave-mode checklist |
| `NoteEditorTest` | autosave while typing, and saving when the editor is left before the autosave runs |
| `StorageTest` | the library is in the app's shared folder, a private library moves across filesystems, cloud settings sent by the manager are imported and deleted |
| `CaveModeTest` | cave mode with UI Automator, across the lock screen: entering it from the checklist, showing over a PIN-locked lock screen, getting back in from the notification after Home, exiting only after the PIN, the screen turning itself off 15 s after being woken (device admin), and an SMS queued in aeroplane mode sending when the signal comes back |
| `ManagerInteropTest` | the app's half of the manager ↔ app test; skipped unless run by it |
| `CloudSyncInteropTest` | the app's half of the end-to-end cloud test; skipped unless run by it |

**Manager ↔ app** (`management_app/src/emulator_tests.rs`, `#[ignore]`d unless asked for). The
manager's real `Adb` code uploads a cave folder, marks files, writes a sidecar with a topo, a
route and a scale, moves the survey and renames a file. Then `ManagerInteropTest` checks, through
the app's `LibraryRepository`, that the app sees all of it, and makes changes of its own (a
folder, a note, a drawn route, a new mark, a move), which the manager then checks over adb. A
second test round-trips awkward names, nested folders and a 3 MB file.

**Cloud, end to end** (`emulator_cloud_sync_end_to_end`, with an S3 server). The manager fills
the cloud library (a survey with its mark and sidecar, a topo, notes), then sends its settings
to the phone as **Send to phone** does. `CloudSyncInteropTest` syncs through the library's
sync button, checks the app has everything, then writes a note, marks a file, deletes one and
draws a route, and syncs again; the manager then finds those changes in the bucket. The
emulator reaches the server through `adb reverse`, at the same address as the computer.
With `CAVING_S3_TEST` set, the scripts also run the manager's `cloud_round_trip` and
`real_server_requests_and_errors` and the app's `SyncTest.realServer`.

`tools/garage-test-server.sh` (Docker) starts a throwaway Garage, the same S3 server as the real
cloud library, on 127.0.0.1:3900 and prints the settings; CI does the same:

```sh
export CAVING_S3_TEST="$(tools/garage-test-server.sh start)"
tools/integration-tests.sh
tools/garage-test-server.sh stop
```

`CaveModeTest` sets a PIN (1234), the device admin and aeroplane mode, and undoes them; the
scripts clear the PIN again at the end in case the test process crashed. When a cave-mode step
fails, a screenshot and the UI hierarchy are saved in `/data/local/tmp/caving-test-screens`
on the emulator (`adb pull` it).

To run the manager's emulator tests alone:

```sh
./gradlew installDebug installDebugAndroidTest   # then open the app once
cd management_app
CAVING_TEST_SERIAL=emulator-5554 cargo test emulator_ -- --ignored --test-threads=1
```

Closing a test's activity after visiting the note screen through the app's navigation trips
a Navigation lifecycle check ("State must be at least 'CREATED'") that real use doesn't (checked
by hand with rotation and with Android destroying the activity), so `NoteEditorTest` hosts the
editor directly.

### On-device checks worth repeating after changes

1. Import a PDF, image and `.md` file; turn aeroplane mode on; all open.
2. Enter cave mode, lock, press power: the app appears without unlocking. Press Home, then tap
   the notification on the lock screen: back in. (`CaveModeTest` covers this on an emulator;
   phones' own lock-screen settings, e.g. Samsung's, still need a check by hand.)
3. Queue an SMS in aeroplane mode, turn aeroplane mode off from the lock screen: the status goes
   through searching → signal found, and the message sends. (Covered on an emulator, whose
   radio always accepts the message.)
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

The manager's **Build debug/release APK & install** buttons set `ANDROID_HOME` to Android Studio's default SDK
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

## Continuous integration (GitHub Actions)

[.github/workflows/test.yml](../.github/workflows/test.yml) runs on every push to `main`, every
pull request, and by hand from the Actions tab. It has two jobs:

| Job | Runs on | Does |
|---|---|---|
| Android unit tests | `ubuntu-latest` (they run on the JVM, so one OS is enough) | JDK 17 and the runner's Android SDK, then `gradlew testDebugUnitTest`. The HTML test report is uploaded when a test fails. |
| Manager unit tests | `ubuntu-latest` and `windows-latest` | Qt 6.8 with QtPdf (installed by `install-qt-action`, MSVC build on Windows) and stable Rust, then `cargo test --locked` in `management_app/` |

Gradle, Cargo and Qt downloads are cached between runs. The ignored tests, which need a phone or
an S3 server, don't run.

[.github/workflows/integration.yml](../.github/workflows/integration.yml) runs the
[integration tests](#integration-tests-on-an-emulator) on the same events: it builds everything,
starts an emulator on `ubuntu-latest` with KVM (`android-emulator-runner`), on Android 12 (API 31)
and Android 15 (API 35), and runs `tools/integration-tests.sh`. The booted emulator is saved
as a snapshot and cached, so later runs resume it instead of cold-booting; runs don't save their
changes back to it. Gradle's configuration cache is on (`gradle.properties`), for local builds too.

**Test results on pull requests.** Failing tests show as annotations on the pull request (and on
the run), and each run's summary has a table of results (`mikepenz/action-junit-report`, in
annotation-only mode so it works with Dependabot's read-only token too).

**HTML test reports.** Both workflows upload their HTML reports as artifacts on every run,
passed or failed. When a run finishes, whatever its result, [.github/workflows/reports.yml](../.github/workflows/reports.yml) copies them
into the S3 bucket `caving-reports` on the project's Garage server, which serves it as a website
at <https://caving-reports.k3s.scoutdev.org/>:
`main/` lists every run on `main` and `pr/<number>/` every run of that pull request, newest first,
with the latest of each workflow at the top; each pull request has a comment linking to its
latest reports, updated after every run. The bucket is only ever added to: each run (and each
re-run attempt) gets its own folder, `<run id>-<attempt>-<workflow>/`, and nothing is deleted or
overwritten except the index pages, so old and closed pull requests' reports stay. Running the
workflow by hand rebuilds the index pages. It writes with a Garage key that may only read and
write that bucket,
kept in the repository's Actions secrets `REPORTS_S3_ACCESS_KEY_ID` and
`REPORTS_S3_SECRET_ACCESS_KEY`. The workflow runs with the repository's permissions but only copies report artifacts
(with the default branch's `.github/scripts/test-reports.sh`), and pull requests from forks
aren't published, since their HTML would run on the site. Locally, they're in
`app/build/reports/androidTests/connected/debug/index.html` (instrumented) and
`app/build/reports/tests/testDebugUnitTest/index.html` (unit tests).
