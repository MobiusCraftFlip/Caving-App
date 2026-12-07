# Library, import, notes and viewers

## The library is the filesystem

`LibraryRepository` wraps the directory `library/` in the app's own folder in shared storage
(`Android/data/com.caving.app/files/library`, chosen by `LibraryLocation`). The app needs no
permission for it and other apps can't read it, but adb and USB file transfer can, so the desktop
manager works with a release build. Like private storage, it's deleted when the app is
uninstalled. A library left in private storage by an older version is moved there on first start.
Folders are real directories and documents are real files, so there is no database to get out
of sync, and a killed app can't corrupt the structure.

- **Paths** are `/`-separated strings relative to the library root; `""` is the root itself.
- **`resolve(rel)`** turns a path into a `File` via its canonical path and throws if the
  result escapes the root. Every file operation goes through it.
- **File type** comes from the extension (`FileKind`):

  | Kind | Extensions | Viewable in app |
  |---|---|---|
  | PDF | `pdf` | yes |
  | IMAGE | `jpg jpeg png webp gif bmp heic heif` | yes |
  | MARKDOWN | `md markdown` | yes (editable) |
  | TEXT | `txt text` | yes (editable) |
  | VIDEO | `mp4 3gp mkv webm mov` | no (normal mode opens it in another app) |
  | OTHER | anything else | no (skipped on import) |

- **Hidden files** (names starting with `.`) are never listed. They're used for temporary
  files during import (`.name.part`) and saving (`.name.*.tmp`).
- **Names** are cleaned by `sanitize` (illegal characters → `_`, maximum 120 characters).
  Name clashes get ` (1)`, ` (2)`… (`uniqueChild`). Renaming a file without an extension keeps
  the original extension.
- **`version`** is a `StateFlow<Int>` incremented after every change so open lists refresh.

Operations: `list`, `entryFor`, `createFolder`, `ensureFolder`, `rename`, `move` (refuses to move
a folder into itself; both take the document type and the sidecar file along, rewriting its topo
paths for the new folder), `delete` (recursive), `newNote`, `tripNote`, `readText`, `writeText`
(write to a temp file, then rename), `importStream` (copy to `.part`, then rename),
`countFiles`, `filesModifiedSince`.

## Document types

PDFs and images can be marked as a **survey**, **route description** or **rigging topo**. A marked
file shows its type's icon (map, signpost, carabiner) instead of the PDF/IMG badge, and the type
name in its subtitle.

- **In the app**: long-press the file in normal mode → **Mark as…**. The dialog includes "Not marked".
- **In the manager**: select one or more files → **Mark as ▾**.
- **Storage**: a hidden `.doctypes` file in each folder, one `type<TAB>name` line per marked file
  (`survey`, `route`, `topo`). Keeping it per folder means moving or renaming a folder keeps its
  marks. It's plain text, so the app and the manager read and write the same file. Renames,
  moves and deletes in either keep it in step.

