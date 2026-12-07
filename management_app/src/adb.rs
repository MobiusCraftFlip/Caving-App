//! Thin wrapper around the `adb` command-line tool.
//!
//! The caving app keeps its library in its own folder in shared storage
//! (`/sdcard/Android/data/com.caving.app/files/library`), which the adb shell can read and write
//! with any build of the app, release included. Files are listed and changed with `adb shell`,
//! uploaded with `adb push` and downloaded as a tar stream with `adb exec-out`.

use std::io::Read;
use std::path::{Path, PathBuf};
use std::process::{Command, Stdio};

pub const PACKAGE: &str = "com.caving.app";
/// The app's folder in shared storage, which Android creates when the app first runs.
pub const APP_DIR: &str = "/sdcard/Android/data/com.caving.app/files";
pub const LIBRARY: &str = "/sdcard/Android/data/com.caving.app/files/library";
/// Per-folder file of document types, shared with the app: one `type<TAB>name` line per file.
pub const TYPES_FILE: &str = ".doctypes";
/// Valid document types (the app's `DocType` keys).
pub const DOC_TYPES: [&str; 3] = ["survey", "route", "topo"];
/// Where uploads are pushed before they're copied into the library.
const TMP: &str = "/data/local/tmp/caving_manager";

#[cfg(windows)]
use std::os::windows::process::CommandExt;
#[cfg(windows)]
const CREATE_NO_WINDOW: u32 = 0x0800_0000;

#[derive(Debug, Clone, PartialEq)]
pub struct Device {
    pub serial: String,
    /// "device", "unauthorized", "offline", ...
    pub state: String,
    pub model: String,
}

#[derive(Debug, Clone, PartialEq)]
pub struct RemoteEntry {
    pub name: String,
    pub is_dir: bool,
    pub size: u64,
    /// Seconds since the Unix epoch.
    pub modified: i64,
    /// "survey", "route" or "topo" if the file has been marked.
    pub doc_type: Option<String>,
}

pub type Result<T> = std::result::Result<T, String>;

/// Locates adb: $ADB, the SDK named in the project's local.properties, $ANDROID_HOME,
/// Android Studio's default SDK folder, PATH, then the copy the manager downloaded itself. `None` if there's no adb anywhere.
pub fn locate_adb() -> Option<PathBuf> {
    let exe = if cfg!(windows) { "adb.exe" } else { "adb" };
    if let Ok(p) = std::env::var("ADB") {
        return Some(PathBuf::from(p));
    }
    let mut candidates = Vec::new();
    if let Some(sdk) = sdk_from_local_properties() {
        candidates.push(sdk);
    }
    for var in ["ANDROID_HOME", "ANDROID_SDK_ROOT"] {
        if let Ok(v) = std::env::var(var) {
            candidates.push(PathBuf::from(v));
        }
    }
    candidates.extend(default_sdk());
    let sdk_adb = candidates.into_iter().map(|sdk| sdk.join("platform-tools").join(exe));
    let path_adb = std::env::var_os("PATH")
        .map(|p| std::env::split_paths(&p).map(|d| d.join(exe)).collect::<Vec<_>>())
        .unwrap_or_default();
    sdk_adb.chain(path_adb).chain(crate::adb_install::managed_adb()).find(|p| p.is_file())
}

/// Where Android Studio puts the SDK by default, if it's there.
pub fn default_sdk() -> Option<PathBuf> {
    let p = if cfg!(windows) {
        PathBuf::from(std::env::var_os("LOCALAPPDATA")?).join("Android").join("Sdk")
    } else if cfg!(target_os = "macos") {
        PathBuf::from(std::env::var_os("HOME")?).join("Library/Android/sdk")
    } else {
        PathBuf::from(std::env::var_os("HOME")?).join("Android/Sdk")
    };
    p.join("platforms").is_dir().then_some(p)
}

/// [locate_adb], or plain "adb" (which will fail with a clear error) if there's none.
pub fn find_adb() -> PathBuf {
    locate_adb().unwrap_or_else(|| PathBuf::from(if cfg!(windows) { "adb.exe" } else { "adb" }))
}

/// True if `adb` is the copy the manager downloaded.
pub fn is_managed(adb: &Path) -> bool {
    crate::adb_install::managed_adb().is_some_and(|m| m == adb)
}

