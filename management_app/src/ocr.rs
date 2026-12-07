//! Finding the text in an image or PDF, with where each word is, so documents can be searched.
//!
//! - **PDF pages** use their own text (`pdftotext -bbox`) when they have some. Pages without any,
//!   such as scanned surveys, are rendered at 300 dpi (`pdftoppm`) and read with Tesseract.
//! - **Images** are read with Tesseract. Its "sparse text" mode suits surveys, where labels are
//!   scattered over a drawing rather than set in paragraphs.
//!
//! Positions are fractions of the page as it's shown (EXIF rotation applied), like rigging topo
//! markers. Needs Tesseract (and poppler for PDFs) installed on the PC.

use std::path::{Path, PathBuf};
use std::process::Command;

#[derive(Debug, Clone, PartialEq)]
pub struct Word {
    /// 1 = first page.
    pub page: u32,
    pub x: f64,
    pub y: f64,
    pub w: f64,
    pub h: f64,
    pub text: String,
}

/// Tesseract's confidence (0-100) below which a word is dropped: on a survey, low-confidence
/// "words" are mostly bits of the drawing.
const MIN_CONFIDENCE: f64 = 60.0;
/// Resolution PDF pages without text are rendered at for Tesseract.
const PDF_DPI: u32 = 300;

/// One word per line: `page x y w h word`.
pub fn encode(words: &[Word]) -> String {
    words
        .iter()
        .map(|w| format!("{} {:.5} {:.5} {:.5} {:.5} {}\n", w.page, w.x, w.y, w.w, w.h, w.text))
        .collect()
}

/// Reads [encode]'s format; bad lines are skipped.
pub fn decode(s: &str) -> Vec<Word> {
    s.lines()
        .filter_map(|l| {
            let mut p = l.trim_end_matches('\r').splitn(6, ' ');
            let page = p.next()?.parse().ok()?;
            let mut n = || p.next()?.parse::<f64>().ok();
            let (x, y, w, h) = (n()?, n()?, n()?, n()?);
            let text = p.next()?.trim().to_string();
            (!text.is_empty()).then_some(Word { page, x, y, w, h, text })
        })
        .collect()
}

/// Words that count: some letter or digit, nothing that would break a line.
fn keep(text: &str) -> Option<String> {
    let t: String = text.split_whitespace().collect::<Vec<_>>().join(" ");
    t.chars().any(char::is_alphanumeric).then_some(t)
}

/// Parses `tesseract … tsv` output for one page.
pub fn parse_tsv(tsv: &str, page: u32) -> Vec<Word> {
    let mut size = None;
    let mut words = Vec::new();
    for line in tsv.lines() {
        let f: Vec<&str> = line.trim_end_matches('\r').split('\t').collect();
        if f.len() < 12 {
            continue;
        }
        let num = |i: usize| f[i].trim().parse::<f64>().ok();
        match f[0] {
            // The page: its size in pixels.
            "1" => size = num(8).zip(num(9)),
            "5" => {
                let (Some((pw, ph)), Some(conf)) = (size, num(10)) else { continue };
                if conf < MIN_CONFIDENCE || pw <= 0.0 || ph <= 0.0 {
                    continue;
                }
                let (Some(l), Some(t), Some(w), Some(h)) = (num(6), num(7), num(8), num(9)) else { continue };
                if let Some(text) = keep(f[11]) {
                    words.push(Word { page, x: l / pw, y: t / ph, w: w / pw, h: h / ph, text });
                }
            }
            _ => {}
        }
    }
    words
}

