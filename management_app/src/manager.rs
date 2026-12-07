//! The QObject exposed to QML. All ADB work runs on background threads; results are
//! queued back onto the Qt thread.

use crate::adb::{self, Adb, RemoteEntry};
use crate::cloud::{self, Libraries};
use crate::library::Library;
use core::pin::Pin;
use cxx_qt::{CxxQtType, Threading};
use cxx_qt_lib::QString;
use std::path::PathBuf;
use std::process::Command;

#[cxx_qt::bridge]
pub mod qobject {
    unsafe extern "C++" {
        include!("cxx-qt-lib/qstring.h");
        type QString = cxx_qt_lib::QString;
    }

    #[auto_cxx_name]
    extern "RustQt" {
        #[qobject]
        #[qml_element]
        #[qproperty(bool, busy)]
        #[qproperty(QString, status)]
        #[qproperty(QString, log)]
        #[qproperty(QString, adb_path)]
        #[qproperty(bool, adb_found)]
        #[qproperty(bool, adb_managed)]
        #[qproperty(QString, devices_json)]
        #[qproperty(QString, device)]
        #[qproperty(QString, app_version)]
        #[qproperty(QString, apk_path)]
        #[qproperty(QString, current_path)]
        #[qproperty(QString, entries_json)]
        #[qproperty(QString, preview_kind)]
        #[qproperty(QString, preview_title)]
        #[qproperty(QString, preview_path)]
        #[qproperty(QString, preview_url)]
        #[qproperty(QString, preview_base_url)]
        #[qproperty(QString, preview_html)]
        #[qproperty(QString, preview_toc_json)]
        #[qproperty(i32, preview_serial)]
        #[qproperty(QString, preview_map_json)]
        #[qproperty(QString, preview_image_json)]
        #[qproperty(QString, preview_ocr_json)]
        #[qproperty(QString, ocr_done_json)]
        #[qproperty(QString, topos_json)]
        /// `{"dir", "folders"}` from `list_folders`: every folder in the library holding `dir`.
        #[qproperty(QString, folders_json)]
        #[qproperty(QString, map_saved_json)]
        /// `{"path", "text", "doc"?, "map"?, "ocr"?}` after a TOML file is saved (from its editor tab,
        /// or as a sidecar when marks or found text are saved). `doc` etc. are set when it's a
        /// sidecar: its document's library path and the marks and text read back from it.
        #[qproperty(QString, toml_saved_json)]
        /// The cloud library's settings: `{"endpoint", "region", "bucket", "prefix", "access_key",
        /// "has_secret", "complete"}` (the secret key itself never goes to QML).
        #[qproperty(QString, cloud_json)]
        type Manager = super::ManagerRust;
    }

    #[auto_cxx_name]
    extern "RustQt" {
        #[qinvokable]
        fn refresh_devices(self: Pin<&mut Manager>);
        #[qinvokable]
        fn select_device(self: Pin<&mut Manager>, serial: &QString);
        #[qinvokable]
        fn install_adb(self: Pin<&mut Manager>);

        #[qinvokable]
        fn set_apk_url(self: Pin<&mut Manager>, url: &QString);
        #[qinvokable]
        fn install_apk(self: Pin<&mut Manager>);
        #[qinvokable]
        fn build_and_install(self: Pin<&mut Manager>);
        #[qinvokable]
        fn build_release_and_install(self: Pin<&mut Manager>);
        #[qinvokable]
        fn launch_app(self: Pin<&mut Manager>);
        #[qinvokable]
        fn stop_app(self: Pin<&mut Manager>);

        #[qinvokable]
        fn refresh_files(self: Pin<&mut Manager>);
        #[qinvokable]
        fn open_folder(self: Pin<&mut Manager>, name: &QString);
        #[qinvokable]
        fn go_up(self: Pin<&mut Manager>);
        #[qinvokable]
        fn go_to(self: Pin<&mut Manager>, path: &QString);
        #[qinvokable]
        fn make_folder(self: Pin<&mut Manager>, name: &QString);
        #[qinvokable]
        fn rename_entry(self: Pin<&mut Manager>, from: &QString, to: &QString);
        #[qinvokable]
        fn delete_entries(self: Pin<&mut Manager>, names_json: &QString);
        #[qinvokable]
        fn move_entries(self: Pin<&mut Manager>, names_json: &QString, dest: &QString);
        #[qinvokable]
        fn list_folders(self: Pin<&mut Manager>);
        #[qinvokable]
        fn upload(self: Pin<&mut Manager>, urls_json: &QString);
        #[qinvokable]
        fn download(self: Pin<&mut Manager>, names_json: &QString, folder_url: &QString);
        #[qinvokable]
        fn mark_entries(self: Pin<&mut Manager>, names_json: &QString, doc_type: &QString);
        #[qinvokable]
        fn preview(self: Pin<&mut Manager>, name: &QString);
        #[qinvokable]
        fn preview_topo(self: Pin<&mut Manager>, dir: &QString, rel: &QString);
        #[qinvokable]
        fn list_topos(self: Pin<&mut Manager>, dir: &QString);
        #[qinvokable]
        fn save_map(self: Pin<&mut Manager>, dir: &QString, survey: &QString, marks_json: &QString, routes_json: &QString, scale_json: &QString) -> bool;
        #[qinvokable]
        fn check_toml(self: &Manager, text: &QString) -> QString;
        #[qinvokable]
        fn save_toml(self: Pin<&mut Manager>, path: &QString, text: &QString) -> bool;
        #[qinvokable]
        fn find_text(self: Pin<&mut Manager>, path: &QString, local_url: &QString);
        #[qinvokable]
        fn convert_pdf(self: Pin<&mut Manager>, pdf_url: &QString);
        #[qinvokable]
        fn clear_log(self: Pin<&mut Manager>);
        #[qinvokable]
        fn save_cloud(self: Pin<&mut Manager>, json: &QString) -> QString;
        #[qinvokable]
        fn test_cloud(self: Pin<&mut Manager>);
        #[qinvokable]
        fn send_cloud_to_phone(self: Pin<&mut Manager>);
    }

    impl cxx_qt::Threading for Manager {}
}