In the desktop manager, rigging topos can also be **placed on a survey** as markers that open
them, and the text in images and PDFs can be found (OCR) and searched. Both are stored in a
`.toml` file beside the document (`Example Pot.jpg` → `Example Pot.toml`); see
[management-app.md](management-app.md#sidecar-files). The app shows the topo markers on the
survey and opens a topo when it's tapped (see [Rigging topos on a survey](#rigging-topos-on-a-survey));
it shows routes and lets you draw and edit them ([Routes on a survey](#routes-on-a-survey)). It
doesn't use the found text yet.

## Import (normal mode only)

`ImportManager` uses the Storage Access Framework, so no storage permission is needed:

- **Import files**: `OpenMultipleDocuments`. Google Drive, local storage, USB drives and
  similar all appear as providers in the system picker. Reading the stream forces Drive to
  download the whole file, so imported files are always available offline.
- **Import folder**: `OpenDocumentTree`. The tree is copied recursively into a new folder of
  the same name. Drive doesn't support picking folders, so use the desktop manager for big
  folder trees.
- Unsupported file types are skipped. The result is reported as "Imported N files, skipped X
  unsupported, Y failed".

The desktop manager can also upload straight into the library; see
[management-app.md](management-app.md).

## Syncing with the cloud library

The library can be shared through an S3 bucket (AWS, or a server of your own such as MinIO or
Garage). The desktop manager works on the bucket directly (see
[management-app.md](management-app.md#cloud-library)); each phone syncs with it.

- **Setting up**: in the library, ⋮ > **Cloud sync settings**: the server, region, bucket, an
  optional folder in the bucket, and the keys. Or in the manager, **Cloud settings… > Send to
  phone** copies them over USB, so nothing has to be typed. They're kept in the app's private
  `files/cloud.json`; the copy the manager leaves beside the library is moved there and deleted
  the next time the app reads its settings. **Test** lists the bucket to check them.
- **Syncing**: the cloud icon in the library's top bar syncs the whole library. Only when it's
  tapped: never in the background, and not in cave mode. A line under the top bar shows what
  it's doing, and a message says how it went ("Synced: 3 downloaded, 1 uploaded").
- **What syncs**: every file and folder in the library, and the `.doctypes` files (so marks
  travel). Sidecar files go with them, so topo markers, routes and the scale do too. Other
  hidden files (temporary ones) stay put.

How it decides (`sync/SyncEngine.kt`), file by file. It compares this phone's copy, the
cloud's, and how both were when they last matched (kept in `files/sync-state.tsv`):

| Changed since the last sync | Result |
|---|---|
| Only here (or new here) | Uploaded |
| Only in the cloud (or new there) | Downloaded |
| Deleted on one side, unchanged on the other | Deleted on the other side too |
| Deleted on one side, changed on the other | The changed version is kept, on both sides |
| On both sides, to the same content | Nothing to do (compared by MD5 with the ETag) |
| On both sides, differently | The cloud's version keeps the name; this phone's is kept as "*name* (conflict *phone* *date*)" and uploaded too |
| A `.doctypes` file on both sides | Combined: the cloud's list with this phone's changes applied |

- A change here is a different size or modification time; a change in the cloud is a different
  ETag. Files that fail (a dropped connection) are tried again next time; the rest still sync.
- **The first sync** with a library (or after changing the server, bucket or folder) treats
  everything as new: nothing is deleted, and identical files aren't copied again.
- **Safety**: if the cloud library is completely empty but this phone has synced with it
  before, nothing is changed. That's far more likely a wrong setting than a wish to empty the
  phone. **Start afresh** (in the settings) forgets the last sync, so the next one keeps
  everything on both sides.
- Folders sync too. An empty folder is kept in the bucket as a zero-byte `folder/` object.
- Renames on one side arrive as a delete plus a new file, so favourites and viewer positions on
  other phones don't follow them.

## Folder browser

`LibraryBrowser` is shared by normal mode (`editable = true`: long-press opens Rename, Move or
Delete) and cave mode (`editable = false`: long-press toggles a favourite). It takes optional
`favourites`, `pinned` and `onPathChanged` parameters. Normal mode passes `onPathChanged` so
favourites follow renamed and moved files.

## Notes

`NoteEditor` edits `.md` and `.txt` files:

- **Autosave**: 800 ms after typing stops. The title bar shows "Editing…", "Saved HH:mm:ss", or
  "NOT SAVED: …" if the write failed (for example, storage full). A failure keeps the text in the
  editor and the next change retries.
- **Flush**: on `ON_STOP` (screen off, app left) and when the screen closes, any unsaved text is
  written on `appScope`, so it completes even after the screen is gone.
- **+ Time** inserts `[HH:mm]` on a new line at the cursor, useful for a trip log.
- In normal mode, **New note** creates `Note yyyy-MM-dd HHmm.md`. Cave mode uses the
  single trip note (see [cave-mode.md](cave-mode.md#trip-notes)).

## Viewers

`ViewerScreen` chooses a viewer by `FileKind`. Its top bar offers:

| Kind | Actions |
|---|---|
| PDF / image | **Pencil**: draw and edit routes. **Ruler**: measure and set the scale. **⋮** (only when it has routes or topos): show or hide routes, and rigging topos |
| Markdown / text | **A- / A+** text size, **Edit** |
| any (cave mode) | **Star**: toggle favourite |

### Deep zoom (PDFs and images)

Large surveys are far bigger than a phone can hold in memory. A big survey scan, for example, can be
a 340-megapixel JPEG. `viewer/DeepZoom.kt` shows them the way map apps do:

```
DetailSource                        DeepZoomViewer
  width, height  (units)              1. overview(): the whole thing at ~2x screen resolution
  maxPxPerUnit                        2. user pinches / pans  (ZoomableBox)
  overview(w, h) ─────────────▶       3. 250 ms after movement stops: onSettled(scale, offset)
  region(rect, w, h) ◀────────        4. visible rect (+25% margin) rendered at screen resolution
                                      5. drawn on top of the overview, exactly aligned
```

- **`ImageRegionSource`** decodes just the requested rectangle with `BitmapRegionDecoder`,
  subsampled by a power of two to match the screen. EXIF rotation is applied: the requested
  rectangle is mapped into the stored orientation, then the decoded piece is rotated, which
  matters for scans that are stored sideways. Works for JPEG, PNG, WebP and HEIF.
  Other formats (GIF, BMP) fall back to a single subsampled bitmap. Units are image pixels.
  Maximum zoom allows 3 screen pixels per image pixel.
- **`PdfPageSource`** renders a region of a page with `PdfRenderer.Page.render` and a
  translate-and-scale `Matrix`, so vector drawings stay sharp at any zoom. Units are PDF points.
  Maximum zoom is 8 screen pixels per point, about 580 dpi.
- **Zoom limit** = `max(4, maxPxPerUnit / fitScale)`, so it scales with the source's real detail
  (about 52x for a 340-megapixel scan) rather than being a fixed number.
- **Limits**: no bitmap side over 4096 px (larger can exceed the GPU texture limit and fail to
  draw), at most about 12 MP per detail render, and at most 16 MP for the overview. At most two
  detail bitmaps exist at once (the one shown and the one being decoded).
- A new render is skipped when the current one already covers the visible area sharply enough,
  so small pans inside the margin cost nothing.

`ZoomableBox` (`ui/common/Common.kt`) handles the gestures: pinch to zoom around the fingers,
drag to pan (clamped to the content), double-tap to toggle 3x.

**Remembered position**: each document reopens where it was left. The last PDF page is stored in
`Prefs.pageFor`/`setPage`. The zoom is stored in `Prefs.zoomFor`/`setZoom` as the scale plus the
point at the centre of the screen, given as a fraction of the page or image so it still works
after rotating the phone. A PDF's zoom is restored only on the page it was saved for. It's saved
each time panning or zooming settles.

**PDF pages**: previous/next buttons.

### Rigging topos on a survey

Topos placed on a survey in the desktop manager show as the rigging topo (crab) icon in an orange
badge centred on the marked spot, with no name, to keep the survey clear (the name is the
badge's description for screen readers). Tap one to open the topo (the tap area is 48 dp); Back
returns to the survey where it was left.

- **Source**: the survey's sidecar file (`Example Pot.jpg` → `Example Pot.toml`), read by `library/Sidecar.kt`
  with a small TOML reader of its own (`MiniToml`, enough for these files). The file must name the
  survey in `document` (or the older `survey`); markers off the page or without a file are left
  out. `LibraryRepository.topoLinks` resolves each marker's path, relative to the survey's folder.
  It's re-read whenever the library changes.
- **Drawing**: `DeepZoomViewer` takes a list of `MapMarker`s and draws them through
  `ZoomableBox`'s `overlay`, which isn't scaled. Each is placed from the current zoom and pan
  (`centre + (point - centre) × scale + offset`), so markers keep their size and stay on their spot
  while zooming. A tap on a marker opens it, and doesn't count towards a double-tap zoom.
- **PDFs**: a marker shows on its `page` (page 1 if none is given).
- **Missing topo** (deleted, or renamed on the phone): the badge is grey and tapping it says so.
- Images the region decoder can't read (GIF, BMP) show without markers or routes.

### Routes on a survey

Routes drawn in the desktop manager or in the app show as coloured lines over a survey (or a
PDF page), and keep their width on screen at any zoom. The pencil in the top bar edits them:

- A panel at the top lists the routes as chips (tap one to select it) and has **New route**.
  Tapping the survey adds a point to the end of the selected route. With none selected (or the
  selected one on another PDF page), a tap starts a new route there.
- The selected route's points show as squares (the start filled in). **Drag** one to move it.
  The tap area is 44 dp, and a drag on a square doesn't pan the survey.
- **Undo** removes the last point. The colour dot picks one of eight colours (the same as the
  manager's). The pencil renames the route, and the bin deletes it (it asks first).
- **Done** or Back ends editing. Pinch and pan work as usual while editing. A tap is counted
  once the double-tap wait has passed, and a double tap still zooms. Topo markers are hidden
  while editing, so taps near them add points.
- **Saving**: each change is written to the survey's sidecar file 0.6 s after the last one
  (`LibraryRepository.saveRoutes`, on the app's scope so it finishes even if the viewer
  closes). The routes are replaced, and the topo markers and found text are kept. The file is
  written in the manager's form (`Sidecars.write`, read back by the manager's parser), and
  removed when nothing is left in it. Routes with fewer than two points aren't saved. A sidecar
  that belongs to another document or can't be read isn't changed, and the pencil says why.
- With a scale set, each route's chip shows its length ("Through trip · 565 m").
- `viewer/RouteEditing.kt` holds the edit state (`RouteEditor`) and the panel. `DeepZoomViewer`
  draws the lines and handles from an `Overlays` value, and `ZoomableBox` reports single taps
  (`onTap`).

### Measuring and the scale

The ruler in the top bar opens a panel with two modes:

- **Ruler**: tap two points and the distance shows on the line and in the panel. Drag the ends to
  adjust, and a third tap starts again. The panel also lists the routes' lengths, and routes stay
  drawn underneath.
- **Set scale**: tap the two ends of the survey's scale bar (drag them to adjust), enter its length
  in metres, then **Save scale**. It's written to the sidecar file's `[scale]` (with
  `LibraryRepository.saveScale`, keeping everything else), so the manager uses it too. The saved
  scale bar is drawn in green while measuring.
- **Distances** (`viewer/Measure.kt`, `Distances`) turn the fractions into the page's shape: image
  pixels, or PDF points, reported by `DeepZoomViewer` through `Overlays.onContentSize`. Lengths
  come out the same as the manager's. On a PDF the scale counts only on the page it was set on.
- Done or Back closes the panel. Markers are hidden while measuring, so taps near them place points.

**Text** (`.txt`): monospace, scrollable. A-/A+ scales the font.

### Markdown documents

`viewer/MarkdownDoc.kt` handles notes and converted route descriptions alike:

- `parseMarkdown` splits the file into **blocks**: headings, pictures, and one block per
  paragraph. They're shown in a `LazyColumn`, so a long document only lays out what's on screen.
- Paragraphs are rendered with `multiplatform-markdown-renderer-m3`. Headings are drawn directly
  at phone-friendly sizes, because the library's defaults are huge.
- **Contents** (list icon in the top bar, shown when there are 2 or more headings) lists every
  heading, indented by level. Tapping one scrolls straight to it.
- **Pictures** written as `![alt](...)` on their own line are shown full width. They can be
  embedded `data:` URIs or paths relative to the document's folder. Tapping one opens it full
  screen with pinch-zoom.
- **Reading position** is remembered: the first visible block is saved, half a second after
  scrolling stops, in the same `page:<path>` preference that PDFs use for their page.
- **Edit** is hidden for files over 256 KB (converted documents with embedded pictures).

### Converting PDF route descriptions

PDF route descriptions are laid out for printing, so on a phone they need zooming and panning
line by line. `tools/pdf_to_mobile.py` (PyMuPDF) turns one into a single self-contained `.md`:

| Step | How |
|---|---|
| Body text size | The most common font size by character count |
| Headings | ≥1.6x body → `#`; ≥1.35x → `##`; ≥1.15x bold → `###`; short bold body-size lines ending in ":" (e.g. "Rigging:", "Tackle:") → `###` |
| Paragraphs | Lines joined; a vertical gap starts a new paragraph; hyphenated line breaks undone; a paragraph that continues onto the next page is rejoined |
| Emphasis | Bold runs become `**bold**`; smaller indented notes become `>` quotes |
| Lists | Bullet glyphs (including Symbol/Wingdings private-use characters) become `-` items, nested by indent; dot-leader dashes become " — " |
| Page furniture | Text in the top/bottom 60 pt that repeats on most pages (titles, dates, licence lines), plus small footer text, is dropped |
| Pictures | Embedded images, adjacent image strips (e.g. a map split into 7 bands) merged, and large vector drawings, are rendered from the page at native resolution (capped at 2400 px wide), saved as JPEG or PNG (whichever is smaller) and embedded as `data:` URIs. Text inside a picture's area is left to the picture |
| Characters | U+FFFD from fonts without a Unicode map (usually curly quotes) → `'` |

The Ease Gill guide (22 pages, 1.4 MB PDF) becomes an 836 KB document with 50 headings and 2
pictures. Run it from the desktop manager (**Convert route PDF…**, which also uploads the result
and marks it as a route description) or directly:

```
python tools/pdf_to_mobile.py "route description.pdf" [output.md]
```

(Use `python3` instead of `python` on Linux and macOS.)
