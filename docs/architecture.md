# Architecture

## Repository layout

```
caving_app/
├── app/                        Android app (Kotlin, Jetpack Compose)
│   └── src/main/java/com/caving/app/
│       ├── CavingApp.kt        Application + AppContainer (manual dependency wiring)
│       ├── MainActivity.kt     Above-ground mode and its navigation graph
│       ├── cave/               Cave mode: activity, navigation, lock-screen notification
│       ├── comms/              Radio status, SMS sending/queue, contacts, Call & SMS screen
│       ├── data/Prefs.kt       All persisted settings and state (DataStore)
│       ├── library/            Library storage, import, folder browser
│       ├── viewer/             PDF, image, text/Markdown viewers, deep zoom
│       ├── notes/              Note editor with autosave
│       ├── main/               Library screen, pre-trip checklist
│       ├── trip/               Post-trip summary
│       └── ui/                 Theme and shared composables (zoom, badges, permissions)
├── management_app/             Desktop manager (Rust + Qt 6 / QML via cxx-qt)
├── tools/
│   ├── pdf_to_mobile.py        Converts PDF route descriptions into Markdown for the phone
│   └── split_cncc_topos.py     One-off script that split the CNCC rigging topo PDF per cave
├── surveys/                    Downloaded survey PDFs (git-ignored)
└── docs/                       This documentation
```

## Android app

### Stack

| | |
|---|---|
| Language / UI | Kotlin, Jetpack Compose, Material 3 |
| Build | AGP 9 (built-in Kotlin), Gradle 9.1, version catalog in `gradle/libs.versions.toml` |
| SDK levels | `minSdk 27` (first with `setShowWhenLocked`), `targetSdk 36`, `compileSdk 37.1` |
| Persistence | Files on disk (library) + Preferences DataStore (`Prefs`) |
| Dependencies | Compose BOM, Navigation-Compose, DataStore, DocumentFile, ExifInterface, a Markdown renderer. No network, analytics or DI libraries: cloud sync uses `HttpURLConnection` and its own S3 signing (`sync/`). |

### Two activities, two modes

| Activity | Mode | Shown over lock screen | Purpose |
|---|---|---|---|
| `MainActivity` | Above ground | No | Library management, import, pre-trip checklist, trip summary |
| `cave.CaveModeActivity` | Underground | **Yes** (`showWhenLocked`, `singleTask`) | Read-only browsing, viewers, trip notes, call/SMS |

Whichever activity starts first reads `Prefs.caveState`, and if it's the wrong one for the
current mode, it hands over to the other. So the launcher icon always lands in cave mode while
a trip is in progress, and a stale cave-mode notification lands in normal mode after a trip.

### AppContainer

`CavingApp` creates one `AppContainer` holding every long-lived object. Any `Context` reaches
it through the `context.container` extension:

| Field | Type | Role |
|---|---|---|
| `appScope` | `CoroutineScope` (IO, supervisor) | Work that must outlive a screen: note flush-on-close, broadcast receivers |
| `prefs` | `Prefs` | Cave state, last trip, favourites, viewer page and zoom positions, SMS queue |
| `library` | `LibraryRepository` | The folder tree of documents and notes |
| `importer` | `ImportManager` | Storage Access Framework import |
| `cloud` | `sync.CloudSync` | Syncing the library with the cloud library, when asked (see [library-and-viewers.md](library-and-viewers.md#syncing-with-the-cloud-library)) |
| `radio` | `RadioStatus` | Aeroplane-mode and cellular-service flows |
| `sms` | `SmsSender` | Hands messages to `SmsManager`; emergency number check |
| `contacts` | `PhoneContacts` | Address-book search |

There is no DI framework; screens take the `AppContainer` as a parameter.

### Navigation

Each activity hosts one `NavHost`. Routes carry a library-relative `path` argument, URL-encoded:

```
MainActivity:  lib?path=…   view?path=…   note?path=…   checklist?path=…   summary
CaveMode:      browse?path=…   view?path=…   note?path=…   comms
```

Cave mode's NavHost has every transition set to `None` to save battery, and a `BackHandler`
swallows Back at the root. Back must never close the activity, because that would drop the
user onto the lock screen.

### Data flow

```
              ┌─────────────── Prefs (DataStore "caving") ───────────────┐
              │ caveState · lastTrip · favourites · page:<path> ·        │
              │ zoom:<path> · sms_queue (JSON)                           │
              └──────────────────────────▲───────────────────────────────┘
                                         │ Flow / suspend edits
 Compose screens ──────────────────────────┼─────────────────────────────────
                                         │
              ┌──────────────────────────┴──────────┐      ┌──────────────────────┐
              │ LibraryRepository                   │◀─────│ ImportManager (SAF)  │
              │ Android/data/…/files/library/**     │      └──────────────────────┘
              │ version: StateFlow<Int> (re-list)   │◀───── Caving Manager (adb shell/push)
              └─────────────────────────────────────┘
```

- **Library contents** live on disk only. `LibraryRepository.version` increments after every
  in-app change, and `LibraryBrowser` re-lists when it does. Changes made by the desktop
  manager don't bump it, so a folder that is already open shows them after you navigate away
  and back.
- **Everything else** persists in a single Preferences DataStore. The SMS queue is one JSON
  string, edited atomically with `ds.edit`, which is what makes `claimForSending` safe.

### Permissions

| Permission | Used for |
|---|---|
| `CALL_PHONE` | Placing calls directly (`ACTION_CALL`); without it, the dialler opens instead |
| `SEND_SMS` | Sending queued texts |
| `READ_PHONE_STATE` | Detecting cellular service and signal bars |
| `READ_CONTACTS` | Searching the phone's contacts |
| `POST_NOTIFICATIONS` (13+) | The cave-mode notification used to re-enter from the lock screen |
| `INTERNET` | Syncing the library with the cloud library, only when **Sync** is tapped |

`INTERNET` is used for nothing else: no background work, nothing in cave mode, and no
analytics. `usesCleartextTraffic` is on so a server on your own network can use plain http (the
settings warn about it). Runtime permissions are requested in one go
from the pre-trip checklist.

## Desktop manager

See [management-app.md](management-app.md). In short: a single Rust `QObject` (`Manager`)
exposed to QML runs `adb` commands on worker threads and publishes results as Qt properties.
