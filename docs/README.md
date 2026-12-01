# Caving app: documentation

An Android app for use underground, plus a desktop tool for Windows and Linux that manages it
over USB. To build them, see [building-and-testing.md](building-and-testing.md); the project's
front page is the [README](../README.md) in the repository root.

Two principles drive every design decision:

1. **No reliance on external communication in cave mode.** Everything the app needs is
   stored on the phone, and the phone is expected to be in aeroplane mode underground. The only
   network use is syncing the library with the shared cloud library, and only when you tap
   **Sync** in the library above ground: never in the background, and never in cave mode.
2. **Minimal battery use.** No background services, wake locks, alarms, location or sensors.
   True-black UI, no animations in cave mode, and nothing runs while the screen is off.

## Contents

| Document | What it covers |
|---|---|
| [architecture.md](architecture.md) | Repository layout, the Android app's structure, how the pieces connect |
| [cave-mode.md](cave-mode.md) | Lock-screen operation, re-entry notification, exiting, trip notes, favourites |
| [library-and-viewers.md](library-and-viewers.md) | The on-phone library, import, notes, and the PDF/image/text viewers (including deep zoom) |
| [calls-and-sms.md](calls-and-sms.md) | Calling and texting from aeroplane mode, the SMS queue and its state machine |
| [management-app.md](management-app.md) | The Qt + Rust desktop manager and how it talks to the phone over ADB |
| [building-and-testing.md](building-and-testing.md) | Toolchains, build commands, tests, installing on a phone |

## Quick tour

```
Above ground (MainActivity)                  Underground (CaveModeActivity, over the lock screen)
──────────────────────────                   ─────────────────────────────────────────────────────
Library: folders of PDFs, images, notes      Trip folder opens first; whole library browsable
Import from files / Google Drive (SAF)       Favourites pinned at the top
New folder / note, rename, move, delete      One "Trip notes" file per trip
Pre-trip checklist ── Start cave mode ──▶    Call / SMS (queued until signal is found)
Trip summary  ◀── Exit (needs unlock) ──     Exit
```

The desktop **Caving Manager** (`management_app/`) installs the app and uploads or downloads
library files over USB. It's useful for loading big survey collections before a trip.

## Licence

The app, the manager and the tools are free software under the
[GNU General Public License v3.0](../LICENSE) or (at your option) any later version.
