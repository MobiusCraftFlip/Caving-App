//! The cloud library: the same tree of files as the phone's library, kept in an S3 bucket under
//! the configured prefix. Phones sync with it; the manager works on it directly.
//!
//! S3 has no folders, only keys. A folder is shown when any key lies under it; an empty folder is
//! kept as a zero-byte marker object whose key ends in '/' (what most S3 tools do).

use crate::adb::{check_rel, join_rel, parse_types, validate_name, RemoteEntry, TYPES_FILE};
use crate::library::{sort_entries, Library, Result};
use crate::s3::{Client, Config};
use std::path::{Path, PathBuf};

/// The root of the cloud library in library paths: `@cloud/Caves/ExamplePot.jpg`. Everything else is on the phone.
pub const ROOT: &str = "@cloud";

/// Splits a library path into (in the cloud?, path within that library).
pub fn split(path: &str) -> (bool, &str) {
    if path == ROOT {
        (true, "")
    } else if let Some(rest) = path.strip_prefix("@cloud/") {
        (true, rest)
    } else {
        (false, path)
    }
}

/// The settings file sent to the app, in its folder beside the library (`Adb::write_app_file`).
/// The app moves it into its private storage and deletes it the next time it reads its settings.
pub const PHONE_SETTINGS: &str = "cloud.json";

pub fn is_cloud(path: &str) -> bool {
    split(path).0
}

/// The library path for `rel` in the cloud or on the phone.
pub fn join_root(cloud: bool, rel: &str) -> String {
    match (cloud, rel.is_empty()) {
        (false, _) => rel.to_string(),
        (true, true) => ROOT.to_string(),
        (true, false) => format!("{ROOT}/{rel}"),
    }
}

// ---------- Settings ----------

fn config_file() -> Option<PathBuf> {
    let dir = if cfg!(windows) {
        std::env::var_os("APPDATA").map(|d| PathBuf::from(d).join("CavingManager"))
    } else {
        std::env::var_os("XDG_CONFIG_HOME")
            .map(PathBuf::from)
            .filter(|p| p.is_absolute())
            .or_else(|| std::env::var_os("HOME").map(|h| PathBuf::from(h).join(".config")))
            .map(|d| d.join("caving-manager"))
    };
    dir.map(|d| d.join("cloud.json"))
}

pub fn load_config() -> Config {
    config_file()
        .and_then(|f| std::fs::read_to_string(f).ok())
        .and_then(|t| serde_json::from_str(&t).ok())
        .unwrap_or_default()
}

/// Saves the settings, readable only by this user (they hold the secret key).
pub fn save_config(cfg: &Config) -> Result<()> {
    let file = config_file().ok_or("Couldn't find a folder for settings")?;
    if let Some(d) = file.parent() {
        std::fs::create_dir_all(d).map_err(|e| e.to_string())?;
    }
    let text = serde_json::to_string_pretty(cfg).map_err(|e| e.to_string())?;
    let tmp = file.with_extension("tmp");
    {
        use std::io::Write;
        let mut opts = std::fs::OpenOptions::new();
        opts.write(true).create(true).truncate(true);
        #[cfg(unix)]
        {
            use std::os::unix::fs::OpenOptionsExt;
            opts.mode(0o600);
        }
        let mut f = opts.open(&tmp).map_err(|e| format!("Couldn't save the cloud settings: {e}"))?;
        f.write_all(text.as_bytes()).map_err(|e| e.to_string())?;
    }
    std::fs::rename(&tmp, &file).map_err(|e| format!("Couldn't save the cloud settings: {e}"))
}

// ---------- The library ----------

pub struct CloudLibrary {
    s3: Client,
    prefix: String,
}

impl CloudLibrary {
    pub fn new(cfg: &Config) -> Result<Self> {
        if !cfg.is_complete() {
            return Err("The cloud library isn't set up yet: fill in Cloud settings".into());
        }
        Ok(Self { s3: Client::new(cfg)?, prefix: cfg.key_prefix() })
    }

    fn key(&self, rel: &str) -> String {
        format!("{}{rel}", self.prefix)
    }

    /// The key prefix of a folder ("" for the root of a whole-bucket library).
    fn dir_prefix(&self, rel: &str) -> String {
        if rel.is_empty() { self.prefix.clone() } else { format!("{}{rel}/", self.prefix) }
    }

    /// Checks the settings work: lists the library's root.
    pub fn test(&self) -> Result<usize> {
        Ok(self.list("")?.len())
    }