pub struct ManagerRust {
    busy: bool,
    status: QString,
    log: QString,
    adb_path: QString,
    /// adb exists somewhere (see `adb::locate_adb`).
    adb_found: bool,
    /// The adb in use is the copy the manager downloaded, so it can update it.
    adb_managed: bool,
    devices_json: QString,
    device: QString,
    app_version: QString,
    apk_path: QString,
    current_path: QString,
    entries_json: QString,
    preview_kind: QString,
    preview_title: QString,
    /// The previewed file's library path, which identifies its viewer tab.
    preview_path: QString,
    preview_url: QString,
    preview_base_url: QString,
    preview_html: QString,
    preview_toc_json: QString,
    /// Bumped each time a preview is ready, so QML knows to open the viewer.
    preview_serial: i32,
    /// For a survey: its rigging topo marks, the topos it can link to, and where it is (JSON);
    /// empty for other files.
    preview_map_json: QString,
    /// For an image: its stored size and orientation (`preview::image_info`), or empty.
    preview_image_json: QString,
    /// Text found in the previewed file (`ocr_json`), or empty.
    preview_ocr_json: QString,
    /// After `find_text`: `{"path", "ocr"}`, `ocr` as in `ocr_json`.
    ocr_done_json: QString,
    /// `{"dir", "topos"}`: every rigging topo, as paths relative to `dir` (from `list_topos`).
    topos_json: QString,
    folders_json: QString,
    /// `{"dir", "survey", "marks"}` after marks were saved; `marks` is the JSON that was saved.
    map_saved_json: QString,
    toml_saved_json: QString,
    cloud_json: QString,

    cloud: crate::s3::Config,
    log_lines: Vec<String>,
}

impl Default for ManagerRust {
    fn default() -> Self {
        let apk = adb::default_apk().map(|p| p.display().to_string()).unwrap_or_default();
        let adb = adb::locate_adb();
        let cloud = cloud::load_config();
        Self {
            busy: false,
            status: QString::from("Starting…"),
            log: QString::default(),
            adb_path: QString::from(&adb.as_ref().map(|p| p.display().to_string()).unwrap_or_else(|| "not found".into())),
            adb_found: adb.is_some(),
            adb_managed: adb.as_deref().is_some_and(adb::is_managed),
            devices_json: QString::from("[]"),
            device: QString::default(),
            app_version: QString::default(),
            apk_path: QString::from(&apk),
            current_path: QString::default(),
            entries_json: QString::from("[]"),
            preview_kind: QString::default(),
            preview_title: QString::default(),
            preview_path: QString::default(),
            preview_url: QString::default(),
            preview_base_url: QString::default(),
            preview_html: QString::default(),
            preview_toc_json: QString::from("[]"),
            preview_serial: 0,
            preview_map_json: QString::default(),
            preview_image_json: QString::default(),
            preview_ocr_json: QString::default(),
            ocr_done_json: QString::default(),
            topos_json: QString::default(),
            folders_json: QString::default(),
            map_saved_json: QString::default(),
            toml_saved_json: QString::default(),
            cloud_json: QString::from(&cloud_json(&cloud)),
            cloud,
            log_lines: Vec::new(),
        }
    }
}

/// What a background job hands back to the Qt thread.
enum Outcome {
    Message(String),
    Devices(Vec<adb::Device>, Option<String>),
    Version(Option<String>),
    Preview(Preview),
    /// adb was downloaded; the message to show.
    AdbInstalled(String),
    /// For `topos_json`.
    Topos(String),
    /// For `folders_json`.
    Folders(String),
    /// For `map_saved_json`.
    MapSaved(String, String),
    /// For `ocr_done_json` and `toml_saved_json`, with the message to show.
    OcrDone(String, String, String),
    /// For `toml_saved_json`, with the message to show.
    TomlSaved(String, String),
}

/// A file downloaded and prepared for the viewer.
struct Preview {
    kind: String,
    title: String,
    path: String,
    url: String,
    base_url: String,
    html: String,
    toc_json: String,
    map_json: String,
    image_json: String,
    ocr_json: String,
}

type Logger = std::sync::Arc<dyn Fn(String) + Send + Sync>;

/// The settings for QML, without the secret key.
fn cloud_json(c: &crate::s3::Config) -> String {
    serde_json::json!({
        "endpoint": c.endpoint, "region": c.region, "bucket": c.bucket, "prefix": c.prefix,
        "access_key": c.access_key, "has_secret": !c.secret_key.is_empty(), "complete": c.is_complete(),
    })
    .to_string()
}

impl qobject::Manager {
    fn serial(&self) -> Option<String> {
        let s = self.device().to_string();
        if s.is_empty() { None } else { Some(s) }
    }

    fn append_log(mut self: Pin<&mut Self>, line: String) {
        let lines = &mut self.as_mut().rust_mut().get_mut().log_lines;
        for l in line.lines() {
            lines.push(l.to_string());
        }
        let excess = lines.len().saturating_sub(300);
        lines.drain(..excess);
        let joined = lines.join("\n");
        self.set_log(QString::from(&joined));
    }

    /// Runs `job` on a worker thread. While it runs the UI is marked busy. If `relist` is set,
    /// the current folder is listed again afterwards.
    fn spawn_job<F>(self: Pin<&mut Self>, label: &str, relist: bool, job: F)
    where
        F: FnOnce(&Adb, &Libraries, Logger) -> Result<Outcome, String> + Send + 'static,
    {
        let path = if relist { Some(self.current_path().to_string()) } else { None };
        self.spawn_job_at(label, path, job);
    }

