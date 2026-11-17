//! The QObject exposed to QML. All ADB work runs on background threads; results are
//! queued back onto the Qt thread.

use crate::adb::{self, Adb, RemoteEntry};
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
        #[qproperty(QString, preview_url)]
        #[qproperty(QString, preview_base_url)]
        #[qproperty(QString, preview_html)]
        #[qproperty(QString, preview_toc_json)]
        #[qproperty(i32, preview_serial)]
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
        fn upload(self: Pin<&mut Manager>, urls_json: &QString);
        #[qinvokable]
        fn download(self: Pin<&mut Manager>, names_json: &QString, folder_url: &QString);
        #[qinvokable]
        fn mark_entries(self: Pin<&mut Manager>, names_json: &QString, doc_type: &QString);
        #[qinvokable]
        fn preview(self: Pin<&mut Manager>, name: &QString);
        #[qinvokable]
        fn convert_pdf(self: Pin<&mut Manager>, pdf_url: &QString);
        #[qinvokable]
        fn clear_log(self: Pin<&mut Manager>);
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
    preview_url: QString,
    preview_base_url: QString,
    preview_html: QString,
    preview_toc_json: QString,
    /// Bumped each time a preview is ready, so QML knows to open the viewer.
    preview_serial: i32,

    log_lines: Vec<String>,
}

impl Default for ManagerRust {
    fn default() -> Self {
        let apk = adb::default_apk().map(|p| p.display().to_string()).unwrap_or_default();
        let adb = adb::locate_adb();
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
            preview_url: QString::default(),
            preview_base_url: QString::default(),
            preview_html: QString::default(),
            preview_toc_json: QString::from("[]"),
            preview_serial: 0,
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
}

/// A file downloaded and prepared for the viewer.
struct Preview {
    kind: String,
    title: String,
    url: String,
    base_url: String,
    html: String,
    toc_json: String,
}

type Logger = std::sync::Arc<dyn Fn(String) + Send + Sync>;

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
        F: FnOnce(&Adb, Logger) -> Result<Outcome, String> + Send + 'static,
    {
        let path = if relist { Some(self.current_path().to_string()) } else { None };
        self.spawn_job_at(label, path, job);
    }

