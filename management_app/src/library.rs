//! Where a library lives: on the phone (over adb, `adb.rs`) or in an S3 bucket (`cloud.rs`).
//!
//! Each backend provides the basic file operations; the shared rules (the per-folder `.doctypes`
//! file, sidecar files following their document when it's renamed or deleted) are written once here.

use crate::adb::{join_rel, validate_name, RemoteEntry, DOC_TYPES, TYPES_FILE};
use std::path::{Path, PathBuf};

pub type Result<T> = std::result::Result<T, String>;

pub trait Library {
    /// The folder's entries, folders first, hidden (dot) files left out, with document types.
    fn list(&self, rel: &str) -> Result<Vec<RemoteEntry>>;
    /// A small text file in folder `dir`; None if there's no such file.
    fn read_text(&self, dir: &str, name: &str) -> Result<Option<String>>;
    /// Writes a small text file in folder `dir`, replacing it.
    fn write_text(&self, dir: &str, name: &str, text: &str) -> Result<()>;
    /// Library paths of every file marked as a rigging topo.
    fn find_topos(&self) -> Result<Vec<String>>;
    fn make_dir(&self, parent: &str, name: &str) -> Result<()>;
    /// Moves or renames a file or folder, given as library paths ("Caves/ExamplePot.jpg" → "Old/ExamplePot.jpg"),
    /// refusing if something already has the new path. The destination's folder must exist.
    fn move_entry(&self, from: &str, to: &str) -> Result<()>;
    /// Every folder in the library as library paths, the root left out (and hidden ones).
    fn folders(&self) -> Result<Vec<String>>;
    /// Removes a file or folder (with everything in it). Nothing there is fine.
    fn remove(&self, parent: &str, name: &str) -> Result<()>;
    /// Copies local files or folders into folder `dest`. Returns how many top-level items.
    fn upload(&self, locals: &[PathBuf], dest: &str, log: &mut dyn FnMut(String)) -> Result<usize>;
    /// Copies entries (files or folders) from folder `parent` into local `dest`. Returns the number of files.
    fn download(&self, parent: &str, names: &[String], dest: &Path) -> Result<usize>;

    /// Document types in folder `dir`, as (name, type) pairs.
    fn read_types(&self, dir: &str) -> Result<Vec<(String, String)>> {
        Ok(crate::adb::parse_types(&self.read_text(dir, TYPES_FILE)?.unwrap_or_default()))
    }

    fn write_types(&self, dir: &str, types: &[(String, String)]) -> Result<()> {
        if types.is_empty() {
            return self.remove(dir, TYPES_FILE);
        }
        let mut sorted = types.to_vec();
        sorted.sort();
        let text: String = sorted.iter().map(|(n, t)| format!("{t}\t{n}\n")).collect();
        self.write_text(dir, TYPES_FILE, &text)
    }

    /// Marks files in `dir` as a document type; `None` clears the mark.
    fn set_types(&self, dir: &str, names: &[String], doc_type: Option<&str>) -> Result<()> {
        if let Some(t) = doc_type {
            if !DOC_TYPES.contains(&t) {
                return Err(format!("Unknown document type {t:?}"));
            }
        }
        for n in names {
            validate_name(n)?;
        }
        let mut types = self.read_types(dir)?;
        types.retain(|(n, _)| !names.contains(n));
        if let Some(t) = doc_type {
            types.extend(names.iter().map(|n| (n.clone(), t.to_string())));
        }
        self.write_types(dir, &types)
    }

    /// Keeps the type file in step with a rename (`to` = Some) or delete (`to` = None).
    fn update_type_name(&self, dir: &str, from: &str, to: Option<&str>) -> Result<()> {
        let mut types = self.read_types(dir)?;
        let before = types.clone();
        types = types
            .into_iter()
            .filter_map(|(n, t)| if n == from { to.map(|to| (to.to_string(), t)) } else { Some((n, t)) })
            .collect();
        if types == before { Ok(()) } else { self.write_types(dir, &types) }
    }

