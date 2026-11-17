# Caving Manager (desktop)

`management_app/` is a desktop utility (Windows and Linux), written in Rust with a Qt 6 / QML UI via
[cxx-qt](https://github.com/KDAB/cxx-qt). Over USB it:

- installs the caving app from an APK, or builds the debug APK with Gradle and installs it
- launches or force-stops the app
- browses the app's library and uploads, downloads, renames, creates and deletes files and
  folders (drag and drop from Explorer works too)
- marks files as survey, route description or rigging topo
- **views** files from the phone (double-click, or **View**)
- **converts PDF route descriptions** for the phone (**Convert route PDF…**)

## Viewer

Double-clicking a file, or **View**, downloads it into a fresh temporary folder and opens a
separate viewer window:

| Kind | Shown with |
|---|---|
| PDF | Qt PDF's `PdfMultiPageView` (scrolling, zoom, search) |
| Image | `Image` in a `Flickable`: Fit, 100%, zoom buttons, Ctrl+wheel. Loaded downscaled to at most 8192 px, so 340 MP scans stay manageable |
| Markdown | Converted to HTML (`preview::markdown_to_html`, using pulldown-cmark) and shown as rich text. Embedded `data:` pictures are written out as files and scaled to the window width. A **Contents** list on the left jumps to each heading |
| Text | Preformatted rich text |

## Converting route descriptions

**Convert route PDF…** asks for a PDF on the PC, then runs `python tools/pdf_to_mobile.py`
(falling back to `py`). It uploads the resulting `.md` to the current phone folder and marks it
`route`. A missing PyMuPDF gives a clear "pip install pymupdf" error. How the conversion works is
described in [library-and-viewers.md](library-and-viewers.md#converting-pdf-route-descriptions).

## Files

| File | Role |
|---|---|
| `src/main.rs` | Sets the Fusion style (plain desktop look), creates `QGuiApplication`, loads the QML |
| `src/manager.rs` | The `Manager` QObject exposed to QML: properties, invokables, background jobs |
| `src/adb.rs` | Everything that talks to `adb`, plus parsing; unit tests |
| `src/preview.rs` | Viewer support: file kinds, Markdown → HTML with embedded pictures extracted, file URLs; unit tests |
| `qml/main.qml` | The window: phone picker, app panel, file list, log |
| `src/app_icon.rs` / `src/app_icon.h` | Sets the window icon and the desktop file name (`caving-manager`, which Wayland uses to find the icon) |
| `icons/` | `caving-manager.svg` is the source; the PNGs (16–256 px, in `icons.qrc`) and `.ico` are rendered from it |
| `build.rs` | cxx-qt build: QML module `com.caving.manager`, the icon resources, and on Windows the exe icon (`embed-resource`) |
| `run.ps1` / `deploy.ps1` | Windows: build and run / standalone release in `dist\` with the Qt DLLs |
| `run.sh` | Linux: build and run against the system Qt |
| `install-desktop.sh` | Linux: release build, then an app-menu entry and icons in `~/.local/share` |

## How it reaches the app's private files

The library is in the app's **private** storage (`/data/data/com.caving.app/files/library`),
which adb can't normally read. A **debug** build is marked debuggable, so
`adb shell run-as com.caving.app …` runs commands as the app's own user. Every file operation
uses that:

| Operation | Implementation |
|---|---|
| List | `run-as … sh -c 'cd files/library/<dir> && for f in *; do printf "type\|size\|mtime\|name"…'` |
| New folder / rename / delete | `mkdir -p`, `mv` (refuses if the target exists), `rm -rf`; renames and deletes also update `.doctypes` |
| Mark as | Read the folder's `.doctypes`, change the selected names, write it back (`printf … > .doctypes.tmp && mv`), or remove it when empty |
| Upload | `adb push` each item to `/data/local/tmp/caving_manager/`, `chmod -R a+rX`, then `run-as … cp -r` into the library, then delete the temp dir |
| Download | `adb exec-out run-as … tar -cf - <names>`, streamed into the `tar` crate and unpacked with `unpack_in` (refuses paths that escape the target folder) |

Shell safety:
- every path goes through `sh_quote`
- the `run-as` script is quoted once more for the device shell
- names are checked by `validate_name` (no `/`, `.`, `..` or NUL)
- `run_as` appends `echo __EXIT=$?` to recover the real exit code, and turns "not debuggable"
  and "unknown package" into readable errors

A **release** build of the app isn't debuggable, so file management won't work with it. Install
and launch still do.

## Threading model

```
QML button ──▶ Manager::invokable (Qt thread)
                  │ spawn_job_at(label, list_at, job)
                  │   busy = true, status = "label…"
                  ▼
            std::thread ── job(&Adb, logger) ── optional adb.list(list_at)
                  │            │ logger → qt_thread().queue(append_log)
                  ▼
            qt_thread().queue(|o| { busy = false; apply outcome; apply_listing })
```

- One job at a time. A request made while busy is refused with "Busy, please wait…", and this
  includes switching phones.
- `current_path` changes only when a listing **succeeds**, so a refused or failed request can
  never desync the path shown from the folder listed.
- Results reach QML as JSON strings (`devicesJson`, `entriesJson`) that QML parses.

## Finding adb, the APK and Java

- **adb**: `$ADB`, then `sdk.dir` from the project's `local.properties` (searched upward from the
  working directory and the exe), then `$ANDROID_HOME` / `$ANDROID_SDK_ROOT`, then `PATH`, then
  the copy the manager downloaded (below).
- **APK**: defaults to `app/build/outputs/apk/debug/app-debug.apk` if it exists.
- **Gradle's Java**: `$JAVA_HOME`, or Android Studio's bundled `jbr`, else `java` on `PATH`.
- **Gradle's SDK**: `local.properties`, else `$ANDROID_HOME`; if that's unset the manager sets it to
  Android Studio's default SDK folder (`~/Android/Sdk`, `%LOCALAPPDATA%\Android\Sdk`).

## Downloading adb

If no adb is found, the toolbar shows **Install adb…**. After a confirmation that links to the
Android SDK License Agreement, `src/adb_install.rs`:

1. reads Google's SDK index (`dl.google.com/android/repository/repository2-3.xml`) and picks the
   newest **stable** (`channel-0`) `platform-tools` archive for this OS
2. downloads it and checks its size and SHA-1 against the index (nothing is unpacked otherwise)
3. unpacks it into a staging folder (refusing entries that escape it), then swaps it in as
   `platform-tools` in the per-user folder:
   - Linux: `$XDG_DATA_HOME/caving-manager` (usually `~/.local/share/caving-manager`)
   - Windows: `%LOCALAPPDATA%\CavingManager`
4. finds devices again

An adb that's already installed always wins, so the download is only used on PCs without one.
When the downloaded copy is in use the button becomes **Update adb…**, which stops its adb server
(so Windows releases the files) and replaces it.

It can't install what needs admin rights: udev rules on Linux, or a phone's USB driver on Windows.
On Linux, a phone without udev rules shows as "no permissions" in `adb devices`; the manager
recognises that and says to install them (e.g. the `android-udev` package) and replug.

## Building

See [building-and-testing.md](building-and-testing.md#desktop-manager).
