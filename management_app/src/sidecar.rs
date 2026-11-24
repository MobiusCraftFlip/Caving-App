//! A document's sidecar file: a TOML file beside a survey, topo or other image/PDF with the same
//! name stem (`ExamplePot.jpg` → `ExamplePot.toml`). It holds the rigging topos marked on a survey and the
//! text found in the document (OCR), so it can be searched:
//!
//! ```toml
//! document = "ExamplePot.jpg"
//!
//! [[topo]]
//! file = "Topos/Pitch 1.pdf"   # relative to the document's folder
//! label = "Pitch 1"
//! x = 0.41235                  # fraction of the width, from the left
//! y = 0.22101                  # fraction of the height, from the top
//! page = 2                     # PDFs only (1 = first page)
//!
//! [[route]]
//! name = "Through trip"
//! colour = "#e53935"
//! points = [[0.1, 0.2], [0.15, 0.26], [0.2, 0.31]]   # fractions, like x and y
//! page = 1                     # PDFs only
//!
//! [scale]                      # two points on the survey's scale bar and the distance between them
//! x1 = 0.81
//! y1 = 0.93
//! x2 = 0.95
//! y2 = 0.93
//! metres = 100.0
//! page = 1                     # PDFs only: the page it was measured on
//!
//! [ocr]
//! source = "tesseract 5.5.4"
//! date = "2026-11-23"
//! words = """
//! 1 0.41200 0.22050 0.03100 0.00420 Lancaster
//! """
//! ```
//!
//! Positions are fractions, so they don't depend on the resolution the document is shown at.
//! Paths are relative to the document's folder, so moving the whole cave folder keeps them working.
//! `words` has one word per line: page, x, y, width, height (fractions of the page), the word.

use serde::{Deserialize, Serialize};

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize, Default)]
pub struct Sidecar {
    /// The document's file name, so the file can't be mistaken for another one's with the same stem.
    /// Files written before the found text was added call it `survey`.
    #[serde(alias = "survey")]
    pub document: String,
    #[serde(default, rename = "topo", skip_serializing_if = "Vec::is_empty")]
    pub topos: Vec<TopoMark>,
    #[serde(default, rename = "route", skip_serializing_if = "Vec::is_empty")]
    pub routes: Vec<Route>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub scale: Option<Scale>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub ocr: Option<Ocr>,
}

impl Sidecar {
    pub fn new(document: &str) -> Self {
        Self { document: document.to_string(), ..Default::default() }
    }
    /// Nothing worth keeping a file for.
    pub fn is_empty(&self) -> bool {
        self.topos.is_empty() && self.routes.is_empty() && self.scale.is_none() && self.ocr.is_none()
    }
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct TopoMark {
    pub file: String,
    #[serde(default, skip_serializing_if = "String::is_empty")]
    pub label: String,
    pub x: f64,
    pub y: f64,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub page: Option<u32>,
}

/// A route drawn on a survey: a line through `points`, each `[x, y]` as fractions of the page.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct Route {
    #[serde(default, skip_serializing_if = "String::is_empty")]
    pub name: String,
    /// `#rrggbb`; empty for the default colour.
    #[serde(default, skip_serializing_if = "String::is_empty")]
    pub colour: String,
    pub points: Vec<[f64; 2]>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub page: Option<u32>,
}

/// The survey's scale: two points (fractions) and the real distance between them. Distances use
/// the page's shape (fractions times its width and height), so this works at any resolution.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct Scale {
    pub x1: f64,
    pub y1: f64,
    pub x2: f64,
    pub y2: f64,
    pub metres: f64,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub page: Option<u32>,
}

/// Text found in the document (see `ocr.rs`).
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct Ocr {
    /// What found it, e.g. "tesseract 5.5.4", "PDF text".
    pub source: String,
    pub date: String,
    /// One word per line: `page x y w h word` (see `crate::ocr::encode`).
    pub words: String,
}