    /// `name`'s sidecar file (topo marks, found text) and its contents, if it has one that belongs to it.
    fn own_sidecar(&self, dir: &str, name: &str) -> Result<Option<(String, crate::sidecar::Sidecar)>> {
        let sidecar = crate::sidecar::sidecar_name(name);
        if sidecar == name {
            return Ok(None);
        }
        let Some(text) = self.read_text(dir, &sidecar)? else { return Ok(None) };
        Ok(crate::sidecar::parse(&text).ok().filter(|m| m.document == name).map(|m| (sidecar, m)))
    }

    /// Renames a document's sidecar file along with it, updating the name inside.
    fn carry_sidecar(&self, dir: &str, from: &str, to: &str) -> Result<()> {
        let Some((sidecar, mut map)) = self.own_sidecar(dir, from)? else { return Ok(()) };
        let new_sidecar = crate::sidecar::sidecar_name(to);
        if new_sidecar != sidecar && self.read_text(dir, &new_sidecar)?.is_some() {
            return Err(format!(
                "Renamed, but its topo marks and found text ({sidecar}) were left as they are because {new_sidecar} already exists"
            ));
        }
        map.document = to.to_string();
        self.write_text(dir, &new_sidecar, &crate::sidecar::to_toml(&map)?)?;
        if new_sidecar != sidecar {
            self.remove(dir, &sidecar)?;
        }
        Ok(())
    }

    /// Renames a file or folder, with its document type and sidecar file.
    fn rename(&self, parent: &str, from: &str, to: &str) -> Result<()> {
        validate_name(from)?;
        validate_name(to)?;
        self.move_entry(&join_rel(parent, from), &join_rel(parent, to))?;
        self.update_type_name(parent, from, Some(to))?;
        self.carry_sidecar(parent, from, to)
    }

    /// Moves file or folder `name` from folder `parent` into folder `dest`, with its document type
    /// and sidecar file (its topo links rewritten so they still point at the same topos). Returns a
    /// note for the user if there's something they should know.
    fn move_to(&self, parent: &str, name: &str, dest: &str) -> Result<Option<String>> {
        validate_name(name)?;
        let src = join_rel(parent, name);
        if dest == parent {
            return Ok(None);
        }
        if dest == src || dest.starts_with(&format!("{src}/")) {
            return Err(format!("{name} can't be moved into itself"));
        }
        let sidecar = self.own_sidecar(parent, name)?;
        if let Some((s, _)) = &sidecar {
            if self.read_text(dest, s)?.is_some() {
                return Err(format!(
                    "{name} wasn't moved: its topo marks and found text are in {s}, and the folder it's going to already has a {s}"
                ));
            }
        }
        let kind = self.read_types(parent)?.into_iter().find(|(n, _)| n == name).map(|(_, t)| t);
        self.move_entry(&src, &join_rel(dest, name))?;
        if let Some(t) = &kind {
            self.update_type_name(parent, name, None)?;
            self.set_types(dest, &[name.to_string()], Some(t))?;
        }
        if let Some((s, mut map)) = sidecar {
            for m in &mut map.topos {
                if let Some(p) = crate::sidecar::resolve(parent, &m.file) {
                    m.file = crate::sidecar::relative_to(dest, &p);
                }
            }
            self.write_text(dest, &s, &crate::sidecar::to_toml(&map)?)?;
            self.remove(parent, &s)?;
        }
        Ok((kind.as_deref() == Some("topo"))
            .then(|| format!("{name} is a rigging topo: markers on other documents that point to it need linking to it again")))
    }

    /// Deletes a file or folder, with its document type and sidecar file.
    fn delete(&self, parent: &str, name: &str) -> Result<()> {
        validate_name(name)?;
        // Read the sidecar before the document goes (it names the document it belongs to).
        let sidecar = self.own_sidecar(parent, name).ok().flatten();
        self.remove(parent, name)?;
        self.update_type_name(parent, name, None)?;
        if let Some((sidecar, _)) = sidecar {
            self.delete(parent, &sidecar)?;
        }
        Ok(())
    }
}