    fn exists(&self, rel: &str) -> Result<bool> {
        if self.s3.head(&self.key(rel))?.is_some() {
            return Ok(true);
        }
        let l = self.s3.list(&self.dir_prefix(rel), Some("/"))?;
        Ok(!l.objects.is_empty() || !l.prefixes.is_empty())
    }

    fn upload_one(&self, local: &Path, rel: &str, log: &mut dyn FnMut(String)) -> Result<()> {
        if local.is_dir() {
            self.s3.put_bytes(&format!("{}/", self.key(rel)), Vec::new())?;
            let mut children: Vec<_> = std::fs::read_dir(local).map_err(|e| format!("Couldn't read {}: {e}", local.display()))?.collect();
            children.sort_by_key(|e| e.as_ref().map(|e| e.file_name()).ok());
            for c in children {
                let c = c.map_err(|e| e.to_string())?;
                let name = c.file_name().to_string_lossy().to_string();
                validate_name(&name)?;
                self.upload_one(&c.path(), &join_rel(rel, &name), log)?;
            }
            Ok(())
        } else {
            log(format!("Uploading {rel}…"));
            self.s3.put_file(&self.key(rel), local).map(|_| ())
        }
    }
}

/// A key's path below `prefix`, refusing anything that could escape a download folder.
fn safe_rest<'a>(key: &'a str, prefix: &str) -> Option<&'a str> {
    let rest = key.strip_prefix(prefix)?;
    let ok = rest.split('/').all(|c| c != ".." && c != "." && !c.contains('\\')) && !rest.starts_with('/');
    ok.then_some(rest)
}

impl Library for CloudLibrary {
    fn list(&self, rel: &str) -> Result<Vec<RemoteEntry>> {
        let p = self.dir_prefix(rel);
        let listing = self.s3.list(&p, Some("/"))?;
        let mut types = Vec::new();
        let mut entries = Vec::new();
        for o in &listing.objects {
            let Some(name) = o.key.strip_prefix(&p) else { continue };
            if name == TYPES_FILE {
                types = parse_types(&self.s3.get_text(&o.key)?.unwrap_or_default());
            }
            if name.is_empty() || name.contains('/') || name.starts_with('.') {
                continue;
            }
            entries.push(RemoteEntry { name: name.to_string(), is_dir: false, size: o.size, modified: o.modified, doc_type: None });
        }
        for d in &listing.prefixes {
            let Some(name) = d.strip_prefix(&p).map(|n| n.trim_end_matches('/')) else { continue };
            if name.is_empty() || name.starts_with('.') {
                continue;
            }
            entries.push(RemoteEntry { name: name.to_string(), is_dir: true, size: 0, modified: 0, doc_type: None });
        }
        for e in entries.iter_mut().filter(|e| !e.is_dir) {
            e.doc_type = types.iter().find(|(n, _)| *n == e.name).map(|(_, t)| t.clone());
        }
        sort_entries(&mut entries);
        Ok(entries)
    }

    fn read_text(&self, dir: &str, name: &str) -> Result<Option<String>> {
        validate_name(name)?;
        self.s3.get_text(&self.key(&join_rel(dir, name)))
    }

    fn write_text(&self, dir: &str, name: &str, text: &str) -> Result<()> {
        validate_name(name)?;
        self.s3.put_bytes(&self.key(&join_rel(dir, name)), text.as_bytes().to_vec()).map(|_| ())
    }

    fn find_topos(&self) -> Result<Vec<String>> {
        let mut out = Vec::new();
        for o in self.s3.list(&self.prefix, None)?.objects {
            let Some(rel) = o.key.strip_prefix(&self.prefix) else { continue };
            let dir = if rel == TYPES_FILE {
                ""
            } else if let Some(d) = rel.strip_suffix(&format!("/{TYPES_FILE}")) {
                d
            } else {
                continue;
            };
            let text = self.s3.get_text(&o.key)?.unwrap_or_default();
            out.extend(parse_types(&text).into_iter().filter(|(_, t)| t == "topo").map(|(n, _)| join_rel(dir, &n)));
        }
        out.sort();
        Ok(out)
    }

    fn make_dir(&self, parent: &str, name: &str) -> Result<()> {
        validate_name(name)?;
        self.s3.put_bytes(&format!("{}/", self.key(&join_rel(parent, name))), Vec::new()).map(|_| ())
    }