/// Parses `pdftotext -bbox` output: per page, its words (positions in points → fractions).
pub fn parse_pdftotext(xhtml: &str) -> Result<Vec<Vec<Word>>, String> {
    let opts = roxmltree::ParsingOptions { allow_dtd: true, ..Default::default() };
    let doc = roxmltree::Document::parse_with_options(xhtml, opts).map_err(|e| format!("Couldn't read pdftotext's output: {e}"))?;
    let num = |n: roxmltree::Node, a: &str| n.attribute(a).and_then(|v| v.parse::<f64>().ok()).unwrap_or(0.0);
    let mut pages = Vec::new();
    for (i, page) in doc.descendants().filter(|n| n.has_tag_name("page")).enumerate() {
        let (pw, ph) = (num(page, "width"), num(page, "height"));
        let mut words = Vec::new();
        if pw > 0.0 && ph > 0.0 {
            for w in page.descendants().filter(|n| n.has_tag_name("word")) {
                let Some(text) = w.text().and_then(keep) else { continue };
                let (x0, y0, x1, y1) = (num(w, "xMin"), num(w, "yMin"), num(w, "xMax"), num(w, "yMax"));
                words.push(Word { page: i as u32 + 1, x: x0 / pw, y: y0 / ph, w: (x1 - x0) / pw, h: (y1 - y0) / ph, text });
            }
        }
        pages.push(words);
    }
    Ok(pages)
}

/// Turns positions on the stored image into positions on the upright one, `quarter` being the
/// clockwise turn that shows it upright (EXIF orientation).
pub fn turn(words: &mut [Word], quarter: u32) {
    for w in words {
        let (x, y, ww, hh) = (w.x, w.y, w.w, w.h);
        (w.x, w.y, w.w, w.h) = match quarter {
            90 => (1.0 - y - hh, x, hh, ww),
            180 => (1.0 - x - ww, 1.0 - y - hh, ww, hh),
            270 => (y, 1.0 - x - ww, hh, ww),
            _ => continue,
        };
    }
}

/// Finds a tool on PATH, or where its Windows installer puts it.
fn tool(name: &str) -> Option<PathBuf> {
    let exe = if cfg!(windows) { format!("{name}.exe") } else { name.to_string() };
    let on_path = std::env::var_os("PATH").and_then(|p| std::env::split_paths(&p).map(|d| d.join(&exe)).find(|p| p.is_file()));
    on_path.or_else(|| {
        if !cfg!(windows) {
            return None;
        }
        let local = std::env::var_os("LOCALAPPDATA").map(PathBuf::from);
        [Some(PathBuf::from("C:/Program Files/Tesseract-OCR")), local.map(|l| l.join("Programs/Tesseract-OCR"))]
            .into_iter()
            .flatten()
            .map(|d| d.join(&exe))
            .find(|p| p.is_file())
    })
}

fn command(path: &Path) -> Command {
    #[allow(unused_mut)]
    let mut c = Command::new(path);
    #[cfg(windows)]
    {
        use std::os::windows::process::CommandExt;
        c.creation_flags(0x0800_0000);
    }
    c
}

fn run(mut c: Command, what: &str) -> Result<String, String> {
    let out = c.output().map_err(|e| format!("Couldn't run {what}: {e}"))?;
    if !out.status.success() {
        let err = String::from_utf8_lossy(&out.stderr);
        return Err(format!("{what} failed: {}", err.trim()));
    }
    Ok(String::from_utf8_lossy(&out.stdout).to_string())
}

fn tesseract() -> Result<PathBuf, String> {
    tool("tesseract").ok_or_else(|| {
        if cfg!(windows) {
            "Tesseract isn't installed. Install it from https://github.com/UB-Mannheim/tesseract/wiki, then try again.".into()
        } else {
            "Tesseract isn't installed. Install it (e.g. the tesseract and tesseract-data-eng packages), then try again.".into()
        }
    })
}

fn tesseract_version(t: &Path) -> String {
    let out = command(t).arg("--version").output().ok();
    let text = out.map(|o| String::from_utf8_lossy(&o.stdout).to_string() + &String::from_utf8_lossy(&o.stderr)).unwrap_or_default();
    text.lines().next().map(|l| l.trim().to_string()).filter(|l| !l.is_empty()).unwrap_or_else(|| "tesseract".into())
}

/// Reads one image with Tesseract (positions as fractions of the stored image).
fn read_image(t: &Path, image: &Path, page: u32) -> Result<Vec<Word>, String> {
    let mut c = command(t);
    c.arg(image).arg("stdout").args(["--psm", "11", "tsv"]);
    Ok(parse_tsv(&run(c, "Tesseract")?, page))
}

