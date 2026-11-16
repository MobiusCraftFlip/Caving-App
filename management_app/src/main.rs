//! Caving Manager: installs the Caving Android app and manages its offline library over ADB.

mod adb;
mod manager;

use cxx_qt_lib::{QGuiApplication, QQmlApplicationEngine, QUrl};

fn main() {
    // Material style (dark theme is set in QML), unless the user picked a style.
    if std::env::var_os("QT_QUICK_CONTROLS_STYLE").is_none() {
        std::env::set_var("QT_QUICK_CONTROLS_STYLE", "Material");
    }
    let mut app = QGuiApplication::new();
    let mut engine = QQmlApplicationEngine::new();
    if let Some(engine) = engine.as_mut() {
        engine.load(&QUrl::from("qrc:/qt/qml/com/caving/manager/qml/main.qml"));
    }
    if let Some(app) = app.as_mut() {
        app.exec();
    }
}
