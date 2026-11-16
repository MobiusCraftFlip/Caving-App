//! Thin wrapper around the `adb` command-line tool.
//!
//! The caving app keeps its library in private app storage (`files/library`). A debug build
//! is "debuggable", so `adb shell run-as <package>` can read and write it without root.
//! Uploads are pushed to a world-readable temp dir first and then copied in with `run-as`.

use std::io::Read;
use std::path::{Path, PathBuf};
use std::process::{Command, Stdio};

pub const PACKAGE: &str = "com.caving.app";
pub const LIBRARY: &str = "files/library";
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
}

pub type Result<T> = std::result::Result<T, String>;

/// Locates adb: $ADB, the SDK named in the project's local.properties, $ANDROID_HOME, then PATH.
pub fn find_adb() -> PathBuf {
    let exe = if cfg!(windows) { "adb.exe" } else { "adb" };
    if let Ok(p) = std::env::var("ADB") {
        return PathBuf::from(p);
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
    for sdk in candidates {
        let p = sdk.join("platform-tools").join(exe);
        if p.exists() {
            return p;
        }
    }
    PathBuf::from(exe)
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

    /// Runs a shell script on the device as the caving app (inside its private storage).
    fn run_as(&self, script: &str) -> Result<String> {
        // `adb shell` hands its arguments to the device shell as one command line, so the
        // script is quoted once for that shell; run-as then passes it straight to `sh -c`.
        let line = format!("run-as {PACKAGE} sh -c {} ; echo \"__EXIT=$?\"", sh_quote(script));
        let out = self.run(&["shell", &line])?;
        let (body, code) = split_exit(&out);
        if code != 0 {
            let msg = body.trim();
            if msg.contains("not debuggable") {
                return Err("The installed caving app is not a debug build, so its files can't be managed.".into());
            }
            if msg.contains("unknown package") {
                return Err("The caving app is not installed on this phone.".into());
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
             printf '%s|%s|%s|%s\\n' \"$t\" \"$(stat -c %s \"$f\")\" \"$(stat -c %Y \"$f\")\" \"$f\"; done",
            d = sh_quote(&dir)
        );
        Ok(parse_listing(&self.run_as(&script)?))
    }

    pub fn make_dir(&self, parent: &str, name: &str) -> Result<()> {
        validate_name(name)?;
        self.run_as(&format!("mkdir -p {}", sh_quote(&library_path(&join_rel(parent, name))))).map(|_| ())
    }

    pub fn rename(&self, parent: &str, from: &str, to: &str) -> Result<()> {
        validate_name(from)?;
        validate_name(to)?;
        let src = library_path(&join_rel(parent, from));
        let dst = library_path(&join_rel(parent, to));
        self.run_as(&format!(
            "[ -e {d} ] && {{ echo 'Something with that name already exists'; exit 1; }}; mv {s} {d}",
            s = sh_quote(&src),
            d = sh_quote(&dst)
        ))
        .map(|_| ())
    }

    pub fn delete(&self, parent: &str, name: &str) -> Result<()> {
        validate_name(name)?;
        self.run_as(&format!("rm -rf {}", sh_quote(&library_path(&join_rel(parent, name))))).map(|_| ())
    }

    /// Copies local files or folders into library folder `dest`.
    pub fn upload(&self, locals: &[PathBuf], dest: &str, log: &mut dyn FnMut(String)) -> Result<usize> {
        self.run(&["shell", &format!("rm -rf {TMP} && mkdir -p {TMP}")])?;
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
        // Make the pushed files readable by the app user, then copy them into the library.
        self.run(&["shell", &format!("chmod -R a+rX {TMP}")])?;
        let dest_dir = library_path(dest);
        let result = self.run_as(&format!(
            "mkdir -p {d} && cp -r {tmp}/. {d}/",
            d = sh_quote(&dest_dir),
            tmp = TMP
        ));
        let _ = self.run(&["shell", &format!("rm -rf {TMP}")]);
        result.map(|_| count)
    }

    /// Downloads entries (files or folders) from library folder `parent` into local `dest`.
    pub fn download(&self, parent: &str, names: &[String], dest: &Path) -> Result<usize> {
        for n in names {
            validate_name(n)?;
        }
        let quoted: Vec<String> = names.iter().map(|n| sh_quote(n)).collect();
        let script = format!("cd {} && tar -cf - {}", sh_quote(&library_path(parent)), quoted.join(" "));
        let line = format!("run-as {PACKAGE} sh -c {}", sh_quote(&script));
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
            let state = parts.next()?.to_string();
            let model = parts
                .find_map(|p| p.strip_prefix("model:"))
                .map(|m| m.replace('_', " "))
                .unwrap_or_default();
            Some(Device { serial, state, model })
        })
        .collect()
}

pub fn parse_listing(out: &str) -> Vec<RemoteEntry> {
    let mut entries: Vec<RemoteEntry> = out
        .lines()
        .filter_map(|l| {
            let mut p = l.splitn(4, '|');
            let kind = p.next()?;
            let size = p.next()?.trim().parse().ok()?;
            let modified = p.next()?.trim().parse().ok()?;
            let name = p.next()?.to_string();
            if name.starts_with('.') {
                return None;
            }
            Some(RemoteEntry { name, is_dir: kind == "d", size, modified })
        })
        .collect();
    entries.sort_by(|a, b| b.is_dir.cmp(&a.is_dir).then_with(|| a.name.to_lowercase().cmp(&b.name.to_lowercase())));
    entries
}

#[cfg(test)]
mod tests {
    use super::*;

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
    }

    #[test]
    fn listing() {
        let out = "f|10|100|b.pdf\nd|4096|200|Ease Gill Caverns\nf|5|1|.hidden\nf|1|2|A|pipe.md\n";
        let e = parse_listing(out);
        assert_eq!(e.iter().map(|x| x.name.as_str()).collect::<Vec<_>>(), ["Ease Gill Caverns", "A|pipe.md", "b.pdf"]);
        assert!(e[0].is_dir);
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
        assert_eq!(library_path(""), "files/library");
        assert_eq!(unescape_properties("D\\:/Users/x"), "D:/Users/x");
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

        adb.rename(dir, "it's a note.md", "renamed.md").unwrap();
        assert!(adb.rename(dir, "renamed.md", "sub folder").is_err(), "rename onto existing must fail");

        let out = std::env::temp_dir().join("caving_mgr_out");
        let _ = std::fs::remove_dir_all(&out);
        std::fs::create_dir_all(&out).unwrap();
        let got = adb.download(dir, &["renamed.md".into(), "sub folder".into()], &out).unwrap();
        assert_eq!(got, 2);
        assert_eq!(std::fs::read_to_string(out.join("renamed.md")).unwrap(), "hello");
        assert_eq!(std::fs::read_to_string(out.join("sub folder").join("x.txt")).unwrap(), "nested");

        adb.delete("", dir).unwrap();
        assert!(!adb.list("").unwrap().iter().any(|e| e.name == dir));
    }
}