    /// Like [spawn_job], but lists `list_at` afterwards. The current path only changes once
    /// that listing succeeds, so a request refused while busy can't desync the path.
    fn spawn_job_at<F>(mut self: Pin<&mut Self>, label: &str, list_at: Option<String>, job: F)
    where
        F: FnOnce(&Adb, &Libraries, Logger) -> Result<Outcome, String> + Send + 'static,
    {
        if *self.busy() {
            self.as_mut().append_log("Busy, please wait for the current task to finish.".into());
            return;
        }
        self.as_mut().set_busy(true);
        self.as_mut().set_status(QString::from(&format!("{label}…")));
        self.as_mut().append_log(format!("{label}…"));

        let thread = self.qt_thread();
        let serial = self.serial();
        let cloud_cfg = self.rust().cloud.clone();
        std::thread::spawn(move || {
            let adb = Adb::new(serial);
            let libs = Libraries { phone: &adb, cloud: crate::cloud::CloudLibrary::new(&cloud_cfg) };
            let log_thread = thread.clone();
            let logger: Logger = std::sync::Arc::new(move |m: String| {
                let _ = log_thread.queue(move |o| o.append_log(m));
            });
            let result = job(&adb, &libs, logger);
            let listing = match list_at {
                Some(path) if adb.serial.is_some() || cloud::is_cloud(&path) => {
                    let l = libs.list(&path);
                    Some((path, l))
                }
                _ => None,
            };
            let _ = thread.queue(move |mut o| {
                o.as_mut().set_busy(false);
                match result {
                    Ok(Outcome::Message(m)) => {
                        o.as_mut().set_status(QString::from(&m));
                        o.as_mut().append_log(m);
                    }
                    Ok(Outcome::Devices(devices, chosen)) => o.as_mut().apply_devices(devices, chosen),
                    Ok(Outcome::AdbInstalled(m)) => {
                        o.as_mut().append_log(m);
                        o.as_mut().refresh_devices();
                    }
                    Ok(Outcome::Preview(p)) => {
                        o.as_mut().set_preview_kind(QString::from(&p.kind));
                        o.as_mut().set_preview_title(QString::from(&p.title));
                        o.as_mut().set_preview_path(QString::from(&p.path));
                        o.as_mut().set_preview_url(QString::from(&p.url));
                        o.as_mut().set_preview_base_url(QString::from(&p.base_url));
                        o.as_mut().set_preview_html(QString::from(&p.html));
                        o.as_mut().set_preview_toc_json(QString::from(&p.toc_json));
                        o.as_mut().set_preview_map_json(QString::from(&p.map_json));
                        o.as_mut().set_preview_image_json(QString::from(&p.image_json));
                        o.as_mut().set_preview_ocr_json(QString::from(&p.ocr_json));
                        o.as_mut().set_status(QString::from("Ready"));
                        let n = *o.preview_serial() + 1;
                        o.as_mut().set_preview_serial(n);
                    }
                    Ok(Outcome::Folders(json)) => {
                        o.as_mut().set_folders_json(QString::from(&json));
                        o.as_mut().set_status(QString::from("Ready"));
                    }
                    Ok(Outcome::Topos(json)) => {
                        o.as_mut().set_topos_json(QString::from(&json));
                        o.as_mut().set_status(QString::from("Ready"));
                    }
                    Ok(Outcome::MapSaved(json, toml)) => {
                        o.as_mut().set_map_saved_json(QString::from(&json));
                        o.as_mut().set_toml_saved_json(QString::from(&toml));
                        o.as_mut().set_status(QString::from("Saved"));
                    }
                    Ok(Outcome::OcrDone(json, toml, msg)) => {
                        o.as_mut().set_ocr_done_json(QString::from(&json));
                        o.as_mut().set_toml_saved_json(QString::from(&toml));
                        o.as_mut().set_status(QString::from(&msg));
                        o.as_mut().append_log(msg);
                    }
                    Ok(Outcome::TomlSaved(json, msg)) => {
                        o.as_mut().set_toml_saved_json(QString::from(&json));
                        o.as_mut().set_status(QString::from(&msg));
                        o.as_mut().append_log(msg);
                    }
                    Ok(Outcome::Version(v)) => {
                        let text = v.map(|v| format!("Installed: v{v}")).unwrap_or_else(|| "Not installed".into());
                        o.as_mut().set_app_version(QString::from(&text));
                        o.as_mut().set_status(QString::from("Ready"));
                    }
                    Err(e) => {
                        o.as_mut().set_status(QString::from(&format!("Error: {e}")));
                        o.as_mut().append_log(format!("ERROR: {e}"));
                    }
                }
                if let Some((path, listing)) = listing {
                    o.as_mut().apply_listing(path, listing);
                }
            });
        });
    }

    fn apply_listing(mut self: Pin<&mut Self>, path: String, listing: Result<Vec<RemoteEntry>, String>) {
        match listing {
            Ok(entries) => {
                let json: Vec<serde_json::Value> = entries
                    .iter()
                    .map(|e| serde_json::json!({"name": e.name, "dir": e.is_dir, "size": e.size, "modified": e.modified, "type": e.doc_type.clone().unwrap_or_default()}))
                    .collect();
                self.as_mut().set_current_path(QString::from(&path));
                self.as_mut().set_entries_json(QString::from(&serde_json::Value::Array(json).to_string()));
            }
            Err(e) => {
                self.as_mut().set_entries_json(QString::from("[]"));
                self.as_mut().set_status(QString::from(&format!("Error: {e}")));
                self.as_mut().append_log(format!("ERROR listing files: {e}"));
            }
        }
    }

    fn apply_devices(mut self: Pin<&mut Self>, devices: Vec<adb::Device>, chosen: Option<String>) {
        let json: Vec<serde_json::Value> = devices
            .iter()
            .map(|d| serde_json::json!({"serial": d.serial, "state": d.state, "model": d.model}))
            .collect();
        self.as_mut().set_devices_json(QString::from(&serde_json::Value::Array(json).to_string()));
        match chosen {
            Some(serial) => {
                self.as_mut().set_device(QString::from(&serial));
                self.as_mut().set_status(QString::from("Connected"));
                self.as_mut().after_device_selected();
            }
            None => {
                self.as_mut().set_device(QString::default());
                if !cloud::is_cloud(&self.current_path().to_string()) {
                    self.as_mut().set_entries_json(QString::from("[]"));
                }
                self.as_mut().set_app_version(QString::default());
                let msg = if devices.iter().any(|d| d.state == "no permissions") {
                    if cfg!(target_os = "linux") {
                        "Phone found, but this user isn't allowed to use it. Install udev rules for Android (e.g. the android-udev package), then unplug and replug the phone."
                    } else {
                        "Phone found, but adb has no permission to use it."
                    }
                } else if devices.iter().any(|d| d.state == "unauthorized") {
                    "Phone found but not authorised: unlock it and accept the USB debugging prompt."
                } else if devices.is_empty() {
                    "No phone connected. Plug it in with USB debugging enabled."
                } else {
                    "No usable device."
                };
                self.as_mut().set_status(QString::from(msg));
            }
        }
    }

    /// After choosing a phone: read the installed version, then list the library root.
    fn after_device_selected(self: Pin<&mut Self>) {
        let cur = self.current_path().to_string();
        let list_at = if cloud::is_cloud(&cur) { cur } else { String::new() };
        self.spawn_job_at("Checking the caving app", Some(list_at), |adb, _, _| {
            Ok(Outcome::Version(adb.installed_version()?))
        });
    }

    fn list_path(self: Pin<&mut Self>, path: String) {
        if self.serial().is_none() && !cloud::is_cloud(&path) {
            return;
        }
        self.spawn_job_at("Listing files", Some(path), |_, _, _| Ok(Outcome::Message("Ready".into())));
    }
}

fn parse_names(json: &QString) -> Vec<String> {
    serde_json::from_str::<Vec<String>>(&json.to_string()).unwrap_or_default()
}

/// Converts a QML file URL ("file:///C:/x%20y") to a local path.
pub fn url_to_path(url: &str) -> PathBuf {
    let s = url.strip_prefix("file:///").or_else(|| url.strip_prefix("file://")).unwrap_or(url);
    let s = if cfg!(windows) { s.to_string() } else if url.starts_with("file://") { format!("/{s}") } else { s.to_string() };
    PathBuf::from(percent_decode(&s))
}

fn percent_decode(s: &str) -> String {
    let bytes = s.as_bytes();
    let mut out = Vec::with_capacity(bytes.len());
    let mut i = 0;
    while i < bytes.len() {
        if bytes[i] == b'%' && i + 2 < bytes.len() {
            if let Ok(b) = u8::from_str_radix(&s[i + 1..i + 3], 16) {
                out.push(b);
                i += 3;
                continue;
            }
        }
        out.push(bytes[i]);
        i += 1;
    }
    String::from_utf8_lossy(&out).to_string()
}

