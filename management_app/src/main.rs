//! Caving Manager: installs the Caving Android app and manages its offline library over ADB.

mod adb;
mod app_icon;
mod ocr;
mod sidecar;
mod s3;
mod library;
mod cloud;
mod adb_install;
mod manager;
mod preview;
#[cfg(test)]
mod emulator_tests;

use cxx_qt_lib::{QGuiApplication, QQmlApplicationEngine, QUrl};

fn main() {
    // Plain desktop look (box buttons, system palette) unless the user picked a style.
    if std::env::var_os("QT_QUICK_CONTROLS_STYLE").is_none() {
        std::env::set_var("QT_QUICK_CONTROLS_STYLE", "Fusion");
    }
    // Qt refuses to decode images over 256 MB by default, which rules out big survey scans
    // (some are 340 megapixels). The viewer only ever decodes a downscaled overview or a
    // screen-sized region, so the real memory use stays small.
    if std::env::var_os("QT_IMAGEIO_MAXALLOC").is_none() {
        std::env::set_var("QT_IMAGEIO_MAXALLOC", "4096");
    }
    let mut app = QGuiApplication::new();
    app_icon::ffi::set_app_icon();
    let mut engine = QQmlApplicationEngine::new();
    if let Some(engine) = engine.as_mut() {
        engine.load(&QUrl::from("qrc:/qt/qml/com/caving/manager/qml/main.qml"));
    }
    if let Some(app) = app.as_mut() {
        app.exec();
    }
}