    fn move_entry(&self, src: &str, dst: &str) -> Result<()> {
        check_rel(src)?;
        check_rel(dst)?;
        let from = src.rsplit('/').next().unwrap_or(src);
        if dst == src || dst.starts_with(&format!("{src}/")) {
            return Err(format!("{from} can't be moved into itself"));
        }
        if self.exists(dst)? {
            return Err("Something with that name already exists".into());
        }
        let mut moved = false;
        if self.s3.head(&self.key(src))?.is_some() {
            self.s3.copy(&self.key(src), &self.key(dst))?;
            self.s3.delete(&self.key(src))?;
            moved = true;
        }
        // A folder: every key under it, its marker included.
        let (sp, dp) = (self.dir_prefix(src), self.dir_prefix(dst));
        for o in self.s3.list(&sp, None)?.objects {
            let rest = &o.key[sp.len()..];
            self.s3.copy(&o.key, &format!("{dp}{rest}"))?;
            self.s3.delete(&o.key)?;
            moved = true;
        }
        if moved { Ok(()) } else { Err(format!("{from} wasn't found")) }
    }

    fn folders(&self) -> Result<Vec<String>> {
        let objects = self.s3.list(&self.prefix, None)?.objects;
        Ok(crate::library::folders_from(objects.into_iter().filter_map(|o| {
            let rest = o.key.strip_prefix(&self.prefix)?;
            Some((rest.trim_end_matches('/').to_string(), rest.ends_with('/')))
        })))
    }

    fn remove(&self, parent: &str, name: &str) -> Result<()> {
        validate_name(name)?;
        let rel = join_rel(parent, name);
        self.s3.delete(&self.key(&rel))?;
        for o in self.s3.list(&self.dir_prefix(&rel), None)?.objects {
            self.s3.delete(&o.key)?;
        }
        Ok(())
    }

    fn upload(&self, locals: &[PathBuf], dest: &str, log: &mut dyn FnMut(String)) -> Result<usize> {
        for local in locals {
            let name = local.file_name().map(|n| n.to_string_lossy().to_string()).ok_or_else(|| format!("Bad path {}", local.display()))?;
            validate_name(&name)?;
            self.upload_one(local, &join_rel(dest, &name), log)?;
        }
        Ok(locals.len())
    }

    fn download(&self, parent: &str, names: &[String], dest: &Path) -> Result<usize> {
        let mut count = 0;
        for n in names {
            validate_name(n)?;
            let rel = join_rel(parent, n);
            if self.s3.head(&self.key(&rel))?.is_some() {
                self.s3.get_to_file(&self.key(&rel), &dest.join(n))?;
                count += 1;
                continue;
            }
            let p = self.dir_prefix(&rel);
            let objects = self.s3.list(&p, None)?.objects;
            if objects.is_empty() {
                return Err(format!("{n} wasn't found"));
            }
            let root = dest.join(n);
            std::fs::create_dir_all(&root).map_err(|e| e.to_string())?;
            for o in objects {
                let Some(rest) = safe_rest(&o.key, &p) else { continue };
                if rest.is_empty() {
                    continue;
                }
                let target = root.join(rest);
                if rest.ends_with('/') {
                    std::fs::create_dir_all(&target).map_err(|e| e.to_string())?;
                    continue;
                }
                if let Some(d) = target.parent() {
                    std::fs::create_dir_all(d).map_err(|e| e.to_string())?;
                }
                self.s3.get_to_file(&o.key, &target)?;
                count += 1;
            }
        }
        Ok(count)
    }
}

// ---------- Both libraries ----------

/// The phone's and the cloud's libraries as one: paths under [ROOT] go to the bucket, the rest to
/// the phone. So tabs, sidecars and topo links work the same whichever library a file is in.
pub struct Libraries<'a> {
    pub phone: &'a dyn Library,
    pub cloud: std::result::Result<CloudLibrary, String>,
}

