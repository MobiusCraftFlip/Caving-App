# Caving Manager

Desktop companion for the Caving Android app (Rust + Qt 6/QML via [cxx-qt](https://github.com/KDAB/cxx-qt)),
for Windows and Linux. Everything goes through `adb` over USB:

- **Install** the app from an APK, or **build** the debug APK with Gradle and install it.
- **Launch / force stop** the app.
- **Manage the offline library** on the phone: browse folders, upload files or whole folders
  (buttons, or drag and drop from the file manager), download, rename, create folders and delete.

The library is in the app's folder in shared storage
(`/sdcard/Android/data/com.caving.app/files/library`), which adb can reach with any build of
the app, release included. Open the app once after installing it, so the folder exists.
Android 11 is the exception: its adb can't reach apps' folders, so file management doesn't work
on Android 11 phones (10 and earlier, and 12 and later, are fine).

`adb` is found via `$ADB`, then the SDK in the project's `local.properties`, `$ANDROID_HOME`, then `PATH`.
If there's none, **Install adb…** downloads Google's platform-tools (checked against Google's SHA-1) into a per-user folder.

## Build & run

Needs Rust, a C++ compiler, and Qt 6 (6.8 or newer) with the QML and `qtpdf` modules. On Windows
that means Rust's MSVC toolchain, Visual Studio's C++ tools and Qt for MSVC. Converting route
PDFs also needs Python 3 with `pip install pymupdf`.

Windows (PowerShell). The scripts find Qt from `QT_DIR`, `QMAKE`, `PATH` or `C:\Qt` (see
`qt-env.ps1`):

```powershell
.\run.ps1               # debug build + run
.\run.ps1 -Release      # optimised
.\deploy.ps1            # standalone folder in .\dist (bundles the Qt DLLs)
.\install-desktop.ps1   # deploy.ps1, then a Start menu shortcut
```

Linux, with Qt 6 (including QtPdf), adb and PyMuPDF from your distro:

```sh
./run.sh                # debug build + run
./run.sh --release      # optimised
./appimage.sh           # portable AppImage in dist/ (bundles Qt)
./install-desktop.sh    # release build + app-menu entry
```

See [docs/building-and-testing.md](../docs/building-and-testing.md#desktop-manager) for details.

## Tests

```sh
cargo test                  # unit tests (on Windows, first run: . .\qt-env.ps1)
cargo test -- --ignored     # tests that need a phone, a server or files of your own
```

## Licence

GNU General Public License v3.0 or later; see [LICENSE](../LICENSE).