const HEADER: &str = "# Written by Caving Manager.\n\
# [[topo]]: rigging topos marked on this document. file: path relative to this folder; x, y:\n\
# fractions of the width and height from the top left; page: for PDFs (1 = first page).\n\
# [[route]]: routes drawn on it. points: [x, y] pairs, fractions like the topos'; colour: #rrggbb.\n\
# [scale]: two points on the scale bar (fractions) and the distance between them in metres.\n\
# [ocr]: text found in the document, one word per line: page, x, y, width, height, word.\n\n";

/// The sidecar file for `document`: its name with the extension replaced by `.toml`.
pub fn sidecar_name(document: &str) -> String {
    let stem = match document.rfind('.') {
        Some(i) if i > 0 => &document[..i],
        _ => document,
    };
    format!("{stem}.toml")
}

pub fn parse(text: &str) -> Result<Sidecar, String> {
    let s: Sidecar = toml::from_str(text).map_err(|e| e.message().to_string())?;
    validate(&s.topos)?;
    validate_routes(&s.routes)?;
    validate_scale(s.scale.as_ref())?;
    Ok(s)
}

pub fn to_toml(s: &Sidecar) -> Result<String, String> {
    validate(&s.topos)?;
    validate_routes(&s.routes)?;
    validate_scale(s.scale.as_ref())?;
    let body = toml::to_string(s).map_err(|e| e.to_string())?;
    Ok(format!("{HEADER}{body}"))
}

pub fn validate(marks: &[TopoMark]) -> Result<(), String> {
    for m in marks {
        if m.file.trim().is_empty() || m.file.contains('\0') {
            return Err("A marker has no topo file".into());
        }
        if !(0.0..=1.0).contains(&m.x) || !(0.0..=1.0).contains(&m.y) {
            return Err(format!("Marker for {} is outside the page", m.file));
        }
        if m.page == Some(0) {
            return Err(format!("Marker for {} has page 0 (pages start at 1)", m.file));
        }
    }
    Ok(())
}

pub fn validate_routes(routes: &[Route]) -> Result<(), String> {
    for (i, r) in routes.iter().enumerate() {
        let name = if r.name.is_empty() { format!("Route {}", i + 1) } else { r.name.clone() };
        if r.points.len() < 2 {
            return Err(format!("{name} needs at least 2 points"));
        }
        if r.points.iter().any(|p| !(0.0..=1.0).contains(&p[0]) || !(0.0..=1.0).contains(&p[1])) {
            return Err(format!("{name} has a point outside the page"));
        }
        if r.page == Some(0) {
            return Err(format!("{name} has page 0 (pages start at 1)"));
        }
        let hex = r.colour.strip_prefix('#').unwrap_or("x");
        if !r.colour.is_empty() && (hex.len() != 6 || !hex.chars().all(|c| c.is_ascii_hexdigit())) {
            return Err(format!("{name}'s colour should look like #e53935"));
        }
    }
    Ok(())
}

pub fn validate_scale(scale: Option<&Scale>) -> Result<(), String> {
    let Some(s) = scale else { return Ok(()) };
    if [s.x1, s.y1, s.x2, s.y2].iter().any(|v| !(0.0..=1.0).contains(v)) {
        return Err("The scale has a point outside the page".into());
    }
    if s.x1 == s.x2 && s.y1 == s.y2 {
        return Err("The scale's two points are the same".into());
    }
    if !(s.metres > 0.0 && s.metres.is_finite()) {
        return Err("The scale's length must be more than 0 metres".into());
    }
    if s.page == Some(0) {
        return Err("The scale has page 0 (pages start at 1)".into());
    }
    Ok(())
}

/// `path` (library-relative) as seen from library folder `dir`, e.g. "../Topos/P1.pdf".
pub fn relative_to(dir: &str, path: &str) -> String {
    let d: Vec<&str> = dir.split('/').filter(|s| !s.is_empty()).collect();
    let p: Vec<&str> = path.split('/').filter(|s| !s.is_empty()).collect();
    let common = d.iter().zip(&p).take_while(|(a, b)| a == b).count();
    let mut out: Vec<&str> = vec![".."; d.len() - common];
    out.extend(&p[common..]);
    out.join("/")
}