/// The PDF converter: the project's `tools/pdf_to_mobile.py`, else the copy shipped next to a
/// portable build (`<exe dir>/../share/caving-manager/`, as in the AppImage).
fn pdf_converter_script() -> Option<PathBuf> {
    let in_project = adb::project_root().map(|r| r.join("tools").join("pdf_to_mobile.py"));
    let shipped = std::env::current_exe()
        .ok()
        .and_then(|e| e.parent()?.parent().map(|p| p.join("share/caving-manager/pdf_to_mobile.py")));
    [in_project, shipped].into_iter().flatten().find(|p| p.is_file())
}

fn topos_relative_to(topos: &[String], dir: &str) -> Vec<String> {
    topos.iter().map(|t| crate::sidecar::relative_to(dir, t)).collect()
}

/// Words for the viewer: `{"source", "date", "words": [[page, x, y, w, h, "text"], …]}`.
fn ocr_json(o: &crate::sidecar::Ocr) -> String {
    let words: Vec<serde_json::Value> =
        crate::ocr::decode(&o.words).into_iter().map(|w| serde_json::json!([w.page, w.x, w.y, w.w, w.h, w.text])).collect();
    serde_json::json!({"source": o.source, "date": o.date, "words": words}).to_string()
}

/// Reads `name`'s sidecar file for the viewer. Returns the survey JSON (only for a survey:
/// `{"dir", "survey", "sidecar", "marks", "routes", "scale", "topos", "error"}`, `error` set, and the marks
/// read-only, when the file can't be used) and the found text (`ocr_json`, or empty).
fn load_sidecar(lib: &Libraries, dir: &str, name: &str, is_survey: bool, log: &(dyn Fn(String) + Send + Sync)) -> (String, String) {
    let sidecar = crate::sidecar::sidecar_name(name);
    let (side, error) = match lib.read_text(dir, &sidecar) {
        Ok(None) => (None, None),
        Ok(Some(text)) => match crate::sidecar::parse(&text) {
            Ok(m) if m.document == name => (Some(m), None),
            Ok(m) => (None, Some(format!("{sidecar} belongs to {}, so topos can't be marked and text can't be found here", m.document))),
            Err(e) => (None, Some(format!("{sidecar} couldn't be read: {e}"))),
        },
        Err(e) => (None, Some(format!("Couldn't read {sidecar}: {e}"))),
    };
    if let Some(e) = &error {
        log(format!("ERROR: {e}"));
    }
    let ocr = side.as_ref().and_then(|s| s.ocr.as_ref()).map(ocr_json).unwrap_or_default();
    if !is_survey {
        return (String::new(), ocr);
    }
    let topos = match lib.find_topos_near(dir) {
        Ok(t) => topos_relative_to(&t, dir),
        Err(e) => {
            log(format!("ERROR finding rigging topos: {e}"));
            vec![]
        }
    };
    let (marks, routes, scale) = side.map(|s| (s.topos, s.routes, s.scale)).unwrap_or_default();
    let map = serde_json::json!({"dir": dir, "survey": name, "sidecar": sidecar, "marks": marks, "routes": routes, "scale": scale, "topos": topos, "error": error});
    (map.to_string(), ocr)
}

/// Reads `name`'s sidecar file for changing it: a new one if there's none; an error if it belongs
/// to another document or can't be read (it's then never overwritten).
fn sidecar_for_update(lib: &Libraries, dir: &str, name: &str) -> Result<(String, crate::sidecar::Sidecar), String> {
    let file = crate::sidecar::sidecar_name(name);
    let Some(text) = lib.read_text(dir, &file)? else { return Ok((file, crate::sidecar::Sidecar::new(name))) };
    let existing = crate::sidecar::parse(&text).map_err(|e| format!("{file} couldn't be read, so it was left as it is: {e}"))?;
    if existing.document != name {
        return Err(format!("{file} belongs to {}, so it was left as it is", existing.document));
    }
    Ok((file, existing))
}

/// Writes a sidecar file, or removes it when there's nothing left in it. Returns the
/// `toml_saved_json` for it, so an editor tab showing it can catch up.
fn write_sidecar(lib: &Libraries, dir: &str, file: &str, side: &crate::sidecar::Sidecar) -> Result<String, String> {
    let text = if side.is_empty() {
        lib.delete(dir, file)?;
        String::new()
    } else {
        let t = crate::sidecar::to_toml(side)?;
        lib.write_text(dir, file, &t)?;
        t
    };
    Ok(serde_json::json!({"path": adb::join_rel(dir, file), "text": text}).to_string())
}

/// What's wrong with a TOML file's text, if anything: bad TOML, or (for a sidecar file, one with
/// sidecar fields) something the manager couldn't use.
fn toml_problem(text: &str) -> Option<String> {
    let table: toml::Table = match toml::from_str(text) {
        Ok(t) => t,
        Err(e) => return Some(e.to_string().trim_end().to_string()),
    };
    if ["document", "survey", "topo", "route", "scale", "ocr"].iter().any(|k| table.contains_key(*k)) {
        return crate::sidecar::parse(text).err().map(|e| format!("Not a usable sidecar file: {e}"));
    }
    None
}

/// The JDK for Gradle: $JAVA_HOME, else Android Studio's bundled `jbr` in its default install
/// folder for this OS. `None` means Gradle uses `java` from PATH.
fn find_java_home() -> Option<PathBuf> {
    if let Some(j) = std::env::var_os("JAVA_HOME").filter(|j| !j.is_empty()) {
        return Some(PathBuf::from(j));
    }
    let env = |v: &str| std::env::var_os(v).filter(|d| !d.is_empty()).map(PathBuf::from);
    let mut candidates = Vec::new();
    if cfg!(windows) {
        for var in ["ProgramFiles", "ProgramW6432"] {
            candidates.extend(env(var).map(|d| d.join("Android").join("Android Studio").join("jbr")));
        }
        candidates.extend(env("LOCALAPPDATA").map(|d| d.join("Programs").join("Android Studio").join("jbr")));
    } else if cfg!(target_os = "macos") {
        candidates.push(PathBuf::from("/Applications/Android Studio.app/Contents/jbr/Contents/Home"));
    } else {
        candidates.extend(["/opt/android-studio/jbr", "/usr/local/android-studio/jbr", "/snap/android-studio/current/jbr"].map(PathBuf::from));
        candidates.extend(env("HOME").map(|h| h.join("android-studio").join("jbr")));
    }
    candidates.into_iter().find(|p| p.join("bin").is_dir())
}

