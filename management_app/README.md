# Caving Manager

Desktop companion for the Caving Android app (Rust + Qt 6/QML via [cxx-qt](https://github.com/KDAB/cxx-qt)).
Everything goes through `adb` over USB:

- **Install** the app from an APK, or **build** the debug APK with Gradle and install it.
- **Launch / force stop** the app.
- **Manage the offline library** on the phone: browse folders, upload files or whole folders
  (buttons or drag and drop from Explorer), download, rename, create folders and delete.

File management uses `adb shell run-as com.caving.app`, which only works with a **debug build**
of the caving app (the one `gradlew assembleDebug` produces).

`adb` is found via `$ADB`, then the SDK in the project's `local.properties`, `$ANDROID_HOME`, then `PATH`.
If there's none, **Install adb…** downloads Google's platform-tools (checked against Google's SHA-1) into a per-user folder.

## Build & run

Needs Rust (MSVC toolchain), Qt 6.8 for MSVC 2022 with the `qtpdf` module, and Visual Studio's C++ tools. Converting route PDFs also needs Python with `pip install pymupdf`.

```powershell
.\run.ps1            # debug build + run
.\run.ps1 -Release   # optimised
.\deploy.ps1         # standalone folder in .\dist (bundles the Qt DLLs)
```

Qt is expected at `D:\Qt\6.8.3\msvc2022_64`; set `QT_DIR` to override.

On Linux, install Qt 6 (with QtPdf), `android-tools` and PyMuPDF from your distro, then `./run.sh [--release]`.
See [docs/building-and-testing.md](../docs/building-and-testing.md#linux).

## Tests

```powershell
cargo test                  # unit tests
cargo test -- --ignored     # round trip against a connected phone (creates and removes __manager_test)
```

## Licence

GNU General Public License v3.0 or later; see [LICENSE](../LICENSE).