/// Finds the words in an image or PDF. Returns them and what found them (for `[ocr] source`).
pub fn recognise(path: &Path, kind: &str, log: &dyn Fn(String)) -> Result<(Vec<Word>, String), String> {
    match kind {
        "image" => {
            let t = tesseract()?;
            log("Reading the text with Tesseract (a big survey can take a minute or two)…".into());
            let quarter = crate::preview::image_info(path).and_then(|i| i["quarter"].as_u64()).unwrap_or(0) as u32;
            let words = read_any(&t, path, 1, quarter, log)?;
            Ok((words, tesseract_version(&t)))
        }
        "pdf" => {
            let pdftotext = tool("pdftotext").ok_or("pdftotext isn't installed. Install poppler (e.g. the poppler or poppler-utils package), then try again.")?;
            let mut c = command(&pdftotext);
            c.arg("-bbox").arg(path).arg("-");
            let pages = parse_pdftotext(&run(c, "pdftotext")?)?;
            let scanned: Vec<u32> = pages.iter().enumerate().filter(|(_, w)| w.is_empty()).map(|(i, _)| i as u32 + 1).collect();
            let mut words: Vec<Word> = pages.into_iter().flatten().collect();
            let mut sources = vec![];
            if !words.is_empty() {
                sources.push("PDF text".to_string());
            }
            if !scanned.is_empty() {
                let t = tesseract()?;
                let pdftoppm = tool("pdftoppm").ok_or("pdftoppm isn't installed. Install poppler, then try again.")?;
                let dir = std::env::temp_dir().join("caving_manager_ocr").join(format!("{}", std::process::id()));
                let _ = std::fs::remove_dir_all(&dir);
                std::fs::create_dir_all(&dir).map_err(|e| e.to_string())?;
                for (n, page) in scanned.iter().enumerate() {
                    log(format!("Reading page {page} with Tesseract ({} of {})…", n + 1, scanned.len()));
                    let prefix = dir.join(format!("page{page}"));
                    let mut c = command(&pdftoppm);
                    c.args(["-r", &PDF_DPI.to_string(), "-gray", "-png", "-singlefile", "-f", &page.to_string(), "-l", &page.to_string()])
                        .arg(path)
                        .arg(&prefix);
                    run(c, "pdftoppm")?;
                    let png = prefix.with_extension("png");
                    let found = read_any(&t, &png, *page, 0, log);
                    let _ = std::fs::remove_file(&png);
                    words.extend(found?);
                }
                let _ = std::fs::remove_dir_all(&dir);
                sources.push(tesseract_version(&t));
            }
            words.sort_by_key(|w| w.page);
            Ok((words, if sources.is_empty() { "PDF text".into() } else { sources.join(", ") }))
        }
        _ => Err("Text can only be found in images and PDFs".into()),
    }
}

/// The biggest image side Tesseract accepts.
const MAX_SIDE: usize = 32767;
/// Bigger images are read in tiles of about this many pixels a side…
const TILE: usize = 16000;
/// …overlapping by this much, so a word cut by one tile's edge is whole in its neighbour's.
const OVERLAP: usize = 800;

