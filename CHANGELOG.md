# Changelog

All notable changes to the Caving app and the Caving Manager are recorded here.
The format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and versions follow
[Semantic Versioning](https://semver.org/). Both the Android app and the manager are at 0.1.0 and
haven't had a release yet.

## [Unreleased]

The first version of the app and the manager.

### Android app

#### Library and documents
- The library is a folder of PDFs, images, Markdown files and notes on the phone, with a folder
  browser, import, rename, move and delete.
- The library is kept in the app's folder in shared storage
  (`Android/data/com.caving.app/files/library`), where a computer can reach it over USB with a
  release build. A library in private storage from an older version is moved there on first start.
  If that folder can't be written (for example it was created over adb before the app first
  ran), the app keeps the library in private storage instead of failing to start.
- PDFs and images can be marked as a **survey**, **route description** or **rigging topo**, each
  shown with its own icon. Marks are kept in a `.doctypes` file in each folder, so they stay with
  the files when they're renamed or moved.
- Favourites, pinned at the top of the trip folder and kept in view when a folder is opened.
- One note file per cave trip.

#### Viewers
- Deep zoom for large images and PDFs: the visible area is rendered at screen resolution, and
  the zoom limit depends on how much detail the source really has. EXIF-rotated scans are sharp too.
- The zoom position is remembered for each document.
- PDFs and images are always shown in their real colours.
- Markdown viewer with a Contents menu, embedded pictures and a remembered position.
- **Rigging topos on a survey**: markers that open the topo when tapped. Missing topos are shown
  in grey.
- **Routes on a survey**: drawing and editing lines over a survey, with undo and eight colours.
- **Measuring**: a ruler, and Set scale from the survey's scale bar, with distances shown in metres
  or kilometres.
- Topo markers, routes and the scale are kept in a sidecar `.toml` file beside the survey,
  shared with the manager. The sidecar follows its document when it's moved, renamed or deleted.

#### Cave mode
- Built for aeroplane mode: everything the app needs is on the phone, and nothing runs in the
  background.
- The whole library can be browsed in cave mode.
- Calls and SMS use the phone's contacts. SMS is sent even when the signal state is unknown.
- A trip summary, and a lock-screen notification to get back into the app. It uses a channel
  that makes no sound but isn't "silent", because stock Android hides silent notifications on
  the lock screen by default.
- The screen turns off when idle (via device admin): 15 s if it was woken and left untouched (this
  was only scheduled the first time cave mode opened, not on later wakes; fixed), or a
  chosen time after the last touch. If it's only being tapped (pocket touches) it turns off 1 min
  after the last real use; typing counts as use.

#### Cloud sync
- Syncs the whole library, including the `.doctypes` files, with an S3 bucket, only when
  **Sync** is tapped above ground.
- Conflicts are handled, and a sync is refused if the bucket is suddenly empty after earlier syncs.
- Settings and progress are shown in the library.

### Caving Manager (desktop, Windows and Linux)

#### Phone and app
- Installs the app from an APK, or builds the debug or release APK with Gradle and installs it.
- Launches and force-stops the app.
- Checks the app's version, and works when the app isn't installed.
- **Install adb… / Update adb…** downloads Google's newest stable platform-tools, checked against
  the size and SHA-1 in Google's SDK index. An adb that's already installed is used first.
- Gives a hint when the phone has no udev rules on Linux.

#### Library
- Browses the app's library over USB. Files and folders can be uploaded (including by drag and
  drop from the file manager), downloaded, renamed, created and deleted.
- Works with release builds of the app: it uses plain `adb shell` and `adb push` on the app's
  shared folder instead of `run-as`, which needed a debug build. Android 11's adb can't reach apps'
  folders, so on Android 11 phones the manager says so instead of managing files.
- **Move to…** and drag and drop onto folders and **↑ Up**. Moves take the document's mark and its
  sidecar along and rewrite topo paths. A move is refused if it would overwrite something or
  move a folder into itself.
- Marks files as survey, route description or rigging topo, with a type column.
- **Cloud library**: works on the shared S3 bucket the same way as the phone. Moves between the
  phone and the cloud are refused.

#### Viewer
- Views PDFs, images and Markdown (with a table of contents), each in its own tab.
- Rigging topo markers on surveys: add, drag, edit and remove them, and open the topo in the next
  tab.
- Draws and edits routes, sets the scale and measures. Route lengths are shown once the scale is
  set.
- **Layers ▾** chooses which topos, routes and scale bar are drawn.
- Searches the text in images and PDFs (**Ctrl+F**), found with OCR (Tesseract and poppler). The
  text is found once and kept in the sidecar file.
- **Convert route PDF…** converts a PDF route description, uploads the result and marks it.

#### Platforms
- Runs on Windows, with `run.ps1`, a standalone build (`deploy.ps1`) and a Start menu entry
  (`install-desktop.ps1`). The scripts find Qt by themselves (`qt-env.ps1`), or from `QT_DIR`.
- Runs on Linux against the system Qt 6, with `run.sh`, an app-menu entry (`install-desktop.sh`)
  and an AppImage build script (`appimage.sh`).
- Finds Android Studio's JDK and SDK in their default folders on each OS, and runs the PDF
  converter with `python3` where there's no `python`.
- Has a new icon (a cave entrance with a caver's lamp), also used for the Android app.

### Tools
- `tools/pdf_to_mobile.py` converts a PDF route description into Markdown for the phone, with
  reflowed text, detected headings and embedded pictures.
- `tools/split_cncc_topos.py` splits CNCC rigging topo PDFs.

### Project
- A README, and documentation in `docs/`.
- Builds on Linux with `ANDROID_HOME`. A gitignored `debug.keystore` (or one named in
  `~/.gradle/gradle.properties`) signs debug builds the same way on every machine.
- Licensed under the GNU General Public License v3.0 or later. `LICENSES/` holds the licence
  text and the licences of the third-party software used.
- A GitHub Actions workflow (`.github/workflows/test.yml`) runs the Android unit tests on Linux
  and the manager unit tests on Linux and Windows.
- Integration tests on an Android emulator: instrumented tests drive the app's UI and check the
  library on disk, and the manager's emulator tests work on the same library as the app and check
  each other's changes. `tools/integration-tests.sh` (or `.ps1`) runs them, refusing to run on a
  phone; `.github/workflows/integration.yml` runs them in CI on Android 12 and 15.
- End-to-end tests: cave mode across the lock screen with UI Automator, and cloud sync from the
  manager through S3 to the app and back, against Garage (`tools/garage-test-server.sh`) in CI.
- Test results on pull requests: failures as annotations, a results table in each run's summary,
  and the HTML reports of `main` and each pull request on a website, linked from a comment.

[Unreleased]: https://forge.scoutdev.org/orson/cave_app/commits/branch/main