/// Walks up from the working directory and the executable looking for the Android
/// project's `local.properties`.
fn sdk_from_local_properties() -> Option<PathBuf> {
    let mut starts = vec![];
    if let Ok(cwd) = std::env::current_dir() {
        starts.push(cwd);
    }
    if let Ok(exe) = std::env::current_exe() {
        starts.push(exe);
    }
    for start in starts {
        for dir in start.ancestors() {
            let f = dir.join("local.properties");
            if let Ok(text) = std::fs::read_to_string(&f) {
                for line in text.lines() {
                    if let Some(v) = line.trim().strip_prefix("sdk.dir=") {
                        return Some(PathBuf::from(unescape_properties(v)));
                    }
                }
            }
        }
    }
    None
}

fn unescape_properties(v: &str) -> String {
    let mut out = String::new();
    let mut chars = v.chars();
    while let Some(c) = chars.next() {
        if c == '\\' {
            if let Some(n) = chars.next() {
                out.push(n);
            }
        } else {
            out.push(c);
        }
    }
    out
}

/// Finds the debug APK built by Gradle, if any.
pub fn default_apk() -> Option<PathBuf> {
    project_root().map(|r| r.join("app/build/outputs/apk/debug/app-debug.apk")).filter(|p| p.exists())
}

/// The Android project root (directory containing `settings.gradle.kts`).
pub fn project_root() -> Option<PathBuf> {
    let mut starts = vec![];
    if let Ok(cwd) = std::env::current_dir() {
        starts.push(cwd);
    }
    if let Ok(exe) = std::env::current_exe() {
        starts.push(exe);
    }
    starts.into_iter().find_map(|s| {
        s.ancestors()
            .find(|d| d.join("settings.gradle.kts").exists() && d.join("app").is_dir())
            .map(Path::to_path_buf)
    })
}

/// Quotes a string for a POSIX shell.
pub fn sh_quote(s: &str) -> String {
    format!("'{}'", s.replace('\'', "'\\''"))
}

/// Joins a library-relative directory and a name.
pub fn join_rel(dir: &str, name: &str) -> String {
    if dir.is_empty() { name.to_string() } else { format!("{dir}/{name}") }
}

pub fn parent_rel(rel: &str) -> String {
    match rel.rfind('/') {
        Some(i) => rel[..i].to_string(),
        None => String::new(),
    }
}

/// Rejects names that would escape the library or are otherwise unusable.
pub fn validate_name(name: &str) -> Result<()> {
    if name.is_empty() || name == "." || name == ".." || name.contains('/') || name.contains('\0') {
        return Err(format!("Invalid name: {name:?}"));
    }
    Ok(())
}

/// A library path of something in the library (not the root): every part a valid name.
pub fn check_rel(rel: &str) -> Result<()> {
    if rel.is_empty() {
        return Err("The library itself can't be moved".into());
    }
    rel.split('/').try_for_each(validate_name)
}

fn library_path(rel: &str) -> String {
    if rel.is_empty() { LIBRARY.to_string() } else { format!("{LIBRARY}/{rel}") }
}

pub struct Adb {
    pub path: PathBuf,
    pub serial: Option<String>,
}

impl Adb {
    pub fn new(serial: Option<String>) -> Self {
        Self { path: find_adb(), serial }
    }

    fn cmd(&self) -> Command {
        let mut c = Command::new(&self.path);
        #[cfg(windows)]
        c.creation_flags(CREATE_NO_WINDOW);
        if let Some(s) = &self.serial {
            c.arg("-s").arg(s);
        }
        c
    }

    /// Runs adb with `args`, returning stdout on success.
    fn run(&self, args: &[&str]) -> Result<String> {
        let out = self
            .cmd()
            .args(args)
            .stdin(Stdio::null())
            .output()
            .map_err(|e| format!("Could not run adb ({}): {e}", self.path.display()))?;
        let stdout = String::from_utf8_lossy(&out.stdout).to_string();
        let stderr = String::from_utf8_lossy(&out.stderr).to_string();
        if !out.status.success() {
            let msg = if stderr.trim().is_empty() { stdout.trim().to_string() } else { stderr.trim().to_string() };
            return Err(msg);
        }
        Ok(stdout)
    }

