use cxx_qt_build::{CxxQtBuilder, QmlModule};

fn main() {
    CxxQtBuilder::new_qml_module(QmlModule::new("com.caving.manager").qml_files(["qml/main.qml"]))
        .files(["src/manager.rs", "src/app_icon.rs"])
        .qrc("icons/icons.qrc")
        .build();

    // The exe's own icon in Explorer and the taskbar.
    #[cfg(windows)]
    {
        println!("cargo:rerun-if-changed=icons/caving-manager.rc");
        println!("cargo:rerun-if-changed=icons/caving-manager.ico");
        embed_resource::compile("icons/caving-manager.rc", embed_resource::NONE).manifest_optional().unwrap();
    }
}
