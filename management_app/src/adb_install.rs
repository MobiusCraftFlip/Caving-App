//! Downloads Google's Android SDK Platform-Tools (which contain adb) into a per-user folder,
//! for PCs that don't have adb installed.
//!
//! The newest **stable** release is picked from Google's SDK repository index, which also gives
//! each archive's size and SHA-1. The download is checked against both before it is unpacked.

use crate::adb::Result;
use sha1::{Digest, Sha1};
use std::io::Read;
use std::path::{Path, PathBuf};

const REPO: &str = "https://dl.google.com/android/repository/";
const INDEX: &str = "repository2-3.xml";

/// One platform-tools archive from the repository index.
#[derive(Debug, Clone, PartialEq)]
pub struct Release {
    pub version: String,
    pub url: String,
    pub size: u64,
    pub sha1: String,
}

/// The per-user folder that holds the downloaded `platform-tools`.
pub fn data_dir() -> Option<PathBuf> {
    if cfg!(windows) {
        std::env::var_os("LOCALAPPDATA").map(|d| PathBuf::from(d).join("CavingManager"))
    } else if cfg!(target_os = "macos") {
        std::env::var_os("HOME").map(|h| PathBuf::from(h).join("Library/Application Support/CavingManager"))
    } else {
        std::env::var_os("XDG_DATA_HOME")
            .filter(|d| !d.is_empty())
            .map(PathBuf::from)
            .or_else(|| std::env::var_os("HOME").map(|h| PathBuf::from(h).join(".local/share")))
            .map(|d| d.join("caving-manager"))
    }
}

/// Path of the downloaded adb (whether or not it exists yet).
pub fn managed_adb() -> Option<PathBuf> {
    let exe = if cfg!(windows) { "adb.exe" } else { "adb" };
    data_dir().map(|d| d.join("platform-tools").join(exe))
}

fn host_os() -> &'static str {
    if cfg!(windows) {
        "windows"
    } else if cfg!(target_os = "macos") {
        "macosx"
    } else {
        "linux"
    }
}

/// Picks the newest stable (`channel-0`) platform-tools archive for `host` from the index XML.
pub fn parse_index(xml: &str, host: &str) -> Result<Release> {
    let doc = roxmltree::Document::parse(xml).map_err(|e| format!("Couldn't read Google's SDK index: {e}"))?;
    fn child<'a, 'i>(n: roxmltree::Node<'a, 'i>, name: &str) -> Option<roxmltree::Node<'a, 'i>> {
        n.children().find(|c| c.has_tag_name(name))
    }
    fn text(n: Option<roxmltree::Node>) -> String {
        n.and_then(|n| n.text()).unwrap_or("").trim().to_string()
    }
    fn num(n: Option<roxmltree::Node>) -> u32 {
        text(n).parse().unwrap_or(0)
    }

    let mut best: Option<((u32, u32, u32), Release)> = None;
    for pkg in doc.descendants().filter(|n| n.has_tag_name("remotePackage") && n.attribute("path") == Some("platform-tools")) {
        let stable = child(pkg, "channelRef").map_or(true, |c| c.attribute("ref") == Some("channel-0"));
        if !stable {
            continue;
        }
        let Some(rev) = child(pkg, "revision") else { continue };
        let v = (num(child(rev, "major")), num(child(rev, "minor")), num(child(rev, "micro")));
        let Some(archives) = child(pkg, "archives") else { continue };
        for a in archives.children().filter(|c| c.has_tag_name("archive")) {
            if text(child(a, "host-os")) != host {
                continue;
            }
            let Some(c) = child(a, "complete") else { continue };
            let sum = child(c, "checksum").filter(|s| s.attribute("type") == Some("sha1"));
            let rel = Release {
                version: format!("{}.{}.{}", v.0, v.1, v.2),
                url: text(child(c, "url")),
                size: text(child(c, "size")).parse().unwrap_or(0),
                sha1: text(sum).to_ascii_lowercase(),
            };
            if rel.url.is_empty() || rel.sha1.len() != 40 || rel.size == 0 {
                continue;
            }
            if best.as_ref().map_or(true, |(bv, _)| v > *bv) {
                best = Some((v, rel));
            }
        }
    }
    best.map(|(_, r)| r).ok_or_else(|| format!("Google's SDK index has no stable platform-tools for {host}"))
}

fn agent() -> ureq::Agent {
    ureq::Agent::config_builder()
        .timeout_connect(Some(std::time::Duration::from_secs(20)))
        .timeout_recv_response(Some(std::time::Duration::from_secs(60)))
        // The whole download (platform-tools is about 10 MB), not each read.
        .timeout_recv_body(Some(std::time::Duration::from_secs(600)))
        .user_agent(concat!("caving-manager/", env!("CARGO_PKG_VERSION")))
        .build()
        .into()
}

/// Looks up the newest stable release for this OS.
pub fn latest_release() -> Result<Release> {
    let xml = agent()
        .get(&format!("{REPO}{INDEX}"))
        .call()
        .map_err(|e| format!("Couldn't reach Google's SDK repository: {e}"))?
        .body_mut()
        .with_config()
        .limit(64 * 1024 * 1024)
        .read_to_string()
        .map_err(|e| format!("Couldn't download Google's SDK index: {e}"))?;
    parse_index(&xml, host_os())
}