/// Reads an image with Tesseract, positions as fractions of the upright image (`quarter` being
/// the clockwise turn that shows it upright). Tesseract ignores EXIF orientation, can't read
/// sideways text, and refuses images over [MAX_SIDE] pixels a side, so a JPEG or PNG that's
/// stored sideways or is that big is decoded here and handed to it upright, in tiles if need be.
fn read_any(t: &Path, path: &Path, page: u32, quarter: u32, log: &dyn Fn(String)) -> Result<Vec<Word>, String> {
    let size = imagesize::size(path).map_err(|e| format!("Couldn't read the image's size: {e}"))?;
    let (uw, uh) = if quarter % 180 == 0 { (size.width, size.height) } else { (size.height, size.width) };
    let ext = path.extension().and_then(|e| e.to_str()).map(str::to_ascii_lowercase).unwrap_or_default();
    let decodable = matches!(ext.as_str(), "jpg" | "jpeg" | "png");
    let fits = uw <= MAX_SIDE && uh <= MAX_SIDE;
    if fits && (quarter == 0 || !decodable) {
        let mut w = read_image(t, path, page)?;
        turn(&mut w, quarter);
        return Ok(w);
    }
    if !decodable {
        return Err(format!(
            "The image is {uw} × {uh} pixels; Tesseract reads up to {MAX_SIDE} a side. Save it as a JPEG or PNG and try again."
        ));
    }
    let grey = if ext == "png" { grey_png(path)? } else { grey_jpeg(path)? };
    let (xs, ys) = (tiles(uw), tiles(uh));
    let n = xs.len() * ys.len();
    let tmp = std::env::temp_dir().join(format!("caving_manager_ocr_{}.pgm", std::process::id()));
    let mut words = Vec::new();
    for (j, &(oy0, oy1, py0, py1)) in ys.iter().enumerate() {
        for (i, &(ox0, ox1, px0, px1)) in xs.iter().enumerate() {
            if n > 1 {
                log(format!("Reading part {} of {n}…", j * xs.len() + i + 1));
            }
            let (tw, th) = (px1 - px0, py1 - py0);
            write_pgm(&grey, quarter, (px0, py0, tw, th), &tmp)?;
            let found = read_image(t, &tmp, page);
            let _ = std::fs::remove_file(&tmp);
            for mut w in found? {
                // Tile fractions → pixels on the upright image.
                let (x, y, ww, hh) = (px0 as f64 + w.x * tw as f64, py0 as f64 + w.y * th as f64, w.w * tw as f64, w.h * th as f64);
                // Each word once: from the tile whose own part holds its centre.
                let (cx, cy) = (x + ww / 2.0, y + hh / 2.0);
                if cx < ox0 as f64 || cx >= ox1 as f64 || cy < oy0 as f64 || cy >= oy1 as f64 {
                    continue;
                }
                (w.x, w.y, w.w, w.h) = (x / uw as f64, y / uh as f64, ww / uw as f64, hh / uh as f64);
                words.push(w);
            }
        }
    }
    Ok(words)
}

/// Splits `len` pixels into tiles: (own start, own end, padded start, padded end).
fn tiles(len: usize) -> Vec<(usize, usize, usize, usize)> {
    let n = if len <= MAX_SIDE { 1 } else { len.div_ceil(TILE) };
    (0..n)
        .map(|i| {
            let (a, b) = (i * len / n, (i + 1) * len / n);
            (a, b, a.saturating_sub(OVERLAP), (b + OVERLAP).min(len))
        })
        .collect()
}

/// A greyscale image as stored (before any EXIF turn), one byte a pixel.
struct Grey {
    w: usize,
    h: usize,
    px: Vec<u8>,
}

/// Decoding straight to grey keeps a 340 MP scan at about 340 MB in memory.
fn grey_jpeg(src: &Path) -> Result<Grey, String> {
    use zune_jpeg::zune_core::{bytestream::ZCursor, colorspace::ColorSpace, options::DecoderOptions};
    let data = std::fs::read(src).map_err(|e| format!("Couldn't read {}: {e}", src.display()))?;
    let opts = DecoderOptions::default()
        .jpeg_set_out_colorspace(ColorSpace::Luma)
        .set_max_width(1 << 17)
        .set_max_height(1 << 17);
    let mut dec = zune_jpeg::JpegDecoder::new_with_options(ZCursor::new(data.as_slice()), opts);
    let px = dec.decode().map_err(|e| format!("Couldn't decode the JPEG: {e:?}"))?;
    let info = dec.info().ok_or("Couldn't decode the JPEG")?;
    let (w, h) = (info.width as usize, info.height as usize);
    if px.len() != w * h {
        return Err("Couldn't decode the JPEG as greyscale".into());
    }
    Ok(Grey { w, h, px })
}

