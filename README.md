# Caving app

[![Tests](https://github.com/MobiusCraftFlip/Caving-App/actions/workflows/test.yml/badge.svg?branch=main)](https://github.com/MobiusCraftFlip/Caving-App/actions/workflows/test.yml)
[![Integration tests](https://github.com/MobiusCraftFlip/Caving-App/actions/workflows/integration.yml/badge.svg?branch=main)](https://github.com/MobiusCraftFlip/Caving-App/actions/workflows/integration.yml)
[![Test reports](https://img.shields.io/badge/test%20reports-HTML-informational)](https://mobiuscraftflip.github.io/Caving-App/)
[![Licence: GPL-3.0-or-later](https://img.shields.io/badge/licence-GPL--3.0--or--later-blue)](LICENSE)
[![Android 8.1+](https://img.shields.io/badge/Android-8.1%2B-3DDC84?logo=android&logoColor=white)](docs/building-and-testing.md)
[![Manager: Windows | Linux](https://img.shields.io/badge/manager-Windows%20%7C%20Linux-informational)](docs/management-app.md)
[![Kotlin](https://img.shields.io/badge/Kotlin-Jetpack%20Compose-7F52FF?logo=kotlin&logoColor=white)](app/)
[![Rust + Qt 6](https://img.shields.io/badge/Rust-Qt%206-000000?logo=rust&logoColor=white)](management_app/)

> **A personal project.** This is built for my own caving trips and my own phone, and isn't
> designed for other people to use yet. Expect rough edges, missing set-up help and changes that
> break things without warning. You're welcome to read the code, learn from it or fork it, but
> there's no support, and nothing here is safety equipment: always carry a printed survey and
> tell someone your call-out time.

An Android app for use underground, and **Caving Manager**, a desktop tool for Windows and Linux
that installs the app and manages its library over USB.

- **The app** keeps surveys, rigging topos, route descriptions and notes on the phone, with deep
  zoom for big survey scans. **Cave mode** works over the lock screen in aeroplane mode, with trip
  notes and calls and texts that wait for a signal. It uses no network except an optional sync
  with a shared library in an S3 bucket, and only when you tap **Sync** above ground.
- **The manager** (Rust and Qt 6) installs or builds the app, browses and edits the phone's
  library and the cloud library, views documents, marks rigging topos and routes on surveys, and
  finds the text in scans with OCR.
- **Tools** (`tools/`): Python scripts, such as a converter from PDF route descriptions to
  Markdown for the phone.

The full documentation is in [docs/](docs/README.md). The source is at
<https://forge.scoutdev.org/orson/cave_app>.

## Screenshots

The cave, survey and topos shown are made up for these screenshots.

| Library | Route description | Before going underground |
|---|---|---|
| <img src="docs/screenshots/app-library.png" width="260" alt="The app's library, showing a cave folder with a survey, a route description and a folder of topos"> | <img src="docs/screenshots/app-route-description.png" width="260" alt="A Markdown route description in the app"> | <img src="docs/screenshots/app-cave-mode-checklist.png" width="260" alt="The checklist shown before entering cave mode"> |

A survey in the app, with rigging topo markers (tap one to open the topo) and two routes:

<img src="docs/screenshots/app-survey.png" width="800" alt="A survey in the app with topo markers and routes drawn on it">

Caving Manager, browsing the phone's library and editing the same survey, with route lengths
from its scale bar:

<img src="docs/screenshots/manager-library.png" width="800" alt="Caving Manager browsing the phone's library">

<img src="docs/screenshots/manager-survey.png" width="800" alt="Caving Manager's survey viewer with topo markers and routes">

## Repository layout

| Folder | What it holds |
|---|---|
| `app/` | The Android app (Kotlin, Jetpack Compose), built with Gradle from the repository root |
| `management_app/` | Caving Manager (Rust, Qt 6 / QML via cxx-qt) |
| `tools/` | Python scripts |
| `docs/` | Documentation |

## Building

Both parts build on Windows and Linux. The details, including tests and installing on a phone,
are in [docs/building-and-testing.md](docs/building-and-testing.md).

### Android app

Needs the Android SDK (platform 37) and a JDK 17–25; Android Studio provides both. Gradle finds
the SDK from `local.properties` (Android Studio writes it) or `ANDROID_HOME`.

```sh
./gradlew assembleDebug          # Linux and macOS
.\gradlew.bat assembleDebug      # Windows
```

The APK is in `app/build/outputs/apk/debug/`. `assembleRelease` builds a smaller, optimised APK
in `app/build/outputs/apk/release/`; the manager works with either.

### Caving Manager

Needs Rust, a C++ compiler, and Qt 6 (6.8 or newer) with the QML and QtPdf modules. On Windows,
use Rust's MSVC toolchain with Visual Studio's C++ build tools and Qt for MSVC.

```sh
cd management_app
./run.sh            # Linux: build and run against the system Qt
.\run.ps1           # Windows: finds Qt from QT_DIR, QMAKE, PATH or C:\Qt
cargo test          # unit tests
```

Optional, at run time: adb (the manager can download it), Python 3 with PyMuPDF for
**Convert route PDF…**, and Tesseract and poppler for text search.

## Continuous integration

GitHub Actions runs, for every push to `main` and every pull request:

- the Android unit tests on Linux, and the manager's `cargo test` on Linux and Windows
  ([test.yml](.github/workflows/test.yml))
- integration tests on an Android emulator: the app driven through its UI, cave mode across
  the lock screen, the manager and the app working on the same library, and cloud sync end to
  end against a throwaway S3 server ([integration.yml](.github/workflows/integration.yml)).
  Run them locally with `tools/integration-tests.sh` (or `.ps1`) and an emulator; see
  [docs/building-and-testing.md](docs/building-and-testing.md#integration-tests-on-an-emulator).

Failing tests are annotated on pull requests. The HTML test reports of `main` and of each open
pull request are published at <https://mobiuscraftflip.github.io/Caving-App/>, and each pull
request gets a comment linking to its own.

## Contributing

Bug reports and patches are welcome. Please run the Android unit tests
(`gradlew testDebugUnitTest`) and the manager's `cargo test` before sending a change, and keep
the documentation in `docs/` up to date. Changes are recorded in [CHANGELOG.md](CHANGELOG.md).

## Licence

This program is free software: you can redistribute it and/or modify it under the terms of the
GNU General Public License as published by the Free Software Foundation, either version 3 of the
License, or (at your option) any later version. It is distributed in the hope that it will be
useful, but WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS
FOR A PARTICULAR PURPOSE. See [LICENSE](LICENSE) for the full text, and [LICENSES/](LICENSES/README.md)
for the licences of the third-party software it uses.