/// Downloads `rel`, verifies it and replaces the managed `platform-tools` with it.
/// Returns the path of the new adb.
pub fn install(rel: &Release, log: &dyn Fn(String)) -> Result<PathBuf> {
    let dir = data_dir().ok_or("Couldn't work out a folder to install adb into")?;
    std::fs::create_dir_all(&dir).map_err(|e| format!("Couldn't create {}: {e}", dir.display()))?;

    let url = if rel.url.contains("://") { rel.url.clone() } else { format!("{REPO}{}", rel.url) };
    log(format!("Downloading {url} ({:.1} MB)", rel.size as f64 / 1_048_576.0));
    let resp = agent().get(&url).call().map_err(|e| format!("Download failed: {e}"))?;
    let mut reader = resp.into_body().into_reader().take(rel.size + 1);
    let mut data = Vec::with_capacity(rel.size as usize);
    let mut buf = [0u8; 64 * 1024];
    let mut next_report = 25;
    loop {
        let n = reader.read(&mut buf).map_err(|e| format!("Download failed: {e}"))?;
        if n == 0 {
            break;
        }
        data.extend_from_slice(&buf[..n]);
        let pct = data.len() as u64 * 100 / rel.size;
        if pct >= next_report && next_report < 100 {
            log(format!("  {next_report}%"));
            next_report += 25;
        }
    }
    verify(&data, rel)?;
    log("Download verified (size and SHA-1 match Google's index).".into());

    // Unpack next to the final location, then swap it in, so a failure leaves the old copy.
    let staging = dir.join("platform-tools.new");
    let _ = std::fs::remove_dir_all(&staging);
    unpack(&data, &staging)?;
    let unpacked = staging.join("platform-tools");
    let exe = if cfg!(windows) { "adb.exe" } else { "adb" };
    if !unpacked.join(exe).is_file() {
        let _ = std::fs::remove_dir_all(&staging);
        return Err("The downloaded archive doesn't contain platform-tools/adb".into());
    }

    let target = dir.join("platform-tools");
    if target.exists() {
        // A running adb server from the old copy would keep its files locked on Windows.
        stop_server(&target.join(exe));
        let old = dir.join("platform-tools.old");
        let _ = std::fs::remove_dir_all(&old);
        std::fs::rename(&target, &old).map_err(|e| format!("Couldn't replace the old adb (is it still running?): {e}"))?;
        let _ = std::fs::remove_dir_all(&old);
    }
    std::fs::rename(&unpacked, &target).map_err(|e| format!("Couldn't move adb into place: {e}"))?;
    let _ = std::fs::remove_dir_all(&staging);
    Ok(target.join(exe))
}

fn stop_server(adb: &Path) {
    let mut c = std::process::Command::new(adb);
    c.arg("kill-server").stdin(std::process::Stdio::null()).stdout(std::process::Stdio::null()).stderr(std::process::Stdio::null());
    #[cfg(windows)]
    {
        use std::os::windows::process::CommandExt;
        c.creation_flags(0x0800_0000);
    }
    let _ = c.status();
}

/// Checks a download against the size and SHA-1 from the index.
pub fn verify(data: &[u8], rel: &Release) -> Result<()> {
    if data.len() as u64 != rel.size {
        return Err(format!("Download is {} bytes, expected {}; not installing it", data.len(), rel.size));
    }
    let got: String = Sha1::digest(data).iter().map(|b| format!("{b:02x}")).collect();
    if got != rel.sha1 {
        return Err(format!("Download checksum {got} doesn't match Google's {}; not installing it", rel.sha1));
    }
    Ok(())
}