/// Sorts a listing as the browser shows it: folders first, then by name.
pub fn sort_entries(entries: &mut [RemoteEntry]) {
    entries.sort_by(|a, b| b.is_dir.cmp(&a.is_dir).then_with(|| a.name.to_lowercase().cmp(&b.name.to_lowercase())));
}


/// Folder paths from paths of folders and files (`folder` set for each), parents included, hidden ones left out.
pub fn folders_from(paths: impl IntoIterator<Item = (String, bool)>) -> Vec<String> {
    let mut out = std::collections::BTreeSet::new();
    for (p, folder) in paths {
        let parts: Vec<&str> = p.split('/').filter(|s| !s.is_empty() && *s != ".").collect();
        let n = if folder { parts.len() } else { parts.len().saturating_sub(1) };
        for i in 1..=n {
            if parts[..i].iter().any(|c| c.starts_with('.')) {
                break;
            }
            out.insert(parts[..i].join("/"));
        }
    }
    let mut v: Vec<String> = out.into_iter().collect();
    v.sort_by_key(|p| p.to_lowercase());
    v
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::cell::RefCell;
    use std::collections::BTreeMap;

    /// A library in memory: path → contents (None for a folder).
    #[derive(Default)]
    struct Mem(RefCell<BTreeMap<String, Option<String>>>);

    impl Mem {
        fn with(items: &[(&str, Option<&str>)]) -> Self {
            Mem(RefCell::new(items.iter().map(|(p, t)| (p.to_string(), t.map(String::from))).collect()))
        }
        fn has(&self, p: &str) -> bool {
            self.0.borrow().contains_key(p)
        }
        fn text(&self, p: &str) -> String {
            self.0.borrow()[p].clone().unwrap()
        }
    }

    impl Library for Mem {
        fn list(&self, rel: &str) -> Result<Vec<RemoteEntry>> {
            let pre = if rel.is_empty() { String::new() } else { format!("{rel}/") };
            Ok(self.0.borrow().iter().filter_map(|(p, t)| {
                let name = p.strip_prefix(&pre)?;
                (!name.contains('/')).then(|| RemoteEntry { name: name.into(), is_dir: t.is_none(), size: 0, modified: 0, doc_type: None })
            }).collect())
        }
        fn read_text(&self, dir: &str, name: &str) -> Result<Option<String>> {
            Ok(self.0.borrow().get(&join_rel(dir, name)).cloned().flatten())
        }
        fn write_text(&self, dir: &str, name: &str, text: &str) -> Result<()> {
            self.0.borrow_mut().insert(join_rel(dir, name), Some(text.into()));
            Ok(())
        }
        fn find_topos(&self) -> Result<Vec<String>> {
            Ok(vec![])
        }
        fn make_dir(&self, parent: &str, name: &str) -> Result<()> {
            self.0.borrow_mut().insert(join_rel(parent, name), None);
            Ok(())
        }
        fn move_entry(&self, from: &str, to: &str) -> Result<()> {
            let mut m = self.0.borrow_mut();
            if m.contains_key(to) {
                return Err("exists".into());
            }
            let keys: Vec<String> = m.keys().filter(|k| *k == from || k.starts_with(&format!("{from}/"))).cloned().collect();
            if keys.is_empty() {
                return Err("missing".into());
            }
            for k in keys {
                let v = m.remove(&k).unwrap();
                m.insert(format!("{to}{}", &k[from.len()..]), v);
            }
            Ok(())
        }
        fn folders(&self) -> Result<Vec<String>> {
            Ok(folders_from(self.0.borrow().iter().map(|(p, t)| (p.clone(), t.is_none()))))
        }
        fn remove(&self, parent: &str, name: &str) -> Result<()> {
            let p = join_rel(parent, name);
            self.0.borrow_mut().retain(|k, _| *k != p && !k.starts_with(&format!("{p}/")));
            Ok(())
        }
        fn upload(&self, _: &[PathBuf], _: &str, _: &mut dyn FnMut(String)) -> Result<usize> {
            unimplemented!()
        }
        fn download(&self, _: &str, _: &[String], _: &Path) -> Result<usize> {
            unimplemented!()
        }
    }

    const SIDE: &str = "document = \"ExamplePot.jpg\"\n[[topo]]\nfile = \"Topos/P1.pdf\"\nx = 0.5\ny = 0.5\n";

    fn cave() -> Mem {
        Mem::with(&[
            ("Caves", None),
            ("Caves/ExamplePot", None),
            ("Caves/ExamplePot/ExamplePot.jpg", Some("jpg")),
            ("Caves/ExamplePot/ExamplePot.toml", Some(SIDE)),
            ("Caves/ExamplePot/Topos", None),
            ("Caves/ExamplePot/Topos/P1.pdf", Some("pdf")),
            ("Caves/ExamplePot/.doctypes", Some("survey\tExamplePot.jpg\n")),
            ("Caves/ExamplePot/Topos/.doctypes", Some("topo\tP1.pdf\n")),
            ("Old", None),
        ])
    }

    #[test]
    fn moving_takes_the_type_and_sidecar() {
        let lib = cave();
        assert_eq!(lib.move_to("Caves/ExamplePot", "ExamplePot.jpg", "Old").unwrap(), None);
        assert!(!lib.has("Caves/ExamplePot/ExamplePot.jpg") && !lib.has("Caves/ExamplePot/ExamplePot.toml"));
        assert_eq!(lib.read_types("Old").unwrap(), [("ExamplePot.jpg".to_string(), "survey".to_string())]);
        assert!(lib.read_types("Caves/ExamplePot").unwrap().is_empty());
        let side = crate::sidecar::parse(&lib.text("Old/ExamplePot.toml")).unwrap();
        assert_eq!(side.document, "ExamplePot.jpg");
        assert_eq!(side.topos[0].file, "../Caves/ExamplePot/Topos/P1.pdf", "the link still points at the same topo");
    }

    #[test]
    fn moving_folders_and_topos() {
        let lib = cave();
        assert!(lib.move_to("Caves", "ExamplePot", "Caves/ExamplePot/Topos").is_err(), "not into itself");
        assert!(lib.move_to("Caves", "ExamplePot", "Caves/ExamplePot").is_err());
        assert_eq!(lib.move_to("Caves", "ExamplePot", "Caves").unwrap(), None, "already there");
        lib.move_to("Caves", "ExamplePot", "Old").unwrap();
        assert!(lib.has("Old/ExamplePot/Topos/P1.pdf") && lib.has("Old/ExamplePot/ExamplePot.toml") && !lib.has("Caves/ExamplePot"));
        assert_eq!(lib.folders().unwrap(), ["Caves", "Old", "Old/ExamplePot", "Old/ExamplePot/Topos"]);
        let note = lib.move_to("Old/ExamplePot/Topos", "P1.pdf", "Old").unwrap();
        assert!(note.unwrap().contains("rigging topo"));
        assert_eq!(lib.read_types("Old").unwrap(), [("P1.pdf".to_string(), "topo".to_string())]);
    }

    #[test]
    fn moving_refuses_to_overwrite() {
        let lib = cave();
        lib.write_text("Old", "ExamplePot.toml", "someone else's").unwrap();
        assert!(lib.move_to("Caves/ExamplePot", "ExamplePot.jpg", "Old").unwrap_err().contains("ExamplePot.toml"));
        assert!(lib.has("Caves/ExamplePot/ExamplePot.jpg"), "nothing moved");
        lib.write_text("Old", "ExamplePot.jpg", "another").unwrap();
        lib.remove("Old", "ExamplePot.toml").unwrap();
        assert!(lib.move_to("Caves/ExamplePot", "ExamplePot.jpg", "Old").is_err());
        assert_eq!(lib.text("Caves/ExamplePot/.doctypes"), "survey\tExamplePot.jpg\n");
    }

    #[test]
    fn folder_lists() {
        let f = folders_from([
            ("./Caves/ExamplePot".into(), true),
            ("Caves/b.txt".into(), false),
            ("Old/x/y.jpg".into(), false),
            (".".into(), true),
            ("Caves/.hidden/x".into(), true),
            ("top.md".into(), false),
        ]);
        assert_eq!(f, ["Caves", "Caves/ExamplePot", "Old", "Old/x"]);
    }
}