impl qobject::Manager {
    /// Looks for adb again (it may have been installed meanwhile) and updates the properties.
    /// Returns whether one was found.
    fn update_adb_state(mut self: Pin<&mut Self>) -> bool {
        let adb = adb::locate_adb();
        let text = adb.as_ref().map(|p| p.display().to_string()).unwrap_or_else(|| "not found".into());
        self.as_mut().set_adb_path(QString::from(&text));
        self.as_mut().set_adb_managed(adb.as_deref().is_some_and(adb::is_managed));
        self.as_mut().set_adb_found(adb.is_some());
        adb.is_some()
    }

    pub fn refresh_devices(mut self: Pin<&mut Self>) {
        if *self.busy() {
            self.as_mut().append_log("Busy, please wait for the current task to finish.".into());
            return;
        }
        if !self.as_mut().update_adb_state() {
            self.as_mut().set_devices_json(QString::from("[]"));
            self.as_mut().set_device(QString::default());
            if !cloud::is_cloud(&self.current_path().to_string()) {
                self.as_mut().set_entries_json(QString::from("[]"));
            }
            self.as_mut().set_app_version(QString::default());
            let msg = "adb wasn't found. Use \"Install adb\" to download it from Google, or install Android platform-tools yourself.";
            self.as_mut().set_status(QString::from(msg));
            self.as_mut().append_log(msg.into());
            return;
        }
        let current = self.serial();
        self.spawn_job("Looking for phones", false, move |adb, _, _| {
            let devices = adb.devices()?;
            let usable: Vec<&adb::Device> = devices.iter().filter(|d| d.state == "device").collect();
            // Keep the current phone if still connected, otherwise take the first usable one.
            let chosen = current
                .filter(|c| usable.iter().any(|d| &d.serial == c))
                .or_else(|| usable.first().map(|d| d.serial.clone()));
            Ok(Outcome::Devices(devices, chosen))
        });
    }

    /// Downloads Google's platform-tools into the per-user folder (or updates that copy).
    pub fn install_adb(self: Pin<&mut Self>) {
        let label = if *self.adb_managed() { "Updating adb" } else { "Downloading adb from Google" };
        self.spawn_job(label, false, move |_, _, log| {
            let rel = crate::adb_install::latest_release()?;
            log(format!("Newest stable platform-tools: {}", rel.version));
            let path = crate::adb_install::install(&rel, &*log)?;
            Ok(Outcome::AdbInstalled(format!("Installed platform-tools {} at {}", rel.version, path.display())))
        });
    }

    pub fn select_device(mut self: Pin<&mut Self>, serial: &QString) {
        // Switching phones mid-task would show one phone's files under another's name.
        if *self.busy() {
            self.as_mut().append_log("Busy, please wait for the current task to finish.".into());
            return;
        }
        self.as_mut().set_device(serial.clone());
        self.after_device_selected();
    }

    pub fn set_apk_url(self: Pin<&mut Self>, url: &QString) {
        let p = url_to_path(&url.to_string());
        self.set_apk_path(QString::from(&p.display().to_string()));
    }

    pub fn install_apk(self: Pin<&mut Self>) {
        let apk = PathBuf::from(self.apk_path().to_string());
        self.spawn_job("Installing the caving app", false, move |adb, _, _| {
            if !apk.exists() {
                return Err(format!("APK not found: {}", apk.display()));
            }
            adb.install(&apk)?;
            let v = adb.installed_version()?.unwrap_or_default();
            Ok(Outcome::Message(format!("Installed v{v}")))
        });
    }

    pub fn build_and_install(self: Pin<&mut Self>) {
        self.build_variant_and_install(false);
    }

    /// The minified release build. It's signed with the same debug key as debug builds (see
    /// app/build.gradle.kts), so it installs over either.
    pub fn build_release_and_install(self: Pin<&mut Self>) {
        self.build_variant_and_install(true);
    }

    fn build_variant_and_install(self: Pin<&mut Self>, release: bool) {
        let (label, task, apk) = if release {
            ("Building the release APK (minifying takes a few minutes)", "assembleRelease", "release/app-release.apk")
        } else {
            ("Building the debug APK (this can take a minute)", "assembleDebug", "debug/app-debug.apk")
        };
        let kind = if release { "release" } else { "debug" };
        self.spawn_job(label, false, move |adb, _, log| {
            let root = adb::project_root().ok_or("Couldn't find the Android project folder")?;
            let gradlew = root.join(if cfg!(windows) { "gradlew.bat" } else { "gradlew" });
            let mut cmd = Command::new(&gradlew);
            cmd.current_dir(&root).args([task, "--console=plain", "-q"]);
            if let Some(j) = find_java_home() {
                cmd.env("JAVA_HOME", j);
            }
            // local.properties may name an SDK that isn't on this machine (e.g. a project folder
            // shared with another OS); Gradle falls back to ANDROID_HOME when that path doesn't exist.
            if std::env::var_os("ANDROID_HOME").is_none() && std::env::var_os("ANDROID_SDK_ROOT").is_none() {
                if let Some(sdk) = adb::default_sdk() {
                    cmd.env("ANDROID_HOME", sdk);
                }
            }
            #[cfg(windows)]
            {
                use std::os::windows::process::CommandExt;
                cmd.creation_flags(0x0800_0000);
            }
            let out = cmd.output().map_err(|e| format!("Couldn't run Gradle: {e}"))?;
            let text = String::from_utf8_lossy(&out.stderr).to_string() + &String::from_utf8_lossy(&out.stdout);
            if !out.status.success() {
                return Err(format!("Build failed:\n{}", text.trim()));
            }
            let apk = root.join("app/build/outputs/apk").join(apk);
            log(format!("Built {}, installing…", apk.display()));
            adb.install(&apk)?;
            let v = adb.installed_version()?.unwrap_or_default();
            Ok(Outcome::Message(format!("Built and installed v{v} ({kind})")))
        });
    }

    pub fn launch_app(self: Pin<&mut Self>) {
        self.spawn_job("Launching the caving app", false, |adb, _, _| {
            adb.launch()?;
            Ok(Outcome::Message("Launched".into()))
        });
    }

    pub fn stop_app(self: Pin<&mut Self>) {
        self.spawn_job("Stopping the caving app", false, |adb, _, _| {
            adb.force_stop()?;
            Ok(Outcome::Message("Stopped".into()))
        });
    }

    pub fn refresh_files(self: Pin<&mut Self>) {
        let p = self.current_path().to_string();
        self.list_path(p);
    }

    pub fn open_folder(self: Pin<&mut Self>, name: &QString) {
        let p = adb::join_rel(&self.current_path().to_string(), &name.to_string());
        self.list_path(p);
    }

    pub fn go_up(self: Pin<&mut Self>) {
        let cur = self.current_path().to_string();
        if cur.is_empty() || cur == cloud::ROOT {
            return;
        }
        let p = adb::parent_rel(&cur);
        self.list_path(p);
    }