    /// Runs a shell script on the device, in the app's folder. Fails with a clear message if
    /// the folder isn't there: the app isn't installed, or hasn't been opened since installing.
    fn run_sh(&self, script: &str) -> Result<String> {
        let line = format!("sh -c {} ; echo \"__EXIT=$?\"", sh_quote(&app_script(script)));
        let out = self.run(&["shell", &line])?;
        let (body, code) = split_exit(&out);
        if code != 0 {
            let msg = body.trim();
            if code == NO_APP_EXIT && msg.contains(NO_APP) {
                return Err(no_app_message(msg));
            }
            return Err(if msg.is_empty() { format!("Command failed (exit {code})") } else { msg.to_string() });
        }
        Ok(body)
    }

    pub fn devices(&self) -> Result<Vec<Device>> {
        let out = Adb { path: self.path.clone(), serial: None }.run(&["devices", "-l"])?;
        Ok(parse_devices(&out))
    }

    pub fn install(&self, apk: &Path) -> Result<String> {
        let apk = apk.to_string_lossy();
        let out = self.run(&["install", "-r", &apk])?;
        if out.contains("Success") { Ok("Installed".into()) } else { Err(out.trim().to_string()) }
    }

    pub fn installed_version(&self) -> Result<Option<String>> {
        // `|| true`: grep exits 1 when the app isn't installed, which adb passes back as failure.
        let out = self.run(&["shell", &format!("dumpsys package {PACKAGE} | grep versionName || true")])?;
        Ok(out.lines().find_map(|l| l.trim().strip_prefix("versionName=").map(str::to_string)))
    }

    pub fn launch(&self) -> Result<()> {
        self.run(&["shell", &format!("am start -n {PACKAGE}/.MainActivity")]).map(|_| ())
    }

    pub fn force_stop(&self) -> Result<()> {
        self.run(&["shell", &format!("am force-stop {PACKAGE}")]).map(|_| ())
    }

    pub fn list(&self, rel: &str) -> Result<Vec<RemoteEntry>> {
        let dir = library_path(rel);
        // One line per entry: type|size|mtime|name. Hidden files (dot-prefixed) are skipped,
        // matching what the app shows.
        let script = format!(
            "mkdir -p {d} && cd {d} && for f in * ; do [ -e \"$f\" ] || continue; \
             if [ -d \"$f\" ]; then t=d; else t=f; fi; \
             printf '%s|%s|%s|%s\\n' \"$t\" \"$(stat -c %s \"$f\")\" \"$(stat -c %Y \"$f\")\" \"$f\"; done; \
             echo __TYPES__; cat {types} 2>/dev/null; true",
            d = sh_quote(&dir),
            types = TYPES_FILE
        );
        Ok(parse_listing(&self.run_sh(&script)?))
    }

    /// Reads a small text file in library folder `dir`; `None` if there's no such file.
    pub fn read_text(&self, dir: &str, name: &str) -> Result<Option<String>> {
        validate_name(name)?;
        let path = sh_quote(&library_path(&join_rel(dir, name)));
        let out = self.run_sh(&format!("if [ -f {path} ]; then echo __FILE__; cat {path}; fi; true"))?;
        Ok(out.split_once("__FILE__").map(|(_, t)| t.trim_start_matches('\r').strip_prefix('\n').unwrap_or(t).to_string()))
    }

    /// Writes a small text file in library folder `dir`, replacing it in one step (temp file, then rename).
    pub fn write_text(&self, dir: &str, name: &str, text: &str) -> Result<()> {
        validate_name(name)?;
        let path = library_path(&join_rel(dir, name));
        let tmp = format!("{}/.{name}.tmp", library_path(dir));
        self.run_sh(&format!(
            "printf '%s' {text} > {tmp} && mv {tmp} {path}",
            text = sh_quote(text),
            tmp = sh_quote(&tmp),
            path = sh_quote(&path)
        ))
        .map(|_| ())
    }

    /// Writes a file in the app's folder, beside the library (not in it).
    pub fn write_app_file(&self, name: &str, text: &str) -> Result<()> {
        validate_name(name)?;
        let path = format!("{APP_DIR}/{name}");
        let tmp = format!("{APP_DIR}/.{name}.tmp");
        self.run_sh(&format!(
            "printf '%s' {text} > {tmp} && mv {tmp} {path}",
            text = sh_quote(text),
            tmp = sh_quote(&tmp),
            path = sh_quote(&path)
        ))
        .map(|_| ())
    }

