//! Preparing library files for the desktop viewer: file kinds, and Markdown converted to the
//! HTML subset Qt's rich text can show, with embedded (data: URI) pictures written out as files.

use base64::Engine;
use pulldown_cmark::{html, Event, HeadingLevel, Options, Parser, Tag, TagEnd};
use std::path::Path;

/// "pdf", "image", "markdown", "text", "toml" (opened in an editor), or "other" (not previewable).
pub fn kind_of(name: &str) -> &'static str {
    let ext = name.rsplit_once('.').map(|(_, e)| e.to_ascii_lowercase()).unwrap_or_default();
    match ext.as_str() {
        "pdf" => "pdf",
        "png" | "jpg" | "jpeg" | "webp" | "gif" | "bmp" => "image",
        "md" | "markdown" => "markdown",
        "txt" | "text" => "text",
        "toml" => "toml",
        _ => "other",
    }
}

/// An image's stored size and EXIF orientation, for the viewer's deep zoom (which decodes regions
/// of the stored pixels and turns them itself): `{"w", "h", "quarter"}`, `quarter` being the
/// clockwise turn (0, 90, 180, 270) that shows it upright. `None` if the size can't be read or
/// the orientation is a mirrored one; the viewer then shows a plain downscaled image.
pub fn image_info(path: &Path) -> Option<serde_json::Value> {
    let size = imagesize::size(path).ok()?;
    let orientation = exif_orientation(path).unwrap_or(1);
    let quarter = match orientation {
        1 => 0,
        3 => 180,
        6 => 90,
        8 => 270,
        _ => return None,
    };
    Some(serde_json::json!({"w": size.width, "h": size.height, "quarter": quarter}))
}

fn exif_orientation(path: &Path) -> Option<u32> {
    let file = std::fs::File::open(path).ok()?;
    let exif = exif::Reader::new().read_from_container(&mut std::io::BufReader::new(file)).ok()?;
    exif.get_field(exif::Tag::Orientation, exif::In::PRIMARY)?.value.get_uint(0)
}

/// A heading for the viewer's contents list.
#[derive(Debug, PartialEq)]
pub struct Heading {
    pub level: u32,
    pub title: String,
}

/// Width pictures are shown at in the viewer, in pixels.
pub const PICTURE_WIDTH: u32 = 760;

/// Converts Markdown to HTML for Qt. Embedded pictures are written to `dir` as files and
/// referenced by name (relative to `dir`, which the viewer uses as its base URL).
pub fn markdown_to_html(md: &str, dir: &Path) -> (String, Vec<Heading>) {
    let mut headings = Vec::new();
    let mut events = Vec::new();
    let mut in_image = false;
    let mut in_heading: Option<u32> = None;
    let mut heading_text = String::new();
    let mut picture = 0;

    for ev in Parser::new_ext(md, Options::ENABLE_STRIKETHROUGH | Options::ENABLE_TABLES) {
        match ev {
            Event::Start(Tag::Image { dest_url, .. }) => {
                in_image = true;
                picture += 1;
                let src = save_data_uri(&dest_url, dir, picture).unwrap_or_else(|| dest_url.to_string());
                events.push(Event::Html(
                    format!("<p><img src=\"{}\" width=\"{PICTURE_WIDTH}\"></p>", html_attr(&src)).into(),
                ));
            }
            Event::End(TagEnd::Image) => in_image = false,
            _ if in_image => {} // alt text: not shown
            Event::Start(Tag::Heading { level, .. }) => {
                in_heading = Some(level_num(level));
                heading_text.clear();
                events.push(ev);
            }
            Event::End(TagEnd::Heading(_)) => {
                if let Some(level) = in_heading.take() {
                    headings.push(Heading { level, title: heading_text.trim().to_string() });
                }
                events.push(ev);
            }
            Event::Text(ref t) | Event::Code(ref t) if in_heading.is_some() => {
                heading_text.push_str(t);
                events.push(ev);
            }
            _ => events.push(ev),
        }
    }
    let mut out = String::new();
    html::push_html(&mut out, events.into_iter());
    (out, headings)
}

fn level_num(l: HeadingLevel) -> u32 {
    match l {
        HeadingLevel::H1 => 1,
        HeadingLevel::H2 => 2,
        HeadingLevel::H3 => 3,
        HeadingLevel::H4 => 4,
        HeadingLevel::H5 => 5,
        HeadingLevel::H6 => 6,
    }
}

/// Writes a `data:<mime>;base64,...` picture to `dir`; returns its file name.
fn save_data_uri(uri: &str, dir: &Path, n: usize) -> Option<String> {
    let rest = uri.strip_prefix("data:")?;
    let (meta, data) = rest.split_once(',')?;
    if !meta.ends_with(";base64") {
        return None;
    }
    let ext = match meta.trim_end_matches(";base64") {
        "image/png" => "png",
        "image/jpeg" => "jpg",
        "image/gif" => "gif",
        "image/webp" => "webp",
        _ => return None,
    };
    let bytes = base64::engine::general_purpose::STANDARD.decode(data.trim()).ok()?;
    let name = format!("picture{n}.{ext}");
    std::fs::write(dir.join(&name), bytes).ok()?;
    Some(name)
}

fn html_attr(s: &str) -> String {
    s.replace('&', "&amp;").replace('"', "&quot;").replace('<', "&lt;")
}

/// A local path as a file URL Qt can load (spaces allowed; '%', '#' and '?' escaped).
pub fn file_url(path: &Path) -> String {
    let p = path.display().to_string().replace('\\', "/").replace('%', "%25").replace('#', "%23").replace('?', "%3F");
    if p.starts_with('/') { format!("file://{p}") } else { format!("file:///{p}") }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn kinds() {
        assert_eq!(kind_of("A.PDF"), "pdf");
        assert_eq!(kind_of("x.jpeg"), "image");
        assert_eq!(kind_of("Trip notes.md"), "markdown");
        assert_eq!(kind_of("noext"), "other");
    }

    #[test]
    fn markdown_with_embedded_picture() {
        let dir = std::env::temp_dir().join("caving_preview_test");
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(&dir).unwrap();
        // A 1x1 PNG.
        let png = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==";
        let md = format!("# Route *one*\n\nText **bold**.\n\n![Picture, page 2](data:image/png;base64,{png})\n\n### Rigging\n");
        let (html, toc) = markdown_to_html(&md, &dir);
        assert_eq!(toc, [Heading { level: 1, title: "Route one".into() }, Heading { level: 3, title: "Rigging".into() }]);
        assert!(html.contains("<img src=\"picture1.png\" width=\"760\">"), "{html}");
        assert!(!html.contains("Picture, page 2"));
        assert!(html.contains("<strong>bold</strong>"));
        assert!(dir.join("picture1.png").exists());
    }

    #[test]
    fn image_sizes() {
        let dir = std::env::temp_dir().join("caving_preview_info");
        std::fs::create_dir_all(&dir).unwrap();
        let png = base64::engine::general_purpose::STANDARD
            .decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==")
            .unwrap();
        std::fs::write(dir.join("a.png"), png).unwrap();
        assert_eq!(image_info(&dir.join("a.png")).unwrap(), serde_json::json!({"w": 1, "h": 1, "quarter": 0}));
        assert!(image_info(&dir.join("missing.png")).is_none());
    }

    #[test]
    fn urls() {
        if cfg!(windows) {
            assert_eq!(file_url(Path::new(r"C:\Temp\a b#1.pdf")), "file:///C:/Temp/a b%231.pdf");
        }
    }
}