    pub fn go_to(self: Pin<&mut Self>, path: &QString) {
        self.list_path(path.to_string());
    }

    pub fn make_folder(self: Pin<&mut Self>, name: &QString) {
        let dir = self.current_path().to_string();
        let name = name.to_string().trim().to_string();
        self.spawn_job("Creating folder", true, move |_, lib, _| {
            lib.make_dir(&dir, &name)?;
            Ok(Outcome::Message(format!("Created {name}")))
        });
    }

    pub fn rename_entry(self: Pin<&mut Self>, from: &QString, to: &QString) {
        let dir = self.current_path().to_string();
        let (from, to) = (from.to_string(), to.to_string().trim().to_string());
        self.spawn_job("Renaming", true, move |_, lib, _| {
            lib.rename(&dir, &from, &to)?;
            Ok(Outcome::Message(format!("Renamed to {to}")))
        });
    }

    pub fn delete_entries(self: Pin<&mut Self>, names_json: &QString) {
        let dir = self.current_path().to_string();
        let names = parse_names(names_json);
        self.spawn_job("Deleting", true, move |_, lib, log| {
            for n in &names {
                lib.delete(&dir, n)?;
                log(format!("Deleted {n}"));
            }
            Ok(Outcome::Message(format!("Deleted {} item(s)", names.len())))
        });
    }

    /// Moves the named entries of the current folder into folder `dest` (a library path).
    pub fn move_entries(self: Pin<&mut Self>, names_json: &QString, dest: &QString) {
        let dir = self.current_path().to_string();
        let names = parse_names(names_json);
        let dest = dest.to_string();
        let shown = match cloud::split(&dest).1 {
            "" => if cloud::is_cloud(&dest) { "the cloud library".to_string() } else { "the library".to_string() },
            d => d.to_string(),
        };
        self.spawn_job("Moving", true, move |_, lib, log| {
            for n in &names {
                if let Some(note) = lib.move_to(&dir, n, &dest)? {
                    log(note);
                }
                log(format!("Moved {n} to {shown}"));
            }
            Ok(Outcome::Message(format!("Moved {} item(s) to {shown}", names.len())))
        });
    }

    /// Lists every folder in the current library into `folders_json`, for choosing where to move things.
    pub fn list_folders(self: Pin<&mut Self>) {
        let dir = self.current_path().to_string();
        self.spawn_job("Finding folders", false, move |_, lib, _| {
            let folders = lib.folders_near(&dir)?;
            Ok(Outcome::Folders(serde_json::json!({"dir": dir, "folders": folders}).to_string()))
        });
    }

    pub fn upload(self: Pin<&mut Self>, urls_json: &QString) {
        let dir = self.current_path().to_string();
        let paths: Vec<PathBuf> = parse_names(urls_json).iter().map(|u| url_to_path(u)).collect();
        self.spawn_job(if cloud::is_cloud(&dir) { "Uploading to the cloud" } else { "Uploading to the phone" }, true, move |_, lib, log| {
            let n = lib.upload(&paths, &dir, &mut |m| log(m))?;
            Ok(Outcome::Message(format!("Uploaded {n} item(s)")))
        });
    }

    pub fn download(self: Pin<&mut Self>, names_json: &QString, folder_url: &QString) {
        let dir = self.current_path().to_string();
        let names = parse_names(names_json);
        let dest = url_to_path(&folder_url.to_string());
        self.spawn_job(if cloud::is_cloud(&dir) { "Downloading from the cloud" } else { "Downloading from the phone" }, false, move |_, lib, _| {
            let n = lib.download(&dir, &names, &dest)?;
            Ok(Outcome::Message(format!("Downloaded {n} file(s) to {}", dest.display())))
        });
    }

    /// Marks the named files as "survey", "route" or "topo"; an empty type clears the mark.
    pub fn mark_entries(self: Pin<&mut Self>, names_json: &QString, doc_type: &QString) {
        let dir = self.current_path().to_string();
        let names = parse_names(names_json);
        let t = doc_type.to_string();
        self.spawn_job("Marking", true, move |_, lib, _| {
            lib.set_types(&dir, &names, if t.is_empty() { None } else { Some(t.as_str()) })?;
            let what = match t.as_str() {
                "survey" => "survey",
                "route" => "route description",
                "topo" => "rigging topo",
                _ => "unmarked",
            };
            Ok(Outcome::Message(format!("Marked {} item(s) as {what}", names.len())))
        });
    }

    /// Downloads a file into a temporary folder and prepares it for the viewer window.
    pub fn preview(self: Pin<&mut Self>, name: &QString) {
        let dir = self.current_path().to_string();
        self.start_preview(dir, name.to_string());
    }

    /// Opens a topo linked from a survey: `rel` is relative to the survey's folder `dir`.
    pub fn preview_topo(mut self: Pin<&mut Self>, dir: &QString, rel: &QString) {
        match crate::sidecar::resolve(&dir.to_string(), &rel.to_string()) {
            Some(path) if cloud::is_cloud(&path) != cloud::is_cloud(&dir.to_string()) => {
                self.as_mut().append_log(format!("ERROR: {rel} is outside the library"))
            }
            Some(path) => {
                let name = path.rsplit('/').next().unwrap_or_default().to_string();
                self.start_preview(adb::parent_rel(&path), name);
            }
            None => self.as_mut().append_log(format!("ERROR: {rel} is outside the library")),
        }
    }

    fn start_preview(self: Pin<&mut Self>, dir: String, name: String) {
        self.spawn_job("Opening", false, move |_, lib, log| {
            let kind = crate::preview::kind_of(&name);
            if kind == "other" {
                return Err(format!("{name} can't be previewed"));
            }
            // A fresh folder per preview, so a viewer that's still open keeps its files.
            let base = std::env::temp_dir().join("caving_manager_preview").join(format!(
                "{}",
                std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map(|d| d.as_millis()).unwrap_or(0)
            ));
            std::fs::create_dir_all(&base).map_err(|e| e.to_string())?;
            lib.download(&dir, &[name.clone()], &base)?;
            let path = base.join(&name);
            let (mut html, mut toc_json) = (String::new(), "[]".to_string());
            if kind == "toml" {
                // The editor gets the file's own text.
                html = std::fs::read_to_string(&path).map_err(|e| format!("Couldn't read {name}: {e}"))?;
            } else if kind == "markdown" || kind == "text" {
                let text = std::fs::read_to_string(&path).map_err(|e| format!("Couldn't read {name}: {e}"))?;
                if kind == "markdown" {
                    let (h, toc) = crate::preview::markdown_to_html(&text, &base);
                    html = h;
                    toc_json = serde_json::Value::Array(
                        toc.iter().map(|t| serde_json::json!({"level": t.level, "title": t.title})).collect(),
                    )
                    .to_string();
                } else {
                    html = format!("<pre>{}</pre>", text.replace('&', "&amp;").replace('<', "&lt;"));
                }
            }
            let is_survey = (kind == "image" || kind == "pdf")
                && lib.read_types(&dir)?.iter().any(|(n, t)| *n == name && t == "survey");
            let image_json = if kind == "image" {
                crate::preview::image_info(&path).map(|v| v.to_string()).unwrap_or_default()
            } else {
                String::new()
            };
            let (map_json, ocr_json) =
                if kind == "image" || kind == "pdf" { load_sidecar(lib, &dir, &name, is_survey, &*log) } else { Default::default() };
            Ok(Outcome::Preview(Preview {
                kind: kind.to_string(),
                path: adb::join_rel(&dir, &name),
                title: name,
                url: crate::preview::file_url(&path),
                base_url: crate::preview::file_url(&base) + "/",
                html,
                toc_json,
                map_json,
                image_json,
                ocr_json,
            }))
        });
    }

