# Library, import, notes and viewers

## The library is the filesystem

`LibraryRepository` wraps the directory `filesDir/library/` in the app's private storage.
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
a folder into itself), `delete` (recursive), `newNote`, `tripNote`, `readText`, `writeText`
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
| PDF / image | **Dark / Light**: invert colours (stored in `Prefs.invertDocuments`, default on) |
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
- **Inversion** is a colour matrix applied when drawing; no inverted copy is made.

`ZoomableBox` (`ui/common/Common.kt`) handles the gestures: pinch to zoom around the fingers,
drag to pan (clamped to the content), double-tap to toggle 3x.

**Remembered position**: each document reopens where it was left. The last PDF page is stored in
`Prefs.pageFor`/`setPage`. The zoom is stored in `Prefs.zoomFor`/`setZoom` as the scale plus the
point at the centre of the screen, given as a fraction of the page or image so it still works
after rotating the phone. A PDF's zoom is restored only on the page it was saved for. It's saved
each time panning or zooming settles.

**PDF pages**: previous/next buttons.

**Text**: Markdown is rendered with `multiplatform-markdown-renderer-m3`; `.txt` is shown in a
monospace font. A-/A+ scales the font.
