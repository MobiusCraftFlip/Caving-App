# Caving Manager (desktop)

`management_app/` is a desktop utility (Windows and Linux), written in Rust with a Qt 6 / QML UI via
[cxx-qt](https://github.com/KDAB/cxx-qt). Over USB it:

- installs the caving app from an APK, or builds the debug or release APK with Gradle and installs it (the release build is minified, and signed with the same key as debug builds, so it installs over them)
- launches or force-stops the app
- browses the app's library and uploads, downloads, renames, moves, creates and deletes files and
  folders (drag and drop from the file manager works too)
- marks files as survey, route description or rigging topo
- **views** files from the phone (double-click, or **View**), each in a tab
- **finds the text** in images and PDFs (OCR) so they can be searched
- **marks rigging topos on a survey**: markers on the survey that open the topo
- **converts PDF route descriptions** for the phone (**Convert route PDF…**)
- works on the shared **cloud library** in an S3 bucket the same way (**☁ Cloud library**)

## Cloud library

The shared library lives in an S3 bucket (AWS, or your own server such as MinIO or Garage).
Phones sync with it (see [library-and-viewers.md](library-and-viewers.md#syncing-with-the-cloud-library));
the manager works on it directly, with no copy on the PC.

- **Cloud settings…** (above the file list): server (`https://s3.example.org` or
  `http://192.168.1.10:9000`), region (most servers accept anything; `us-east-1` if empty, Garage
  wants `garage`), bucket, an optional folder in the bucket, and the access and secret keys.
  **Save & connect** checks them by listing the library. They're saved in
  `~/.config/caving-manager/cloud.json` (`$XDG_CONFIG_HOME` if set; `%APPDATA%\CavingManager\cloud.json`
  on Windows), readable
  only by you. The secret key never goes to the UI: an empty field keeps the saved one.
- **Send to phone** copies the settings, keys included, to the phone over USB
  (`Adb::write_app_file`), so it can sync without typing them. They go to `cloud.json` in the
  app's folder, beside the library. The next time the app reads its settings (when it starts, or
  when its cloud screens open) it moves them into its private storage and deletes that copy.
- **Phone library / ☁ Cloud library** switch what the file list shows. Everything works the same
  on both: upload (files, folders, drag and drop), download, new folder, rename, move, delete, marking,
  viewing, OCR, topo markers, routes and the scale. Viewer tabs of cloud files have a ☁.

How it's built:

- `s3.rs` is a small S3 client on `ureq`: ListObjectsV2 (paged), GET, HEAD, PUT (streamed from the
  file with an unsigned payload, so big scans aren't read twice), copy and DELETE. It signs with
  AWS Signature Version 4 and uses path-style URLs (`https://host/bucket/key`), which AWS and
  self-hosted servers all accept. It's tested against AWS's published signing examples.
- `library.rs` has the `Library` trait. Backends provide the basic operations (list, read and
  write a small text file, make a folder, move, remove, upload, download, find topos); the rules
  for `.doctypes` and sidecar files are written once in the trait. `Adb` and
  `cloud::CloudLibrary` implement it.
- Cloud paths start with `@cloud` (`@cloud/Caves/Example Pot.jpg`), and `cloud::Libraries` sends each
  operation to the phone or the bucket by path. So tabs, saving, topo links and sidecars need no
  changes, and a cloud tab always saves to the cloud even after switching back to the phone.
  The phone's library root can't have anything called `@cloud`.
- S3 has no folders: a folder is shown when a key lies under it, and **New folder** writes a
  zero-byte `folder/` marker. Renaming copies every key under the old name, then deletes it.

To test against a server, set `CAVING_S3_TEST` to the settings JSON and run
`cargo test cloud_round_trip -- --ignored` (it works under the folder `caving-manager-test/`).

## Moving files and folders

- **Move to…** moves the selected items: pick a folder in the same library (the folder they're in,
  and folders inside the ones being moved, can't be picked). Double-click a folder to move straight away.
- Or **drag** rows onto a folder in the list, or onto **↑ Up** to move them up a folder. Dragging
  an unselected row moves just that row; dragging a selected one moves the whole selection. Since
  dragging moves files, the list scrolls with the wheel, not by dragging.
- A document's mark and its sidecar file go with it, and the topo paths in the sidecar are
  rewritten so its markers still find their topos. Moving a topo can't fix the markers that link
  to it on other surveys, so the log says so.
- Nothing is overwritten: a move is refused if the folder already has something with that name.
- Moves stay within a library. Between the phone and the cloud, download and upload instead.
- In the cloud library a move is a copy and then a delete of each object (S3 has no rename), so a
  big folder takes a while. Phones see it as a delete and a new file when they sync.

## Viewer

Everything is in one window. The first tab, **Phone**, is the phone, app and library. Double-clicking
a file, or **View**, downloads it into a fresh temporary folder and opens it in a tab of its own:

- A file that's already open just switches to its tab (tabs are identified by library path).
  Close the tab and open it again to see a newer copy.
- **Ctrl+Tab** / **Ctrl+Shift+Tab** switch tabs. **Ctrl+W**, the tab's **×** or a middle-click
  closes one.
- Each tab keeps its own zoom, page and rotation while you switch between them.

| Kind | Shown with |
|---|---|
| PDF | Qt PDF's `PdfMultiPageView` (scrolling, search): Fit width, 100%, zoom buttons, Ctrl+wheel |
| Image | `DeepImage` in a `Flickable`: Fit, 100%, zoom buttons, Ctrl+wheel (see deep zoom below) |
| Markdown | Converted to HTML (`preview::markdown_to_html`, using pulldown-cmark) and shown as rich text. Embedded `data:` pictures are written out as files and scaled to the window width. A **Contents** list on the left jumps to each heading |
| Text | Preformatted rich text |

PDFs, images and surveys have **⟲ / ⟳** buttons that turn the view 90° (not saved).

**Ctrl + wheel** (or Ctrl + touchpad scroll) zooms every view, around the mouse pointer in
images and surveys. It's handled by `CtrlZoom`, a transparent layer on top of the view. Inside a
Flickable the view could take the event first, and `PdfMultiPageView` has no wheel zoom of its
own. A wheel without Ctrl passes through and scrolls.

**Deep zoom** (`DeepImage` in `qml/main.qml`) keeps huge scans (hundreds of megapixels) sharp, the same
way the phone does:

- An **overview** is decoded with the longer side at most 8192 px.
- 250 ms after panning or zooming stops, the visible area plus a 25% margin is decoded at screen
  resolution (`Image.sourceClipRect`, with `sourceSize` set to the scaled image size when it's
  less than full resolution) and drawn exactly over the overview. That takes well under a second.
  Two detail images take turns, so the old one stays until the new one is ready, and a pan that
  stays inside the current one costs nothing.
- The manager reads the image's stored size and EXIF orientation (`preview::image_info`). It
  decodes the stored pixels and turns them upright itself, because clip rectangles are in stored
  coordinates. Some scans are stored sideways. Mirrored orientations fall back to a plain
  downscaled image.
- Qt refuses to decode images over 256 MB, so `main.rs` sets `QT_IMAGEIO_MAXALLOC=4096` (MB). Only
  the overview or a screen-sized piece is ever held in memory.
- Surveys zoom up to 3 screen pixels per original pixel.

A **PDF survey** in the map view is rendered once with its longer side at 6000 px, so it gets soft
at high zoom. (The plain PDF viewer re-renders as it zooms.)

## Rigging topos on a survey

Opening a file marked **survey** (an image or a PDF) shows it with its rigging topo markers. The
sidebar on the right has two sections:

- **On the survey**: the markers. Click one to zoom to it.
- **Not on the survey**: rigging topos in the survey's own folder that have no marker yet. Click
  one, then click the survey where it belongs to place it (no dialog).

- **Add topo marker**, then click the survey: choose one of the library's rigging topos (every
  file marked *topo*, in any folder) and optionally give it a label (the file name is used otherwise).
- **Drag** a marker to move it. **Right-click** it for Open topo, Edit… and Remove.
- **Double-click** a marker, or its entry in the list, to open the topo. It opens in a tab right
  after the survey's, so Ctrl+Tab flips between the two. A single click in the list zooms to the marker.
- A marker whose topo can no longer be found (renamed, moved or unmarked) is grey and says
  "(missing)". Edit it to point it at the right file.
- Every change is saved straight away. If the manager is busy the toolbar says so and shows a
  **Save** button. Closing the tab tries again first, and the tab stays open if that's refused too.

## Routes on a survey

Routes are lines drawn over a survey (a through trip, the way to a pitch). They're stored with the
topo markers in the survey's sidecar file, and the phone app shows and edits the same routes.

- **Draw route** starts a new one (named "Route N", in the next colour). Click the survey to add
  points to its end. **Backspace** removes the last point, and **Enter**, **Esc** or **Finish
  route** finishes. A route needs two points; one left with fewer is dropped.
- **Click a route's line** (or its entry under **Routes** in the sidebar) to select it. Its points
  show as squares, with the start filled in. **Drag** a square to move that point and
  **right-click** it to remove it. **Continue route** adds points to the end of the selected
  route. **Esc** deselects.
- In the sidebar, a click zooms to the route. **Double-click** sets its name and colour (eight
  colours, the same as the app's), and **right-click** offers Add points to the end, Name and
  colour…, and Delete… (which asks first).
- Lines keep the same width on screen at any zoom, with a pale edge so they show on dark and
  light parts of the survey. The selected one is drawn thicker.
- On a PDF, a route belongs to the page it was drawn on. Turning the page finishes drawing.
- Changes are saved 0.8 s after the last one, so a burst of clicks is one save. If the manager is
  busy it waits and tries again.
- Not yet possible: inserting a point in the middle of a route (add to the end, then drag points).
- With a scale set, each route's length shows in the sidebar, and the selected one's length shows in
  the status line (updated as points are added or moved).

## Scale and measuring

- **Set scale**: click the two ends of the survey's scale bar (zoom in for accuracy), then enter its
  length in metres. Esc starts again. The scale is saved in the sidecar file (`[scale]`), so the
  phone app uses it too. Setting it again replaces it.
- **Measure** (the ruler): click two points. The distance shows on the line and in the status line,
  and after the first click the line follows the pointer. A third click starts a new measurement,
  and Esc clears it. The saved scale bar is shown in green while either tool is on.
- **Distances** use the page's shape: a point's fractions times the page's size at zoom 1. So
  they're right at any zoom and on a rotated view, and the same as the phone app's. Shown as
  "4.5 m", "203 m" or "1.25 km".
- On a PDF the scale belongs to the page it was set on; other pages show no distances.
- The status text now has its own row under the toolbar, which had run out of room.

## Layers

**Layers ▾** (at the right of the survey's toolbar) chooses what's drawn on the survey:

- **Rigging topos**: the markers.
- **Scale bar**: the saved scale, in green. It's always shown while Set scale or Measure is on.
- **Routes**: all of them at once (the box shows a dash when only some are shown), or each route
  on its own, with its colour and length. Clicking a route's name toggles it too.

Hidden things can't be clicked on the survey. Their rows in the sidebar are dimmed, and
choosing one there (or adding a topo marker, or selecting a route to draw on) shows it again;
hiding the route being drawn finishes it. Layers belong to the tab and aren't saved: a survey
opens with the topos and routes shown and the scale bar hidden.

## Searching text in images and PDFs (OCR)

Images, surveys and PDFs have a search bar (**Ctrl+F**; **Enter** / **Shift+Enter** for the next or
previous match).

- **Find text** reads the text in the document and saves it in its sidecar file on the phone (see
  below), so it only has to be done once. `src/ocr.rs` does the work:
  - **PDF pages** use the PDF's own text when they have some (`pdftotext -bbox`; instant).
  - **Pages without text** (scans, like the Ease Gill sheets) are rendered at 300 dpi (`pdftoppm`)
    and read with **Tesseract** in sparse-text mode (`--psm 11`), which suits labels scattered
    over a drawing. Words under 60% confidence are dropped, since they're mostly bits of drawing.
    An A1 sheet takes about 10 s.
  - **Images** are read with Tesseract. A JPEG stored sideways with an EXIF rotation (common for big scans)
    is first decoded to greyscale and handed over upright (`zune-jpeg`), because Tesseract
    ignores EXIF and can't read sideways text.
  - Tesseract refuses images over 32767 pixels a side. Bigger JPEGs and PNGs (and PDF pages
    rendered that big) are decoded to greyscale (`zune-jpeg`, `zune-png`) and read in tiles of
    about 16000 px that overlap by 800 px, so a word cut by one tile's edge is whole in the
    next. Each word is kept from the tile whose own part holds its centre, so none are counted
    twice. Other formats that big get a message asking for a JPEG or PNG.
  - Only upright text is found. Labels running along passages at an angle are usually missed.
- **Searching** ignores case and punctuation and matches parts of words. Several words match
  consecutive words on one page. Matches are highlighted (the current one in orange), and
  Enter goes to each in turn, zoomed in enough to read.
- Once a PDF's text has been found it opens in the page view (the one surveys use), which
  can show the highlights. Other PDFs open in Qt's PDF view, whose search box uses the PDF's
  own text.
- Needs **Tesseract** (with English data) and **poppler** (`pdftotext`, `pdftoppm`) on the PC:
  - Arch: `tesseract tesseract-data-eng poppler`
  - Debian/Ubuntu: `tesseract-ocr poppler-utils`
  - Windows: the UB Mannheim Tesseract installer (found in `C:\Program Files\Tesseract-OCR`
    without adding it to PATH), and poppler on PATH

  The AppImage doesn't bundle them.

## Sidecar files

A document's rigging topo markers and found text are stored in a TOML file beside it with the
same name stem (`Example Pot.jpg` → `Example Pot.toml`), handled by `src/sidecar.rs`:

```toml
document = "Example Pot.jpg"

[[topo]]
file = "Topos/Pitch 1.pdf"   # relative to the document's folder
label = "Pitch 1"
x = 0.41235                  # fraction of the width, from the left
y = 0.22101                  # fraction of the height, from the top
page = 2                     # PDFs only (1 = first page)

[[route]]
name = "Through trip"
colour = "#e53935"           # optional; #rrggbb
points = [[0.1, 0.2], [0.15, 0.26], [0.2, 0.31]]   # [x, y] fractions, at least 2
page = 1                     # PDFs only

[scale]                      # two points on the scale bar and the distance between them
x1 = 0.81
y1 = 0.93
x2 = 0.95
y2 = 0.93
metres = 100.0
page = 1                     # PDFs only: the page it was set on

[ocr]
source = "tesseract 5.5.4"
date = "2026-11-23"
words = """
1 0.41200 0.22050 0.03100 0.00420 Lancaster
1 0.44500 0.22050 0.01900 0.00420 Hole
"""
```

- Positions are **fractions** of the page as shown (EXIF rotation applied), so they don't depend
  on the resolution it's shown at. `words` has one word per line: page, x, y, width, height, word.
- Paths are **relative** to the document's folder, so moving the whole cave folder keeps them working.
- `document` names the file it belongs to. Two documents with the same stem (`Example Pot.jpg`, `Example Pot.pdf`)
  can't share one: the second shows its markers as read-only with an explanation, and the manager
  never overwrites a file that names another document or that it can't parse.
- Saving markers, routes or the scale keeps everything else in the file, and finding text keeps the rest too. The file is deleted
  when it has neither. Renaming a document in the manager renames its file and updates
  `document`; moving it moves the file and rewrites its topo paths so they still point at the
  same topos; deleting the document deletes it. The same happens on the phone.
- **Editing by hand:** double-click a `.toml` file to open it in an editor tab. As you type it's
  checked: it must be valid TOML, and a file with sidecar fields (`document`, `[[topo]]`, `[[route]]`, `[scale]`, `[ocr]`)
  must also make sense as one (markers on the page, pages from 1, a `document`). Problems show
  with the line and column, and **Save** (Ctrl+S) is disabled until they're fixed. Saving writes
  it to the phone and updates the document's open tab (markers, found text). Closing the tab with
  unsaved changes asks whether to save them. If markers or found text are saved while the
  editor is open, it picks up the new text unless you've changed it.
- The phone app shows the topo markers on the survey and opens a topo when it's tapped (see
  [library-and-viewers.md](library-and-viewers.md#rigging-topos-on-a-survey)). It also shows and
  edits routes and sets the scale, and so writes these files too, in the same form. It keeps the markers and found
  text when it saves, but it doesn't keep keys it doesn't know about or entries that aren't valid. It lists the
  `.toml` files as ordinary (unviewable) files. Neither app updates other documents' links to a
  topo that's renamed or moved: their markers go grey until linked again (the manager says so
  when a topo is moved).

The rigging topos are found with one command over the whole library:
`find . -name .doctypes -exec grep -H "^topo<TAB>" {} +`.

## Converting route descriptions

**Convert route PDF…** asks for a PDF on the PC, then runs `tools/pdf_to_mobile.py` with
`python` (falling back to `py`) on Windows, or `python3` (falling back to `python`) elsewhere. It uploads the resulting `.md` to the current phone folder and marks it
`route`. A missing PyMuPDF gives a clear "pip install pymupdf" error. How the conversion works is
described in [library-and-viewers.md](library-and-viewers.md#converting-pdf-route-descriptions).

## Files

| File | Role |
|---|---|
| `src/main.rs` | Sets the Fusion style (plain desktop look), creates `QGuiApplication`, loads the QML |
| `src/manager.rs` | The `Manager` QObject exposed to QML: properties, invokables, background jobs |
| `src/adb.rs` | Everything that talks to `adb`, plus parsing; unit tests |
| `src/library.rs` | The `Library` trait: rules for document types, sidecars, renaming and moving, written once for both libraries; unit tests |
| `src/cloud.rs` / `src/s3.rs` | The cloud library in an S3 bucket, and the S3 client; unit tests |
| `src/sidecar.rs` | Sidecar `.toml` files (topo markers, found text): format, relative paths, finding topos; unit tests |
| `src/ocr.rs` | Finding the text in images and PDFs (pdftotext, pdftoppm, Tesseract); unit tests |
| `src/preview.rs` | Viewer support: file kinds, Markdown → HTML with embedded pictures extracted, file URLs; unit tests |
| `qml/main.qml` | The window: tabs; the Phone tab (phone picker, app panel, file list, log); one viewer tab per open file |
| `src/app_icon.rs` / `src/app_icon.h` | Sets the window icon and the desktop file name (`caving-manager`, which Wayland uses to find the icon) |
| `icons/` | `caving-manager.svg` is the source; the PNGs (16–256 px, in `icons.qrc`) and `.ico` are rendered from it |
| `build.rs` | cxx-qt build: QML module `com.caving.manager`, the icon resources, and on Windows the exe icon (`embed-resource`) |
| `run.ps1` / `run.sh` | Build and run (Windows / Linux) |
| `deploy.ps1` / `appimage.sh` | Standalone release in `dist` with Qt bundled: a folder with the Qt DLLs (Windows) / an AppImage (Linux) |
| `install-desktop.ps1` / `install-desktop.sh` | Add the manager to the Start menu (Windows) / the app menu, with icons in `~/.local/share` (Linux) |
| `qt-env.ps1` | Windows: finds Qt and Cargo for the other `.ps1` scripts |

## How it reaches the app's files

The library is in the app's own folder in shared storage,
`/sdcard/Android/data/com.caving.app/files/library`. Android creates the folder when the app first
runs and lets the app use it without any permission. Other apps can't read it (Android 11 and
later), but the adb shell can, so the manager works with **any build** of the app, release
included.

**Except on Android 11.** Its adb shell isn't in the `ext_data_rw` group, so `adb shell`,
`push` and `pull` all get "Permission denied" under `Android/data`. Android 12 gave the shell
that access back, and Android 10 and earlier don't restrict it. On an Android 11 phone the app
works, but the manager can't manage its library, and says so ("This phone runs Android 11…").

Every file operation is a plain `adb shell` script:

| Operation | Implementation |
|---|---|
| List | `sh -c 'cd <library>/<dir> && for f in *; do printf "type\|size\|mtime\|name"…'` |
| New folder / rename / move / delete | `mkdir -p`, `mv` (refuses if the target exists), `rm -rf`; renames, moves and deletes also update `.doctypes`, and a document's sidecar file |
| Folders to move to | `find . -type d` in the library (hidden folders left out) |
| Small text files (`.doctypes`, topo marks) | Read with `cat`; written in one step with `printf … > .name.tmp && mv` |
| Mark as | Read the folder's `.doctypes`, change the selected names, write it back (`printf … > .doctypes.tmp && mv`), or remove it when empty |
| Upload | `adb push` each item to `/data/local/tmp/caving_manager/`, then `mkdir -p` the folder and `cp -r` into it from the shell, then delete the temp folder. (Android 12's adb can push a file into the app's folder but not create subfolders there.) |
| Download | `adb exec-out sh -c 'cd … && tar -cf - <names>'`, streamed into the `tar` crate and unpacked with `unpack_in` (refuses paths that escape the target folder) |

Shell safety:
- every path goes through `sh_quote`
- each script is quoted once more for `sh -c` on the device
- names are checked by `validate_name` (no `/`, `.`, `..` or NUL)
- `run_sh` appends `echo __EXIT=$?` to recover the real exit code
- every script first checks that `/sdcard/Android/data/com.caving.app/files` exists, and fails
  with "Install the app and open it once" if not. Without that check, `mkdir -p` would create
  the folder from the shell, and Android would then refuse to give it to the app.

Files the manager writes are owned by the adb shell user, but Android gives the app full access
to everything in its folder, so the app reads, renames and deletes them like its own.

Older versions of the app kept the library in private storage (`files/library`), which only a
debug build could reach (`run-as`). The app moves such a library to the shared folder the first
time it starts.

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
- **Gradle's Java**: `$JAVA_HOME`, or Android Studio's bundled `jbr` in its default install
  folder (`C:\Program Files\Android\Android Studio` on Windows; `/opt/android-studio`,
  `~/android-studio` or the snap on Linux), else `java` on `PATH`.
- **Gradle's SDK**: `local.properties`, else `$ANDROID_HOME`; if that's unset the manager sets it to
  Android Studio's default SDK folder (`%LOCALAPPDATA%\Android\Sdk` on Windows, `~/Android/Sdk`
  on Linux, `~/Library/Android/sdk` on macOS).

## Downloading adb

If no adb is found, the toolbar shows **Install adb…**. After a confirmation that links to the
Android SDK License Agreement, `src/adb_install.rs`:

1. reads Google's SDK index (`dl.google.com/android/repository/repository2-3.xml`) and picks the
   newest **stable** (`channel-0`) `platform-tools` archive for this OS
2. downloads it and checks its size and SHA-1 against the index (nothing is unpacked otherwise)
3. unpacks it into a staging folder (refusing entries that escape it), then swaps it in as
   `platform-tools` in the per-user folder:
   - Windows: `%LOCALAPPDATA%\CavingManager`
   - Linux: `$XDG_DATA_HOME/caving-manager` (usually `~/.local/share/caving-manager`)
   - macOS: `~/Library/Application Support/CavingManager`
4. finds devices again

An adb that's already installed always wins, so the download is only used on PCs without one.
When the downloaded copy is in use the button becomes **Update adb…**, which stops its adb server
(so Windows releases the files) and replaces it.

It can't install what needs admin rights: udev rules on Linux, or a phone's USB driver on Windows.
On Linux, a phone without udev rules shows as "no permissions" in `adb devices`; the manager
recognises that and says to install them (e.g. the `android-udev` package) and replug.

## Building

See [building-and-testing.md](building-and-testing.md#desktop-manager).