    /// Lists every rigging topo in the library, relative to library folder `dir`, into `topos_json`.
    pub fn list_topos(self: Pin<&mut Self>, dir: &QString) {
        let dir = dir.to_string();
        self.spawn_job("Finding rigging topos", false, move |_, lib, _| {
            let topos = topos_relative_to(&lib.find_topos_near(&dir)?, &dir);
            Ok(Outcome::Topos(serde_json::json!({"dir": dir, "topos": topos}).to_string()))
        });
    }

    /// Saves a survey's rigging topo marks, routes and scale (JSON: arrays of `TopoMark` and
    /// `Route`, and a `Scale` or null) to its `.toml` file, or removes the file when there's
    /// nothing in it. Returns false if it couldn't start (busy, bad data).
    pub fn save_map(
        mut self: Pin<&mut Self>,
        dir: &QString,
        survey: &QString,
        marks_json: &QString,
        routes_json: &QString,
        scale_json: &QString,
    ) -> bool {
        if *self.busy() {
            return false;
        }
        let (dir, survey) = (dir.to_string(), survey.to_string());
        let (marks_json, routes_json, scale_json) = (marks_json.to_string(), routes_json.to_string(), scale_json.to_string());
        let parsed = serde_json::from_str::<Vec<crate::sidecar::TopoMark>>(&marks_json)
            .map_err(|e| e.to_string())
            .and_then(|m| crate::sidecar::validate(&m).map(|_| m))
            .and_then(|m| {
                let r = serde_json::from_str::<Vec<crate::sidecar::Route>>(&routes_json).map_err(|e| e.to_string())?;
                crate::sidecar::validate_routes(&r)?;
                let sc = serde_json::from_str::<Option<crate::sidecar::Scale>>(&scale_json).map_err(|e| e.to_string())?;
                crate::sidecar::validate_scale(sc.as_ref())?;
                Ok((m, r, sc))
            });
        let (marks, routes, scale) = match parsed {
            Ok(p) => p,
            Err(e) => {
                self.as_mut().append_log(format!("ERROR: topo marks, routes and scale not saved: {e}"));
                return false;
            }
        };
        let list_at = (self.current_path().to_string() == dir).then(|| dir.clone());
        self.spawn_job_at("Saving the survey's topos and routes", list_at, move |_, lib, _| {
            // Keeps the found text that's in the same file.
            let (file, mut side) = sidecar_for_update(lib, &dir, &survey)?;
            side.topos = marks;
            side.routes = routes;
            side.scale = scale;
            let toml = write_sidecar(lib, &dir, &file, &side)?;
            let json = serde_json::json!({"dir": dir, "survey": survey, "marks": marks_json, "routes": routes_json, "scale": scale_json});
            Ok(Outcome::MapSaved(json.to_string(), toml))
        });
        true
    }

    /// What's wrong with a TOML file's text ("" if nothing), for the editor to show as you type.
    pub fn check_toml(&self, text: &QString) -> QString {
        QString::from(&toml_problem(&text.to_string()).unwrap_or_default())
    }

    /// Saves a TOML file edited in its tab (`path` is its library path). Refuses text that
    /// [check_toml] objects to, or if busy (returns false). A sidecar's document tab is sent the
    /// marks and found text read back from it.
    pub fn save_toml(mut self: Pin<&mut Self>, path: &QString, text: &QString) -> bool {
        if *self.busy() {
            return false;
        }
        let (path, text) = (path.to_string(), text.to_string());
        if let Some(p) = toml_problem(&text) {
            self.as_mut().append_log(format!("ERROR: {path} not saved: {p}"));
            return false;
        }
        let dir = adb::parent_rel(&path);
        let name = path.rsplit('/').next().unwrap_or_default().to_string();
        let list_at = (self.current_path().to_string() == dir).then(|| dir.clone());
        self.spawn_job_at(&format!("Saving {name}"), list_at, move |_, lib, log| {
            lib.write_text(&dir, &name, &text)?;
            let mut json = serde_json::json!({"path": path, "text": text});
            if let Ok(side) = crate::sidecar::parse(&text) {
                if crate::sidecar::sidecar_name(&side.document) == name {
                    let doc = side.document;
                    let is_survey = lib.read_types(&dir)?.iter().any(|(n, t)| *n == doc && t == "survey");
                    let (map, ocr) = load_sidecar(lib, &dir, &doc, is_survey, &*log);
                    json["doc"] = adb::join_rel(&dir, &doc).into();
                    json["map"] = map.into();
                    json["ocr"] = ocr.into();
                }
            }
            Ok(Outcome::TomlSaved(json.to_string(), format!("Saved {name}")))
        });
        true
    }

    /// Finds the text in an image or PDF (see `ocr.rs`) and stores it in its sidecar file, so it can
    /// be searched. `path` is its library path, `local_url` the copy the viewer downloaded.
    pub fn find_text(self: Pin<&mut Self>, path: &QString, local_url: &QString) {
        let path = path.to_string();
        let local = url_to_path(&local_url.to_string());
        let list_at = {
            let dir = adb::parent_rel(&path);
            (self.current_path().to_string() == dir).then_some(dir)
        };
        self.spawn_job_at("Finding the text", list_at, move |_, lib, log| {
            let dir = adb::parent_rel(&path);
            let name = path.rsplit('/').next().unwrap_or_default().to_string();
            let kind = crate::preview::kind_of(&name);
            let (words, source) = crate::ocr::recognise(&local, kind, &*log)?;
            let (file, mut side) = sidecar_for_update(lib, &dir, &name)?;
            let ocr = crate::sidecar::Ocr { source, date: crate::ocr::today(), words: crate::ocr::encode(&words) };
            let json = format!("{{\"path\": {}, \"ocr\": {}}}", serde_json::Value::from(path.clone()), ocr_json(&ocr));
            side.ocr = Some(ocr);
            let toml = write_sidecar(lib, &dir, &file, &side)?;
            Ok(Outcome::OcrDone(json, toml, format!("Found {} words in {name}; saved in {file}", words.len())))
        });
    }

