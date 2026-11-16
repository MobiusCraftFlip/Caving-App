use cxx_qt_build::{CxxQtBuilder, QmlModule};

fn main() {
    CxxQtBuilder::new_qml_module(QmlModule::new("com.caving.manager").qml_files(["qml/main.qml"]))
        .files(["src/manager.rs"])
        .build();
}