fn grey_png(src: &Path) -> Result<Grey, String> {
    use zune_png::zune_core::{bytestream::ZCursor, options::DecoderOptions, result::DecodingResult};
    let data = std::fs::read(src).map_err(|e| format!("Couldn't read {}: {e}", src.display()))?;
    let opts = DecoderOptions::default().png_set_strip_to_8bit(true).set_max_width(1 << 17).set_max_height(1 << 17);
    let mut dec = zune_png::PngDecoder::new_with_options(ZCursor::new(data.as_slice()), opts);
    let DecodingResult::U8(raw) = dec.decode().map_err(|e| format!("Couldn't decode the PNG: {e:?}"))? else {
        return Err("Couldn't decode the PNG as 8-bit".into());
    };
    let (w, h) = dec.dimensions().ok_or("Couldn't decode the PNG")?;
    let n = dec.colorspace().ok_or("Couldn't decode the PNG")?.num_components();
    if n == 0 || raw.len() != w * h * n {
        return Err("Couldn't decode the PNG".into());
    }
    let px = match n {
        1 => raw,
        2 => raw.chunks_exact(2).map(|p| p[0]).collect(),
        _ => raw
            .chunks_exact(n)
            .map(|p| ((p[0] as u32 * 299 + p[1] as u32 * 587 + p[2] as u32 * 114) / 1000) as u8)
            .collect(),
    };
    Ok(Grey { w, h, px })
}

/// Writes part of the upright image (`rect` = x, y, width, height on it) as a PGM, `quarter`
/// being the clockwise turn from the stored pixels to upright.
fn write_pgm(g: &Grey, quarter: u32, rect: (usize, usize, usize, usize), out: &Path) -> Result<(), String> {
    use std::io::Write;
    let (w, h) = (g.w, g.h);
    let (rx, ry, rw, rh) = rect;
    let file = std::fs::File::create(out).map_err(|e| e.to_string())?;
    let mut f = std::io::BufWriter::with_capacity(1 << 20, file);
    write!(f, "P5\n{rw} {rh}\n255\n").map_err(|e| e.to_string())?;
    let mut row = vec![0u8; rw];
    for oy in ry..ry + rh {
        for (i, px) in row.iter_mut().enumerate() {
            let ox = rx + i;
            // The stored pixel that lands at (ox, oy) once turned.
            let (x, y) = match quarter {
                90 => (oy, h - 1 - ox),
                180 => (w - 1 - ox, h - 1 - oy),
                270 => (w - 1 - oy, ox),
                _ => (ox, oy),
            };
            *px = g.px[y * w + x];
        }
        f.write_all(&row).map_err(|e| e.to_string())?;
    }
    f.flush().map_err(|e| e.to_string())
}

/// Today's date as YYYY-MM-DD (UTC).
pub fn today() -> String {
    let days = std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map(|d| d.as_secs() / 86400).unwrap_or(0) as i64;
    // Howard Hinnant's civil_from_days.
    let z = days + 719_468;
    let era = z.div_euclid(146_097);
    let doe = z - era * 146_097;
    let yoe = (doe - doe / 1460 + doe / 36_524 - doe / 146_096) / 365;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let d = doy - (153 * mp + 2) / 5 + 1;
    let m = if mp < 10 { mp + 3 } else { mp - 9 };
    let y = yoe + era * 400 + i64::from(m <= 2);
    format!("{y:04}-{m:02}-{d:02}")
}

#[cfg(test)]
mod tests {
    use super::*;

    /// 12x8 white-to-black gradients, top to bottom, saved as RGB.
    #[test]
    fn decodes_png_and_jpeg_to_grey() {
        let dir = Path::new(env!("CARGO_MANIFEST_DIR")).join("src/testdata");
        for g in [grey_png(&dir.join("grey-test.png")).unwrap(), grey_jpeg(&dir.join("grey-test.jpg")).unwrap()] {
            assert_eq!((g.w, g.h, g.px.len()), (12, 8, 96));
            let (top, bottom) = (g.px[5], g.px[7 * 12 + 5]);
            assert!(top > 200 && bottom < 55, "top {top}, bottom {bottom}");
        }
    }

    #[test]
    fn tiling() {
        assert_eq!(tiles(8895), [(0, 8895, 0, 8895)]);
        let t = tiles(38191);
        assert_eq!(t.len(), 3);
        assert_eq!((t[0].0, t[2].1), (0, 38191));
        for w in t.windows(2) {
            assert_eq!(w[0].1, w[1].0, "own parts meet");
        }
        assert!(t.iter().all(|&(_, _, a, b)| b - a <= MAX_SIDE));
    }