    /// Converts a PDF route description on this PC into a mobile-friendly Markdown document
    /// (tools/pdf_to_mobile.py), uploads it to the current folder and marks it as a route description.
    pub fn convert_pdf(self: Pin<&mut Self>, pdf_url: &QString) {
        let dir = self.current_path().to_string();
        let pdf = url_to_path(&pdf_url.to_string());
        self.spawn_job("Converting route description", true, move |_, lib, log| {
            let script = pdf_converter_script().ok_or("Couldn't find tools/pdf_to_mobile.py")?;
            let stem = pdf.file_stem().map(|s| s.to_string_lossy().to_string()).ok_or("Not a file")?;
            let name = format!("{stem}.md");
            let out_dir = std::env::temp_dir().join("caving_manager_convert");
            let _ = std::fs::remove_dir_all(&out_dir);
            std::fs::create_dir_all(&out_dir).map_err(|e| e.to_string())?;
            let out = out_dir.join(&name);

            let run = |python: &str| {
                let mut c = Command::new(python);
                c.arg(&script).arg(&pdf).arg(&out).env("PYTHONIOENCODING", "utf-8");
                #[cfg(windows)]
                {
                    use std::os::windows::process::CommandExt;
                    c.creation_flags(0x0800_0000);
                }
                c.output()
            };
            // Many Linux distros only have `python3`; Windows has `python` or the `py` launcher.
            let pythons: &[&str] = if cfg!(windows) { &["python", "py"] } else { &["python3", "python"] };
            let mut output = run(pythons[0]);
            for python in &pythons[1..] {
                if output.is_err() {
                    output = run(python);
                }
            }
            let output = output.map_err(|e| format!("Couldn't run Python ({}): {e}", pythons.join(", ")))?;
            let stdout = String::from_utf8_lossy(&output.stdout).to_string();
            let stderr = String::from_utf8_lossy(&output.stderr).to_string();
            if !output.status.success() {
                if stderr.contains("No module named") && stderr.contains("pymupdf") {
                    return Err("The converter needs PyMuPDF: run  pip install pymupdf".into());
                }
                return Err(format!("Conversion failed:
{}", stderr.trim()));
            }
            log(stdout.trim().to_string());
            lib.upload(&[out], &dir, &mut |m| log(m))?;
            lib.set_types(&dir, &[name.clone()], Some("route"))?;
            Ok(Outcome::Message(format!("Converted and uploaded {name} (marked as a route description)")))
        });
    }

    /// Saves the cloud settings (JSON as in `cloud_json`, plus `secret_key`; an empty secret keeps
    /// the saved one). Returns "" or what's wrong.
    pub fn save_cloud(mut self: Pin<&mut Self>, json: &QString) -> QString {
        let v: serde_json::Value = match serde_json::from_str(&json.to_string()) {
            Ok(v) => v,
            Err(e) => return QString::from(&e.to_string()),
        };
        let field = |k: &str| v.get(k).and_then(|x| x.as_str()).unwrap_or_default().trim().to_string();
        let old = self.rust().cloud.clone();
        let secret = v.get("secret_key").and_then(|x| x.as_str()).unwrap_or_default().to_string();
        let cfg = crate::s3::Config {
            endpoint: field("endpoint"),
            region: field("region"),
            bucket: field("bucket"),
            prefix: field("prefix").trim_matches('/').to_string(),
            access_key: field("access_key"),
            secret_key: if secret.is_empty() { old.secret_key } else { secret },
        };
        if !cfg.endpoint.is_empty() {
            if let Err(e) = crate::s3::Client::new(&cfg) {
                return QString::from(&e);
            }
        }
        if let Err(e) = cloud::save_config(&cfg) {
            return QString::from(&e);
        }
        self.as_mut().set_cloud_json(QString::from(&cloud_json(&cfg)));
        self.as_mut().rust_mut().get_mut().cloud = cfg;
        self.as_mut().append_log("Saved the cloud settings".into());
        QString::default()
    }

    /// Checks the cloud settings by listing the library, and opens it if that works.
    pub fn test_cloud(self: Pin<&mut Self>) {
        self.spawn_job_at("Connecting to the cloud library", Some(cloud::ROOT.to_string()), |_, lib, _| {
            let c = lib.cloud.as_ref().map_err(|e| e.clone())?;
            let n = c.test()?;
            Ok(Outcome::Message(format!("Connected to the cloud library ({n} item(s) at the top)")))
        });
    }

    /// Copies the cloud settings (secret key included) to the phone over USB, so the app can sync
    /// without typing them in. They go beside the library; the app moves them into its private
    /// storage and deletes that copy the next time it reads its settings.
    pub fn send_cloud_to_phone(self: Pin<&mut Self>) {
        let cfg = self.rust().cloud.clone();
        self.spawn_job("Sending the cloud settings to the phone", false, move |adb, _, _| {
            if !cfg.is_complete() {
                return Err("Fill in and save the cloud settings first".into());
            }
            adb.write_app_file(crate::cloud::PHONE_SETTINGS, &serde_json::to_string_pretty(&cfg).map_err(|e| e.to_string())?)?;
            Ok(Outcome::Message("Sent the cloud settings to the phone. Open the app's library to sync.".into()))
        });
    }

    pub fn clear_log(mut self: Pin<&mut Self>) {
        self.as_mut().rust_mut().get_mut().log_lines.clear();
        self.set_log(QString::default());
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn toml_problems() {
        assert_eq!(toml_problem("title = \"x\"\n[a]\nb = 1\n"), None, "any valid TOML");
        assert!(toml_problem("x =\n").unwrap().contains("line 1"));
        assert_eq!(toml_problem("document = \"ExamplePot.jpg\"\n[[topo]]\nfile = \"a.pdf\"\nx = 0.5\ny = 0.5\n"), None);
        let p = toml_problem("document = \"ExamplePot.jpg\"\n[[topo]]\nfile = \"a.pdf\"\nx = 1.5\ny = 0.5\n").unwrap();
        assert!(p.contains("outside the page"), "{p}");
        assert!(toml_problem("[[topo]]\nfile = \"a.pdf\"\nx = 0.5\ny = 0.5\n").is_some(), "a sidecar needs its document");
    }

    #[test]
    fn urls() {
        if cfg!(windows) {
            assert_eq!(url_to_path("file:///C:/Users/x%20y/a.pdf"), PathBuf::from("C:/Users/x y/a.pdf"));
        }
        assert_eq!(percent_decode("a%2Fb%"), "a/b%");
    }
}
