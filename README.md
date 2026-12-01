# Caving app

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

Needs the Android SDK (platform 36) and a JDK 17–25; Android Studio provides both. Gradle finds
the SDK from `local.properties` (Android Studio writes it) or `ANDROID_HOME`.

```sh
./gradlew assembleDebug          # Linux and macOS
.\gradlew.bat assembleDebug      # Windows
```

The APK is in `app/build/outputs/apk/debug/`. The manager can only manage files with a debug
build.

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

The [Jenkinsfile](Jenkinsfile) runs the Android unit tests and the manager's `cargo test` on a
Linux agent and a Windows agent (labels `linux` and `windows`). The tools each agent needs are
listed at the top of the file, and a platform can be skipped when starting a build.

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