impl Libraries<'_> {
    fn pick(&self, path: &str) -> Result<(&dyn Library, bool)> {
        let (cloud, _) = split(path);
        if cloud {
            match &self.cloud {
                Ok(c) => Ok((c as &dyn Library, true)),
                Err(e) => Err(e.clone()),
            }
        } else {
            Ok((self.phone, false))
        }
    }

    /// Names a phone's library root can't have, so phone paths never look like cloud ones.
    fn check_phone_name(dir: &str, name: &str) -> Result<()> {
        if !is_cloud(dir) && dir.is_empty() && name == ROOT {
            return Err(format!("{ROOT} is reserved for the cloud library"));
        }
        Ok(())
    }

    /// Every folder in the library that holds `dir`, as library paths.
    pub fn folders_near(&self, dir: &str) -> Result<Vec<String>> {
        let (lib, cloud) = self.pick(dir)?;
        Ok(lib.folders()?.into_iter().map(|p| join_root(cloud, &p)).collect())
    }

    /// Every rigging topo in the library that holds `dir`, as library paths.
    pub fn find_topos_near(&self, dir: &str) -> Result<Vec<String>> {
        let (lib, cloud) = self.pick(dir)?;
        Ok(lib.find_topos()?.into_iter().map(|p| join_root(cloud, &p)).collect())
    }
}