    /// Every folder in the library (library paths).
    pub fn folders(&self) -> Result<Vec<String>> {
        let out = self.run_sh(&format!("cd {} && find . -type d", sh_quote(LIBRARY)))?;
        Ok(crate::library::folders_from(out.lines().map(|l| (l.trim_end_matches('\r').to_string(), true))))
    }

    /// Library paths of every file marked as a rigging topo.
    pub fn find_topos(&self) -> Result<Vec<String>> {
        let script = format!(
            "cd {} && find . -name {TYPES_FILE} -exec grep -H \"^topo$(printf '\\t')\" {{}} + ; true",
            sh_quote(LIBRARY)
        );
        Ok(crate::sidecar::parse_topo_grep(&self.run_sh(&script)?))
    }

    pub fn make_dir(&self, parent: &str, name: &str) -> Result<()> {
        validate_name(name)?;
        self.run_sh(&format!("mkdir -p {}", sh_quote(&library_path(&join_rel(parent, name))))).map(|_| ())
    }

    /// Moves or renames a file or folder (library paths), refusing if something already has the new path.
    pub fn move_entry(&self, from: &str, to: &str) -> Result<()> {
        check_rel(from)?;
        check_rel(to)?;
        let src = library_path(from);
        let dst = library_path(to);
        self.run_sh(&format!(
            "[ -e {d} ] && {{ echo 'Something with that name already exists'; exit 1; }}; mv {s} {d}",
            s = sh_quote(&src),
            d = sh_quote(&dst)
        ))
        .map(|_| ())
    }

    /// Removes a file or folder and everything in it.
    pub fn remove(&self, parent: &str, name: &str) -> Result<()> {
        validate_name(name)?;
        self.run_sh(&format!("rm -rf {}", sh_quote(&library_path(&join_rel(parent, name))))).map(|_| ())
    }

    /// Copies local files or folders into library folder `dest`.
    pub fn upload(&self, locals: &[PathBuf], dest: &str, log: &mut dyn FnMut(String)) -> Result<usize> {
        // Pushed to adb's temp folder first and copied in from the shell: on some Android
        // versions (12 at least) adb can push a file into the app's folder but not create
        // subfolders there ("secure_mkdirs failed"), while the shell's mkdir and cp can.
        let dest_dir = library_path(dest);
        self.run_sh(&format!("mkdir -p {}", sh_quote(&dest_dir)))?;
        self.run(&["shell", &format!("rm -rf {TMP} && mkdir -p {TMP}")])?;
        let result = (|| {
            let mut count = 0;
            for local in locals {
                let name = local
                    .file_name()
                    .map(|n| n.to_string_lossy().to_string())
                    .ok_or_else(|| format!("Bad path {}", local.display()))?;
                validate_name(&name)?;
                log(format!("Uploading {name}…"));
                self.run(&["push", &local.to_string_lossy(), &format!("{TMP}/")])?;
                count += 1;
            }
            self.run_sh(&format!("cp -r {TMP}/. {}/", sh_quote(&dest_dir)))?;
            Ok(count)
        })();
        let _ = self.run(&["shell", &format!("rm -rf {TMP}")]);
        result
    }