/// Unpacks a zip into `dest`, refusing entries that would land outside it.
fn unpack(data: &[u8], dest: &Path) -> Result<()> {
    let mut zip = zip::ZipArchive::new(std::io::Cursor::new(data)).map_err(|e| format!("Bad archive: {e}"))?;
    for i in 0..zip.len() {
        let mut f = zip.by_index(i).map_err(|e| format!("Bad archive: {e}"))?;
        let Some(rel) = f.enclosed_name() else {
            let name = f.name().map(|n| n.into_owned()).unwrap_or_else(|_| "(unreadable name)".into());
            return Err(format!("Archive entry escapes the target folder: {name}"));
        };
        let out = dest.join(rel);
        if f.is_dir() {
            std::fs::create_dir_all(&out).map_err(|e| format!("Couldn't create {}: {e}", out.display()))?;
            continue;
        }
        if let Some(p) = out.parent() {
            std::fs::create_dir_all(p).map_err(|e| format!("Couldn't create {}: {e}", p.display()))?;
        }
        let mut w = std::fs::File::create(&out).map_err(|e| format!("Couldn't write {}: {e}", out.display()))?;
        std::io::copy(&mut f, &mut w).map_err(|e| format!("Couldn't write {}: {e}", out.display()))?;
        #[cfg(unix)]
        if let Some(mode) = f.unix_mode() {
            use std::os::unix::fs::PermissionsExt;
            let _ = std::fs::set_permissions(&out, std::fs::Permissions::from_mode(mode & 0o755));
        }
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    const XML: &str = r#"<?xml version="1.0"?>
<sdk:sdk-repository xmlns:sdk="http://schemas.android.com/sdk/android/repo/repository2/03" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance">
  <remotePackage path="platform-tools">
    <revision><major>37</major><minor>0</minor><micro>3</micro></revision>
    <channelRef ref="channel-2"/>
    <archives>
      <archive><complete><size>9571024</size><checksum type="sha1">e1579b288a7ae4e9bc28dedec6a154d78b3c04ed</checksum><url>platform-tools_r37.0.3-linux.zip</url></complete><host-os>linux</host-os></archive>
    </archives>
  </remotePackage>
  <remotePackage path="platform-tools">
    <revision><major>37</major><minor>0</minor><micro>1</micro></revision>
    <channelRef ref="channel-0"/>
    <archives>
      <archive><complete><size>9054187</size><checksum type="sha1">477254AA5F903C15CF51001717BDF347FB6B53E0</checksum><url>platform-tools_r37.0.1-linux.zip</url></complete><host-os>linux</host-os></archive>
      <archive><complete><size>8044989</size><checksum type="sha1">e03e78b1d80b396f1c3358e31251cb31740e1110</checksum><url>platform-tools_r37.0.1-win.zip</url></complete><host-os>windows</host-os></archive>
    </archives>
  </remotePackage>
  <remotePackage path="platform-tools">
    <revision><major>36</major><minor>0</minor><micro>0</micro></revision>
    <channelRef ref="channel-0"/>
    <archives>
      <archive><complete><size>1</size><checksum type="sha1">0000000000000000000000000000000000000000</checksum><url>old-linux.zip</url></complete><host-os>linux</host-os></archive>
    </archives>
  </remotePackage>
  <remotePackage path="emulator"><revision><major>99</major></revision><channelRef ref="channel-0"/></remotePackage>
</sdk:sdk-repository>"#;

    #[test]
    fn picks_newest_stable_for_host() {
        let r = parse_index(XML, "linux").unwrap();
        assert_eq!(r.version, "37.0.1");
        assert_eq!(r.url, "platform-tools_r37.0.1-linux.zip");
        assert_eq!(r.size, 9054187);
        assert_eq!(r.sha1, "477254aa5f903c15cf51001717bdf347fb6b53e0");
        assert_eq!(parse_index(XML, "windows").unwrap().url, "platform-tools_r37.0.1-win.zip");
        assert!(parse_index(XML, "macosx").is_err());
    }

    #[test]
    fn verifies_size_and_checksum() {
        let rel = Release { version: "1".into(), url: "x".into(), size: 3, sha1: "a9993e364706816aba3e25717850c26c9cd0d89d".into() };
        assert!(verify(b"abc", &rel).is_ok());
        assert!(verify(b"abd", &rel).unwrap_err().contains("checksum"));
        assert!(verify(b"abcd", &rel).unwrap_err().contains("bytes"));
    }

    #[test]
    fn unpacks_and_rejects_escapes() {
        use std::io::Write;
        let dir = std::env::temp_dir().join(format!("cm_unpack_{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        let mut good = Vec::new();
        {
            let mut z = zip::ZipWriter::new(std::io::Cursor::new(&mut good));
            let opts = zip::write::SimpleFileOptions::default().unix_permissions(0o755);
            z.start_file("platform-tools/adb", opts).unwrap();
            z.write_all(b"bin").unwrap();
            z.finish().unwrap();
        }
        unpack(&good, &dir).unwrap();
        assert_eq!(std::fs::read(dir.join("platform-tools/adb")).unwrap(), b"bin");

        let mut bad = Vec::new();
        {
            let mut z = zip::ZipWriter::new(std::io::Cursor::new(&mut bad));
            z.start_file("../evil", zip::write::SimpleFileOptions::default()).unwrap();
            z.write_all(b"x").unwrap();
            z.finish().unwrap();
        }
        assert!(unpack(&bad, &dir.join("b")).is_err());
        let _ = std::fs::remove_dir_all(&dir);
    }

    /// Real download from Google into a temp data folder. Run with `cargo test -- --ignored`.
    #[test]
    #[ignore]
    fn real_download() {
        let rel = latest_release().unwrap();
        let tmp = std::env::temp_dir().join(format!("cm_dl_{}", std::process::id()));
        // The variable data_dir() reads on this OS.
        let var = if cfg!(windows) {
            "LOCALAPPDATA"
        } else if cfg!(target_os = "macos") {
            "HOME"
        } else {
            "XDG_DATA_HOME"
        };
        std::env::set_var(var, &tmp);
        let adb = install(&rel, &|m| eprintln!("{m}")).unwrap();
        let out = std::process::Command::new(&adb).arg("version").output().unwrap();
        assert!(String::from_utf8_lossy(&out.stdout).contains("Android Debug Bridge"));
        let _ = std::fs::remove_dir_all(&tmp);
    }
}
