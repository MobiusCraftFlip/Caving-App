//! Sets the application icon (see `app_icon.h`).

#[cxx::bridge]
pub mod ffi {
    unsafe extern "C++" {
        include!("caving-manager/src/app_icon.h");
        /// Call after the QGuiApplication exists.
        fn set_app_icon();
    }
}