    /// Downloads entries (files or folders) from library folder `parent` into local `dest`.
    pub fn download(&self, parent: &str, names: &[String], dest: &Path) -> Result<usize> {
        for n in names {
            validate_name(n)?;
        }
        let quoted: Vec<String> = names.iter().map(|n| sh_quote(n)).collect();
        let script = format!("cd {} && tar -cf - {}", sh_quote(&library_path(parent)), quoted.join(" "));
        let line = format!("sh -c {}", sh_quote(&app_script(&script)));
        let mut child = self
            .cmd()
            .args(["exec-out", &line])
            .stdin(Stdio::null())
            .stdout(Stdio::piped())
            .stderr(Stdio::piped())
            .spawn()
            .map_err(|e| format!("Could not run adb: {e}"))?;
        let stdout = child.stdout.take().ok_or("No output from adb")?;
        // Drain stderr on its own thread so a chatty adb can't fill the pipe and stall.
        let stderr = child.stderr.take();
        let err_reader = std::thread::spawn(move || {
            let mut s = String::new();
            if let Some(mut e) = stderr {
                let _ = e.read_to_string(&mut s);
            }
            s
        });
        let mut archive = tar::Archive::new(stdout);
        let mut count = 0;
        for entry in archive.entries().map_err(|e| format!("Download failed: {e}"))? {
            let mut entry = entry.map_err(|e| format!("Download failed: {e}"))?;
            // unpack_in refuses paths that would escape `dest`.
            if entry.unpack_in(dest).map_err(|e| format!("Could not save file: {e}"))? && entry.header().entry_type().is_file() {
                count += 1;
            }
        }
        // tar pads the archive after its end marker; read the rest so adb never blocks writing it.
        let _ = std::io::copy(&mut archive.into_inner(), &mut std::io::sink());
        let err = err_reader.join().unwrap_or_default();
        let status = child.wait().map_err(|e| e.to_string())?;
        if !status.success() || (count == 0 && !err.trim().is_empty()) {
            return Err(if err.trim().is_empty() { "Download failed".into() } else { err.trim().to_string() });
        }
        Ok(count)
    }
}

impl crate::library::Library for Adb {
    fn list(&self, rel: &str) -> Result<Vec<RemoteEntry>> {
        Adb::list(self, rel)
    }
    fn read_text(&self, dir: &str, name: &str) -> Result<Option<String>> {
        Adb::read_text(self, dir, name)
    }
    fn write_text(&self, dir: &str, name: &str, text: &str) -> Result<()> {
        Adb::write_text(self, dir, name, text)
    }
    fn find_topos(&self) -> Result<Vec<String>> {
        Adb::find_topos(self)
    }
    fn make_dir(&self, parent: &str, name: &str) -> Result<()> {
        Adb::make_dir(self, parent, name)
    }
    fn move_entry(&self, from: &str, to: &str) -> Result<()> {
        Adb::move_entry(self, from, to)
    }
    fn folders(&self) -> Result<Vec<String>> {
        Adb::folders(self)
    }
    fn remove(&self, parent: &str, name: &str) -> Result<()> {
        Adb::remove(self, parent, name)
    }
    fn upload(&self, locals: &[PathBuf], dest: &str, log: &mut dyn FnMut(String)) -> Result<usize> {
        Adb::upload(self, locals, dest, log)
    }
    fn download(&self, parent: &str, names: &[String], dest: &Path) -> Result<usize> {
        Adb::download(self, parent, names, dest)
    }
}

/// Printed, with exit code [NO_APP_EXIT], when the app's folder is missing.
const NO_APP: &str = "__NO_APP__";
const NO_APP_EXIT: i32 = 97;

/// `script`, run only if the app's folder exists. Without that check, `mkdir -p` would create
/// the folder for an app that isn't installed, and Android would then refuse to give it to the app.
/// When it's missing, the Android API level is printed too (see [no_app_message]).
fn app_script(script: &str) -> String {
    format!("[ -d {APP_DIR} ] || {{ echo {NO_APP} $(getprop ro.build.version.sdk); exit {NO_APP_EXIT}; }}; {script}")
}

/// Why the app's folder can't be reached, from the `__NO_APP__ <API level>` line.
fn no_app_message(out: &str) -> String {
    let api = out.split(NO_APP).nth(1).and_then(|r| r.split_whitespace().next()).and_then(|v| v.parse::<u32>().ok());
    if api == Some(30) {
        // Android 11's adb shell isn't allowed into Android/data at all (12 gave it access back).
        "This phone runs Android 11, which doesn't let adb reach apps' folders, so the manager can't \
         manage the library here. Android 10 and earlier, and Android 12 and later, work."
            .into()
    } else {
        "The caving app's folder isn't on this phone. Install the app and open it once.".into()
    }
}

fn split_exit(out: &str) -> (String, i32) {
    match out.rfind("__EXIT=") {
        Some(i) => {
            let code = out[i + 7..].trim().parse().unwrap_or(1);
            (out[..i].to_string(), code)
        }
        None => (out.to_string(), 0),
    }
}