/// Resolves `rel` against library folder `dir`; `None` if it climbs out of the library.
pub fn resolve(dir: &str, rel: &str) -> Option<String> {
    let mut parts: Vec<&str> = dir.split('/').filter(|s| !s.is_empty()).collect();
    for c in rel.split('/') {
        match c {
            "" | "." => {}
            ".." => {
                parts.pop()?;
            }
            c => parts.push(c),
        }
    }
    (!parts.is_empty()).then(|| parts.join("/"))
}

/// Parses `grep -H` output over the library's `.doctypes` files (run from the library root):
/// `./Caves/ExamplePot/.doctypes:topo<TAB>Pitch 1.pdf` → library path `Caves/ExamplePot/Pitch 1.pdf`.
pub fn parse_topo_grep(out: &str) -> Vec<String> {
    let mut paths: Vec<String> = out
        .lines()
        .filter_map(|l| {
            let (file, rest) = l.rsplit_once(":topo\t")?;
            let dir = file.strip_suffix(crate::adb::TYPES_FILE)?.trim_start_matches("./").trim_end_matches('/');
            let dir = if dir == "." { "" } else { dir };
            let name = rest.trim_end_matches('\r');
            (!name.is_empty()).then(|| crate::adb::join_rel(dir, name))
        })
        .collect();
    paths.sort_by_key(|p| p.to_lowercase());
    paths
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn sidecars() {
        assert_eq!(sidecar_name("ExamplePot.jpg"), "ExamplePot.toml");
        assert_eq!(sidecar_name("Ease Gill v2.1.pdf"), "Ease Gill v2.1.toml");
        assert_eq!(sidecar_name("noext"), "noext.toml");
        assert_eq!(sidecar_name(".hidden"), ".hidden.toml");
    }

    #[test]
    fn round_trip() {
        let map = Sidecar {
            document: "ExamplePot.jpg".into(),
            ocr: Some(Ocr { source: "tesseract 5".into(), date: "2026-11-23".into(), words: "1 0.10000 0.20000 0.05000 0.01000 Lancaster\n1 0.20000 0.20000 0.03000 0.01000 Hole's\n".into() }),
            scale: Some(Scale { x1: 0.8, y1: 0.9, x2: 0.95, y2: 0.9, metres: 100.0, page: None }),
            routes: vec![Route { name: "Through trip".into(), colour: "#e53935".into(), points: vec![[0.1, 0.2], [0.5, 1.0]], page: Some(1) }],
            topos: vec![
                TopoMark { file: "Topos/Pitch 1.pdf".into(), label: "Pitch 1".into(), x: 0.25, y: 0.5, page: None },
                TopoMark { file: "../Shared/Traverse.png".into(), label: String::new(), x: 1.0, y: 0.0, page: Some(2) },
            ],
        };
        let text = to_toml(&map).unwrap();
        assert!(text.starts_with("# Written by Caving Manager"));
        assert!(text.contains("[[topo]]"), "{text}");
        assert!(text.contains("[ocr]"), "{text}");
        assert!(text.contains("[[route]]"), "{text}");
        assert!(text.contains("[scale]"), "{text}");
        assert!(text.contains("\n1 0.20000 0.20000 0.03000 0.01000 Hole's\n"), "words should stay one per line: {text}");
        assert!(!text.contains("label = \"\""), "{text}");
        assert_eq!(parse(&text).unwrap(), map);
    }

    #[test]
    fn hand_written() {
        let map = parse("document = \"ExamplePot.jpg\"\r\n[[topo]]\r\nfile = \"a.pdf\"\r\nx = 0.5\r\ny = 1\r\n").unwrap();
        assert_eq!(map.topos[0].y, 1.0);
        assert!(parse("document = \"ExamplePot.jpg\"\n").unwrap().is_empty());
        // The older name for `document`; written back as `document`.
        let old = parse("survey = \"ExamplePot.jpg\"\n[[topo]]\nfile = \"a.pdf\"\nx = 0.5\ny = 0.5\n").unwrap();
        assert_eq!(old.document, "ExamplePot.jpg");
        assert!(to_toml(&old).unwrap().contains("document = \"ExamplePot.jpg\""));
        assert!(parse("document = \"x\"\n[[topo]]\nfile = \"a\"\nx = 1.5\ny = 0\n").is_err());
        assert!(parse("[[topo]]\nfile = \"a\"\n").is_err());
        let route = |r: &str| parse(&format!("document = \"x\"\n[[route]]\n{r}\n"));
        assert_eq!(route("points = [[0, 0], [1, 0.5]]").unwrap().routes[0].points[1], [1.0, 0.5]);
        assert!(route("points = [[0, 0]]").is_err(), "one point");
        assert!(route("points = [[0, 0], [1.5, 0]]").is_err(), "off the page");
        assert!(route("colour = \"red\"\npoints = [[0, 0], [1, 0]]").is_err());
        let scale = |s: &str| parse(&format!("document = \"x\"\n[scale]\n{s}\n"));
        assert_eq!(scale("x1 = 0\ny1 = 0\nx2 = 1\ny2 = 0\nmetres = 50").unwrap().scale.unwrap().metres, 50.0);
        assert!(scale("x1 = 0\ny1 = 0\nx2 = 0\ny2 = 0\nmetres = 50").is_err(), "same point");
        assert!(scale("x1 = 0\ny1 = 0\nx2 = 1\ny2 = 0\nmetres = 0").is_err(), "no length");
    }

    #[test]
    fn paths() {
        assert_eq!(relative_to("Caves/ExamplePot", "Caves/ExamplePot/Topos/P1.pdf"), "Topos/P1.pdf");
        assert_eq!(relative_to("Caves/ExamplePot", "Caves/Shared/T.pdf"), "../Shared/T.pdf");
        assert_eq!(relative_to("", "a/b.pdf"), "a/b.pdf");
        assert_eq!(relative_to("Caves/ExamplePot", "x.pdf"), "../../x.pdf");
        assert_eq!(resolve("Caves/ExamplePot", "../Shared/T.pdf").as_deref(), Some("Caves/Shared/T.pdf"));
        assert_eq!(resolve("Caves/ExamplePot", "./Topos//P1.pdf").as_deref(), Some("Caves/ExamplePot/Topos/P1.pdf"));
        assert_eq!(resolve("Caves", "../../x.pdf"), None);
        assert_eq!(resolve("", ".."), None);
        for (d, p) in [("Caves/ExamplePot", "Caves/Shared/T.pdf"), ("", "a/b"), ("a/b/c", "x")] {
            assert_eq!(resolve(d, &relative_to(d, p)).as_deref(), Some(p));
        }
    }

    #[test]
    fn topo_grep() {
        let out = "./.doctypes:topo\tRoot topo.pdf\r\n./Caves/ExamplePot/.doctypes:topo\tPitch 1.pdf\n./a:b/.doctypes:topo\tx.png\n";
        assert_eq!(parse_topo_grep(out), ["a:b/x.png", "Caves/ExamplePot/Pitch 1.pdf", "Root topo.pdf"]);
    }

    /// A file written by the phone app (its SidecarTest writes app/build/sidecar-from-app.toml).
    #[test]
    #[ignore]
    fn app_written() {
        let path = std::env::var("CAVING_SIDECAR_TEST").expect("set CAVING_SIDECAR_TEST");
        let s = parse(&std::fs::read_to_string(path).unwrap()).unwrap();
        assert_eq!(s.document, "ExamplePot \"main\".jpg");
        assert_eq!(s.routes.len(), 2);
        assert_eq!(s.routes[0].points[1], [0.12346, 1.0]);
        assert_eq!(s.routes[1].page, Some(2));
        assert_eq!(s.scale.as_ref().map(|c| (c.x1, c.metres)), Some((0.8, 100.0)));
        assert!(s.ocr.unwrap().words.ends_with("say \"\"\"hi\\\n"));
    }
}