    /// Like [spawn_job], but lists `list_at` afterwards. The current path only changes once
    /// that listing succeeds, so a request refused while busy can't desync the path.
    fn spawn_job_at<F>(mut self: Pin<&mut Self>, label: &str, list_at: Option<String>, job: F)
    where
        F: FnOnce(&Adb, Logger) -> Result<Outcome, String> + Send + 'static,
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
        std::thread::spawn(move || {
            let adb = Adb::new(serial);
            let log_thread = thread.clone();
            let logger: Logger = std::sync::Arc::new(move |m: String| {
                let _ = log_thread.queue(move |o| o.append_log(m));
            });
            let result = job(&adb, logger);
            let listing = match list_at {
                Some(path) if adb.serial.is_some() => {
                    let l = adb.list(&path);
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
                        o.as_mut().set_preview_url(QString::from(&p.url));
                        o.as_mut().set_preview_base_url(QString::from(&p.base_url));
                        o.as_mut().set_preview_html(QString::from(&p.html));
                        o.as_mut().set_preview_toc_json(QString::from(&p.toc_json));
                        o.as_mut().set_status(QString::from("Ready"));
                        let n = *o.preview_serial() + 1;
                        o.as_mut().set_preview_serial(n);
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
                self.as_mut().set_entries_json(QString::from("[]"));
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
        self.spawn_job_at("Checking the caving app", Some(String::new()), |adb, _| {
            Ok(Outcome::Version(adb.installed_version()?))
        });
    }

    fn list_path(self: Pin<&mut Self>, path: String) {
        if self.serial().is_none() {
            return;
        }
        self.spawn_job_at("Listing files", Some(path), |_, _| Ok(Outcome::Message("Ready".into())));
    }
}

fn parse_names(json: &QString) -> Vec<String> {
    serde_json::from_str::<Vec<String>>(&json.to_string()).unwrap_or_default()
}

/// Converts a QML file URL ("file:///D:/x%20y") to a local path.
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

/// Android Studio's bundled JDK, used for Gradle if JAVA_HOME isn't set (otherwise Gradle
/// uses `java` from PATH).
fn find_java_home() -> Option<PathBuf> {
    if let Ok(j) = std::env::var("JAVA_HOME") {
        return Some(PathBuf::from(j));
    }
    ["D:/Program Files/Android/Android Studio/jbr", "C:/Program Files/Android/Android Studio/jbr"]
        .iter()
        .map(PathBuf::from)
        .find(|p| p.join("bin").exists())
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
            self.as_mut().set_entries_json(QString::from("[]"));
            self.as_mut().set_app_version(QString::default());
            let msg = "adb wasn't found. Use \"Install adb\" to download it from Google, or install Android platform-tools yourself.";
            self.as_mut().set_status(QString::from(msg));
            self.as_mut().append_log(msg.into());
            return;
        }
        let current = self.serial();
        self.spawn_job("Looking for phones", false, move |adb, _| {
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
        self.spawn_job(label, false, move |_, log| {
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
        self.spawn_job("Installing the caving app", false, move |adb, _| {
            if !apk.exists() {
                return Err(format!("APK not found: {}", apk.display()));
            }
            adb.install(&apk)?;
            let v = adb.installed_version()?.unwrap_or_default();
            Ok(Outcome::Message(format!("Installed v{v}")))
        });
    }

    pub fn build_and_install(self: Pin<&mut Self>) {
        self.spawn_job("Building the debug APK (this can take a minute)", false, move |adb, log| {
            let root = adb::project_root().ok_or("Couldn't find the Android project folder")?;
            let gradlew = root.join(if cfg!(windows) { "gradlew.bat" } else { "gradlew" });
            let mut cmd = Command::new(&gradlew);
            cmd.current_dir(&root).args(["assembleDebug", "--console=plain", "-q"]);
            if let Some(j) = find_java_home() {
                cmd.env("JAVA_HOME", j);
            }
            // local.properties may name another machine's SDK (it's shared with Windows); Gradle
            // falls back to ANDROID_HOME when that path doesn't exist.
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
            log("Build finished, installing…".into());
            let apk = root.join("app/build/outputs/apk/debug/app-debug.apk");
            adb.install(&apk)?;
            let v = adb.installed_version()?.unwrap_or_default();
            Ok(Outcome::Message(format!("Built and installed v{v}")))
        });
    }

    pub fn launch_app(self: Pin<&mut Self>) {
        self.spawn_job("Launching the caving app", false, |adb, _| {
            adb.launch()?;
            Ok(Outcome::Message("Launched".into()))
        });
    }

    pub fn stop_app(self: Pin<&mut Self>) {
        self.spawn_job("Stopping the caving app", false, |adb, _| {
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
        let p = adb::parent_rel(&self.current_path().to_string());
        self.list_path(p);
    }

    pub fn go_to(self: Pin<&mut Self>, path: &QString) {
        self.list_path(path.to_string());
    }

    pub fn make_folder(self: Pin<&mut Self>, name: &QString) {
        let dir = self.current_path().to_string();
        let name = name.to_string().trim().to_string();
        self.spawn_job("Creating folder", true, move |adb, _| {
            adb.make_dir(&dir, &name)?;
            Ok(Outcome::Message(format!("Created {name}")))
        });
    }

    pub fn rename_entry(self: Pin<&mut Self>, from: &QString, to: &QString) {
        let dir = self.current_path().to_string();
        let (from, to) = (from.to_string(), to.to_string().trim().to_string());
        self.spawn_job("Renaming", true, move |adb, _| {
            adb.rename(&dir, &from, &to)?;
            Ok(Outcome::Message(format!("Renamed to {to}")))
        });
    }

    pub fn delete_entries(self: Pin<&mut Self>, names_json: &QString) {
        let dir = self.current_path().to_string();
        let names = parse_names(names_json);
        self.spawn_job("Deleting", true, move |adb, log| {
            for n in &names {
                adb.delete(&dir, n)?;
                log(format!("Deleted {n}"));
            }
            Ok(Outcome::Message(format!("Deleted {} item(s)", names.len())))
        });
    }

    pub fn upload(self: Pin<&mut Self>, urls_json: &QString) {
        let dir = self.current_path().to_string();
        let paths: Vec<PathBuf> = parse_names(urls_json).iter().map(|u| url_to_path(u)).collect();
        self.spawn_job("Uploading to the phone", true, move |adb, log| {
            let n = adb.upload(&paths, &dir, &mut |m| log(m))?;
            Ok(Outcome::Message(format!("Uploaded {n} item(s)")))
        });
    }

    pub fn download(self: Pin<&mut Self>, names_json: &QString, folder_url: &QString) {
        let dir = self.current_path().to_string();
        let names = parse_names(names_json);
        let dest = url_to_path(&folder_url.to_string());
        self.spawn_job("Downloading from the phone", false, move |adb, _| {
            let n = adb.download(&dir, &names, &dest)?;
            Ok(Outcome::Message(format!("Downloaded {n} file(s) to {}", dest.display())))
        });
    }

    /// Marks the named files as "survey", "route" or "topo"; an empty type clears the mark.
    pub fn mark_entries(self: Pin<&mut Self>, names_json: &QString, doc_type: &QString) {
        let dir = self.current_path().to_string();
        let names = parse_names(names_json);
        let t = doc_type.to_string();
        self.spawn_job("Marking", true, move |adb, _| {
            adb.set_types(&dir, &names, if t.is_empty() { None } else { Some(t.as_str()) })?;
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
        let name = name.to_string();
        self.spawn_job("Opening", false, move |adb, _| {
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
            adb.download(&dir, &[name.clone()], &base)?;
            let path = base.join(&name);
            let (mut html, mut toc_json) = (String::new(), "[]".to_string());
            if kind == "markdown" || kind == "text" {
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
            Ok(Outcome::Preview(Preview {
                kind: kind.to_string(),
                title: name,
                url: crate::preview::file_url(&path),
                base_url: crate::preview::file_url(&base) + "/",
                html,
                toc_json,
            }))
        });
    }

    /// Converts a PDF route description on this PC into a mobile-friendly Markdown document
    /// (tools/pdf_to_mobile.py), uploads it to the current folder and marks it as a route description.
    pub fn convert_pdf(self: Pin<&mut Self>, pdf_url: &QString) {
        let dir = self.current_path().to_string();
        let pdf = url_to_path(&pdf_url.to_string());
        self.spawn_job("Converting route description", true, move |adb, log| {
            let root = adb::project_root().ok_or("Couldn't find the project folder (tools/pdf_to_mobile.py)")?;
            let script = root.join("tools").join("pdf_to_mobile.py");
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
            let output = run("python").or_else(|_| run("py")).map_err(|e| format!("Couldn't run Python: {e}"))?;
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
            adb.upload(&[out], &dir, &mut |m| log(m))?;
            adb.set_types(&dir, &[name.clone()], Some("route"))?;
            Ok(Outcome::Message(format!("Converted and uploaded {name} (marked as a route description)")))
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
    fn urls() {
        if cfg!(windows) {
            assert_eq!(url_to_path("file:///D:/Users/x%20y/a.pdf"), PathBuf::from("D:/Users/x y/a.pdf"));
        }
        assert_eq!(percent_decode("a%2Fb%"), "a/b%");
    }
}
