//! Caving Manager: installs the Caving Android app and manages its offline library over ADB.

mod adb;
mod app_icon;
mod adb_install;
mod manager;
mod preview;

use cxx_qt_lib::{QGuiApplication, QQmlApplicationEngine, QUrl};

fn main() {
    // Plain desktop look (box buttons, system palette) unless the user picked a style.
    if std::env::var_os("QT_QUICK_CONTROLS_STYLE").is_none() {
        std::env::set_var("QT_QUICK_CONTROLS_STYLE", "Fusion");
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