impl Library for Libraries<'_> {
    fn list(&self, rel: &str) -> Result<Vec<RemoteEntry>> {
        let mut entries = self.pick(rel)?.0.list(split(rel).1)?;
        if rel.is_empty() {
            entries.retain(|e| e.name != ROOT);
        }
        Ok(entries)
    }
    fn read_text(&self, dir: &str, name: &str) -> Result<Option<String>> {
        self.pick(dir)?.0.read_text(split(dir).1, name)
    }
    fn write_text(&self, dir: &str, name: &str, text: &str) -> Result<()> {
        Self::check_phone_name(dir, name)?;
        self.pick(dir)?.0.write_text(split(dir).1, name, text)
    }
    /// The phone's topos; use [Libraries::find_topos_near] to choose.
    fn find_topos(&self) -> Result<Vec<String>> {
        self.find_topos_near("")
    }
    fn make_dir(&self, parent: &str, name: &str) -> Result<()> {
        Self::check_phone_name(parent, name)?;
        self.pick(parent)?.0.make_dir(split(parent).1, name)
    }
    fn move_entry(&self, from: &str, to: &str) -> Result<()> {
        if is_cloud(from) != is_cloud(to) {
            return Err("Things can't be moved between the phone and the cloud: download them, then upload them".into());
        }
        Self::check_phone_name("", to)?;
        self.pick(from)?.0.move_entry(split(from).1, split(to).1)
    }
    /// The phone's folders; use [Libraries::folders_near] to choose.
    fn folders(&self) -> Result<Vec<String>> {
        self.folders_near("")
    }
    fn remove(&self, parent: &str, name: &str) -> Result<()> {
        self.pick(parent)?.0.remove(split(parent).1, name)
    }
    fn upload(&self, locals: &[PathBuf], dest: &str, log: &mut dyn FnMut(String)) -> Result<usize> {
        for l in locals {
            Self::check_phone_name(dest, &l.file_name().map(|n| n.to_string_lossy().to_string()).unwrap_or_default())?;
        }
        self.pick(dest)?.0.upload(locals, split(dest).1, log)
    }
    fn download(&self, parent: &str, names: &[String], dest: &Path) -> Result<usize> {
        self.pick(parent)?.0.download(split(parent).1, names, dest)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn paths() {
        assert_eq!(split("@cloud"), (true, ""));
        assert_eq!(split("@cloud/Caves/ExamplePot.jpg"), (true, "Caves/ExamplePot.jpg"));
        assert_eq!(split("@cloudy/x"), (false, "@cloudy/x"));
        assert_eq!(split("Caves"), (false, "Caves"));
        assert_eq!(join_root(true, ""), "@cloud");
        assert_eq!(join_root(true, "a/b"), "@cloud/a/b");
        assert_eq!(join_root(false, "a"), "a");
        assert_eq!(crate::adb::parent_rel("@cloud/Caves"), "@cloud");
        assert_eq!(join_rel("@cloud", "x"), "@cloud/x");
        assert_eq!(safe_rest("lib/a/b.jpg", "lib/"), Some("a/b.jpg"));
        assert_eq!(safe_rest("lib/a/../../x", "lib/"), None);
        assert_eq!(safe_rest("lib//x", "lib/"), None);
    }

    /// Against a real server: `CAVING_S3_TEST='{"endpoint": …, "bucket": …, "access_key": …,
    /// "secret_key": …}' cargo test cloud_round_trip -- --ignored`. Works under the prefix
    /// `caving-manager-test/` and removes it afterwards.
    #[test]
    #[ignore]
    fn cloud_round_trip() {
        let mut cfg: Config = serde_json::from_str(&std::env::var("CAVING_S3_TEST").expect("CAVING_S3_TEST")).unwrap();
        cfg.prefix = "caving-manager-test".into();
        let lib = CloudLibrary::new(&cfg).unwrap();
        let _ = lib.remove("", "t");
        lib.make_dir("", "t").unwrap();
        assert!(lib.list("t").unwrap().is_empty());
        let local = std::env::temp_dir().join(format!("caving_cloud_test_{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&local);
        std::fs::create_dir_all(local.join("sub folder/inner")).unwrap();
        std::fs::write(local.join("it's a note.md"), "# Hi").unwrap();
        std::fs::write(local.join("ExamplePot survey.jpg"), vec![7u8; 300_000]).unwrap();
        std::fs::write(local.join("sub folder/a.txt"), "a").unwrap();
        let n = lib
            .upload(&[local.join("it's a note.md"), local.join("ExamplePot survey.jpg"), local.join("sub folder")], "t", &mut |_| {})
            .unwrap();
        assert_eq!(n, 3);
        let names: Vec<String> = lib.list("t").unwrap().into_iter().map(|e| e.name).collect();
        assert_eq!(names, ["sub folder", "ExamplePot survey.jpg", "it's a note.md"]);
        assert_eq!(lib.list("t/sub folder").unwrap().iter().map(|e| e.name.as_str()).collect::<Vec<_>>(), ["inner", "a.txt"]);

        lib.set_types("t", &["ExamplePot survey.jpg".into()], Some("survey")).unwrap();
        lib.set_types("t", &["it's a note.md".into()], Some("topo")).unwrap();
        assert_eq!(lib.find_topos().unwrap(), ["t/it's a note.md"]);
        let side = crate::sidecar::Sidecar::new("ExamplePot survey.jpg");
        lib.write_text("t", "ExamplePot survey.toml", &crate::sidecar::to_toml(&side).unwrap()).unwrap();
        lib.rename("t", "ExamplePot survey.jpg", "ExamplePot.jpg").unwrap();
        let listed = lib.list("t").unwrap();
        assert_eq!(listed.iter().find(|e| e.name == "ExamplePot.jpg").unwrap().doc_type.as_deref(), Some("survey"));
        assert_eq!(listed.iter().find(|e| e.name == "ExamplePot.jpg").unwrap().size, 300_000);
        assert!(lib.read_text("t", "ExamplePot survey.toml").unwrap().is_none());
        assert!(lib.read_text("t", "ExamplePot.toml").unwrap().unwrap().contains("ExamplePot.jpg"));
        assert!(lib.rename("t", "ExamplePot.jpg", "sub folder").is_err(), "rename onto existing must fail");
        lib.rename("t", "sub folder", "moved").unwrap();
        // Moving: into a folder and back out, with the type and sidecar.
        lib.move_to("t", "ExamplePot.jpg", "t/moved/inner").unwrap();
        assert!(lib.list("t").unwrap().iter().all(|e| e.name != "ExamplePot.jpg" && e.name != "ExamplePot.toml"));
        let inner = lib.list("t/moved/inner").unwrap();
        assert_eq!(inner.iter().find(|e| e.name == "ExamplePot.jpg").unwrap().doc_type.as_deref(), Some("survey"));
        assert!(inner.iter().any(|e| e.name == "ExamplePot.toml"));
        assert!(lib.move_to("t", "moved", "t/moved/inner").is_err(), "a folder can't go into itself");
        assert_eq!(lib.folders().unwrap(), ["t", "t/moved", "t/moved/inner"]);
        lib.move_to("t/moved/inner", "ExamplePot.jpg", "t").unwrap();

        let out = local.join("out");
        std::fs::create_dir_all(&out).unwrap();
        assert_eq!(lib.download("t", &["ExamplePot.jpg".into(), "moved".into()], &out).unwrap(), 2);
        assert_eq!(std::fs::read(out.join("ExamplePot.jpg")).unwrap().len(), 300_000);
        assert_eq!(std::fs::read_to_string(out.join("moved/a.txt")).unwrap(), "a");
        assert!(out.join("moved/inner").is_dir());

        lib.delete("t", "ExamplePot.jpg").unwrap();
        assert!(lib.read_text("t", "ExamplePot.toml").unwrap().is_none(), "the sidecar goes with it");
        lib.remove("", "t").unwrap();
        assert!(lib.list("").unwrap().iter().all(|e| e.name != "t"));
        let _ = std::fs::remove_dir_all(&local);
    }
}
