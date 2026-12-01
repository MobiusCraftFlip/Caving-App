# Licences

The Caving app, Caving Manager and the scripts in `tools/` are licensed under the
**GNU General Public License v3.0 or later** ([GPL-3.0-or-later.txt](GPL-3.0-or-later.txt)).
The same text is in [LICENSE](../LICENSE) at the root, where code forges look for it.

## Third-party software

The project uses the following software, under its own licence. None of it is copied into this
repository: Gradle and Cargo download the libraries when building, and the external programs
are installed separately.

| Software | Used by | Licence |
|---|---|---|
| AndroidX and Jetpack Compose | Android app | Apache-2.0 |
| multiplatform-markdown-renderer (Mike Penz) | Android app | Apache-2.0 |
| Gradle wrapper (`gradle/wrapper/`) | Android build | Apache-2.0 |
| Qt 6 | Manager | LGPL-3.0 (or GPL / commercial) |
| cxx, cxx-qt | Manager | MIT OR Apache-2.0 |
| Other Rust crates (`management_app/Cargo.lock`) | Manager | Mostly MIT OR Apache-2.0; also BSD, ISC, Zlib, Unicode-3.0 and CDLA-Permissive-2.0, all compatible with the GPL |
| adb (Android platform-tools), run as a separate program | Manager | Apache-2.0 |
| Tesseract, run as a separate program | Manager (OCR) | Apache-2.0 |
| poppler (`pdftotext`, `pdftoppm`), run as a separate program | Manager (OCR) | GPL-2.0-or-later |
| PyMuPDF | `tools/pdf_to_mobile.py` | AGPL-3.0 (or commercial) |

PyMuPDF's AGPL adds one condition to the GPL: if `pdf_to_mobile.py` is offered to users as a
network service, its source (including PyMuPDF) must be offered to them too.

To list the Rust crates' licences: `cargo metadata --format-version 1` in `management_app/`.