    #[test]
    fn round_trip() {
        let w = vec![
            Word { page: 1, x: 0.1, y: 0.2, w: 0.05, h: 0.01, text: "Lancaster".into() },
            Word { page: 2, x: 0.5, y: 0.5, w: 0.1, h: 0.02, text: "Bull Pot".into() },
        ];
        let s = encode(&w);
        assert_eq!(s.lines().next(), Some("1 0.10000 0.20000 0.05000 0.01000 Lancaster"));
        assert_eq!(decode(&s), w);
        assert_eq!(decode("junk\n1 a b c d e\n"), vec![]);
    }

    #[test]
    fn tsv() {
        let tsv = "level\tpage_num\tblock_num\tpar_num\tline_num\tword_num\tleft\ttop\twidth\theight\tconf\ttext\n\
                   1\t1\t0\t0\t0\t0\t0\t0\t1000\t500\t-1\t\n\
                   5\t1\t1\t1\t1\t1\t100\t50\t200\t25\t91.5\tLancaster\n\
                   5\t1\t1\t1\t1\t2\t300\t50\t100\t25\t30.0\tnoise\n\
                   5\t1\t1\t1\t1\t3\t300\t50\t100\t25\t95.0\t|—\n";
        assert_eq!(parse_tsv(tsv, 3), vec![Word { page: 3, x: 0.1, y: 0.1, w: 0.2, h: 0.05, text: "Lancaster".into() }]);
    }

    #[test]
    fn pdftotext() {
        let x = r#"<!DOCTYPE html PUBLIC "-//W3C//DTD XHTML 1.0 Transitional//EN" "http://www.w3.org/TR/xhtml1/DTD/xhtml1-transitional.dtd">
<html xmlns="http://www.w3.org/1999/xhtml"><head><title></title></head><body><doc>
  <page width="200.000000" height="100.000000">
    <word xMin="20.000000" yMin="10.000000" xMax="60.000000" yMax="20.000000">Cow&amp;Pot</word>
  </page>
  <page width="200.000000" height="100.000000">
  </page>
</doc></body></html>"#;
        let pages = parse_pdftotext(x).unwrap();
        assert_eq!(pages.len(), 2);
        assert_eq!(pages[0], vec![Word { page: 1, x: 0.1, y: 0.1, w: 0.2, h: 0.1, text: "Cow&Pot".into() }]);
        assert!(pages[1].is_empty());
    }

    #[test]
    fn turns() {
        // A box at the top left of the stored image.
        let w = Word { page: 1, x: 0.1, y: 0.2, w: 0.3, h: 0.1, text: "a".into() };
        let at = |q| {
            let mut v = vec![w.clone()];
            turn(&mut v, q);
            let r = &v[0];
            [r.x, r.y, r.w, r.h].map(|f| (f * 1000.0).round() / 1000.0)
        };
        assert_eq!(at(0), [0.1, 0.2, 0.3, 0.1]);
        // Turned clockwise, the top left goes to the top right.
        assert_eq!(at(90), [0.7, 0.1, 0.1, 0.3]);
        assert_eq!(at(180), [0.6, 0.7, 0.3, 0.1]);
        assert_eq!(at(270), [0.2, 0.6, 0.1, 0.3]);
    }

    #[test]
    fn dates() {
        let d = today();
        assert_eq!(d.len(), 10);
        assert!(d.starts_with("20"), "{d}");
    }

    /// Finds the text in real files: CAVING_OCR_TEST="a.pdf;b.jpg" cargo test real_files -- --ignored --nocapture
    #[test]
    #[ignore]
    fn real_files() {
        let files = std::env::var("CAVING_OCR_TEST").expect("set CAVING_OCR_TEST");
        for f in files.split(';') {
            let kind = crate::preview::kind_of(f);
            let start = std::time::Instant::now();
            let (words, source) = recognise(Path::new(f), kind, &|m| println!("  {m}")).unwrap();
            println!("{f}: {} words from {source} in {:.1}s", words.len(), start.elapsed().as_secs_f64());
            println!("  {}", words.iter().take(25).map(|w| w.text.as_str()).collect::<Vec<_>>().join(" "));
            assert!(!words.is_empty());
            assert!(words.iter().all(|w| (0.0..=1.0).contains(&w.x) && (0.0..=1.0).contains(&w.y)));
        }
    }
}