pub fn parse_devices(out: &str) -> Vec<Device> {
    out.lines()
        .skip_while(|l| !l.starts_with("List of devices"))
        .skip(1)
        .filter_map(|l| {
            let mut parts = l.split_whitespace();
            let serial = parts.next()?.to_string();
            let mut state = parts.next()?.to_string();
            // Linux without udev rules: "no permissions (missing udev rules? ...); see [...]".
            if state == "no" {
                state = "no permissions".into();
                for p in parts.by_ref() {
                    if p.ends_with(']') {
                        break;
                    }
                }
            }
            let model = parts
                .find_map(|p| p.strip_prefix("model:"))
                .map(|m| m.replace('_', " "))
                .unwrap_or_default();
            Some(Device { serial, state, model })
        })
        .collect()
}

/// Parses a `.doctypes` file: `type<TAB>name` per line, unknown types ignored.
pub fn parse_types(out: &str) -> Vec<(String, String)> {
    out.lines()
        .filter_map(|l| {
            let (t, n) = l.split_once('\t')?;
            (DOC_TYPES.contains(&t) && !n.is_empty()).then(|| (n.to_string(), t.to_string()))
        })
        .collect()
}

pub fn parse_listing(out: &str) -> Vec<RemoteEntry> {
    // adb may hand back "\r\n" line endings, so split on lines rather than on "\n".
    let mut lines = out.lines();
    let files: Vec<&str> = lines.by_ref().take_while(|l| l.trim() != "__TYPES__").collect();
    let types = parse_types(&lines.collect::<Vec<_>>().join("\n"));
    let mut entries: Vec<RemoteEntry> = files
        .into_iter()
        .filter_map(|l| {
            let mut p = l.splitn(4, '|');
            let kind = p.next()?;
            let size = p.next()?.trim().parse().ok()?;
            let modified = p.next()?.trim().parse().ok()?;
            let name = p.next()?.to_string();
            if name.starts_with('.') {
                return None;
            }
            let is_dir = kind == "d";
            let doc_type = if is_dir { None } else { types.iter().find(|(n, _)| *n == name).map(|(_, t)| t.clone()) };
            Some(RemoteEntry { name, is_dir, size, modified, doc_type })
        })
        .collect();
    crate::library::sort_entries(&mut entries);
    entries
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::library::Library;

    #[test]
    fn quoting() {
        assert_eq!(sh_quote("a b"), "'a b'");
        assert_eq!(sh_quote("it's"), "'it'\\''s'");
    }

    #[test]
    fn devices() {
        let out = "List of devices attached\nABC123XYZ            device product:dm1qxeea model:SM_S911B device:dm1q transport_id:1\n127.0.0.1:5037         offline transport_id:2\n\n";
        let d = parse_devices(out);
        assert_eq!(d.len(), 2);
        assert_eq!(d[0], Device { serial: "ABC123XYZ".into(), state: "device".into(), model: "SM S911B".into() });
        assert_eq!(d[1].state, "offline");
        let out = "List of devices attached\nABC123XYZ            no permissions (missing udev rules? user is in the plugdev group); see [http://developer.android.com/tools/device.html] usb:1-2 transport_id:3\n";
        assert_eq!(parse_devices(out)[0].state, "no permissions");
    }

    #[test]
    fn listing() {
        let out = "f|10|100|b.pdf\nd|4096|200|Ease Gill Caverns\nf|5|1|.hidden\nf|1|2|A|pipe.md\n";
        let e = parse_listing(out);
        assert_eq!(e.iter().map(|x| x.name.as_str()).collect::<Vec<_>>(), ["Ease Gill Caverns", "A|pipe.md", "b.pdf"]);
        assert!(e[0].is_dir);
    }

    #[test]
    fn listing_with_types() {
        let out = "f|10|100|b.pdf\r\nf|5|1|c.png\r\n__TYPES__\r\nsurvey\tb.pdf\r\nbogus\tc.png\r\n";
        let e = parse_listing(out);
        assert_eq!(e[0].doc_type.as_deref(), Some("survey"));
        assert_eq!(e[1].doc_type, None);
        assert_eq!(parse_types("topo\ta\tb.pdf\n"), [("a\tb.pdf".to_string(), "topo".to_string())]);
    }

    #[test]
    fn exit_codes() {
        assert_eq!(split_exit("hello\n__EXIT=0\n"), ("hello\n".into(), 0));
        assert_eq!(split_exit("boom\n__EXIT=2\n").1, 2);
    }

    #[test]
    fn names_and_paths() {
        assert!(validate_name("..").is_err());
        assert!(validate_name("a/b").is_err());
        assert!(validate_name("Sheet 1.pdf").is_ok());
        assert_eq!(join_rel("", "x"), "x");
        assert_eq!(join_rel("a", "x"), "a/x");
        assert_eq!(parent_rel("a/b/c"), "a/b");
        assert_eq!(parent_rel("a"), "");
        assert_eq!(library_path(""), "/sdcard/Android/data/com.caving.app/files/library");
        assert_eq!(library_path("a b"), "/sdcard/Android/data/com.caving.app/files/library/a b");
        assert!(app_script("ls").ends_with("; ls"));
        assert!(no_app_message("__NO_APP__ 30\n").contains("Android 11"));
        assert!(no_app_message("__NO_APP__ 34\n").contains("open it once"));
        assert!(no_app_message("__NO_APP__\n").contains("open it once"));
        assert_eq!(unescape_properties("C\\:/Users/x"), "C:/Users/x");
    }

    /// Round trip against a real phone. Run with: cargo test -- --ignored
    #[test]
    #[ignore]
    fn device_round_trip() {
        let adb = Adb::new(None);
        let serial = adb.devices().unwrap().into_iter().find(|d| d.state == "device").expect("no phone").serial;
        let adb = Adb::new(Some(serial));
        let dir = "__manager_test";
        let _ = adb.delete("", dir);
        adb.make_dir("", dir).unwrap();

        let local = std::env::temp_dir().join("caving_mgr_test");
        let _ = std::fs::remove_dir_all(&local);
        std::fs::create_dir_all(local.join("sub folder")).unwrap();
        std::fs::write(local.join("it's a note.md"), "hello").unwrap();
        std::fs::write(local.join("sub folder").join("x.txt"), "nested").unwrap();
        let n = adb.upload(&[local.join("it's a note.md"), local.join("sub folder")], dir, &mut |_| {}).unwrap();
        assert_eq!(n, 2);

        let names: Vec<String> = adb.list(dir).unwrap().into_iter().map(|e| e.name).collect();
        assert_eq!(names, ["sub folder", "it's a note.md"]);

        adb.set_types(dir, &["it's a note.md".into()], Some("topo")).unwrap();
        adb.rename(dir, "it's a note.md", "renamed.md").unwrap();
        let listed = adb.list(dir).unwrap();
        assert_eq!(listed.iter().find(|e| e.name == "renamed.md").unwrap().doc_type.as_deref(), Some("topo"));
        adb.set_types(dir, &["renamed.md".into()], None).unwrap();
        assert!(adb.read_types(dir).unwrap().is_empty());
        adb.set_types(dir, &["renamed.md".into()], Some("survey")).unwrap();
        assert!(adb.rename(dir, "renamed.md", "sub folder").is_err(), "rename onto existing must fail");

        let out = std::env::temp_dir().join("caving_mgr_out");
        let _ = std::fs::remove_dir_all(&out);
        std::fs::create_dir_all(&out).unwrap();
        let got = adb.download(dir, &["renamed.md".into(), "sub folder".into()], &out).unwrap();
        assert_eq!(got, 2);
        assert_eq!(std::fs::read_to_string(out.join("renamed.md")).unwrap(), "hello");
        assert_eq!(std::fs::read_to_string(out.join("sub folder").join("x.txt")).unwrap(), "nested");

        adb.move_to(dir, "renamed.md", &format!("{dir}/sub folder")).unwrap();
        let moved = adb.list(&format!("{dir}/sub folder")).unwrap();
        assert_eq!(moved.iter().find(|e| e.name == "renamed.md").unwrap().doc_type.as_deref(), Some("survey"));
        assert!(adb.folders().unwrap().contains(&format!("{dir}/sub folder")));
        assert!(adb.move_to("", dir, &format!("{dir}/sub folder")).is_err());

        adb.delete("", dir).unwrap();
        assert!(!adb.list("").unwrap().iter().any(|e| e.name == dir));
    }
}
