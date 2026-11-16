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
cargo test -- --ignored   # round trip against a connected phone
```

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
