"""Converts a PDF route description into a mobile-friendly Markdown document.

The text is reflowed (so it wraps on a phone instead of needing zoom and pan), headings are
detected from font size and weight (the caving app builds its Contents menu from them), and
pictures are embedded in the file as data URIs, so the result is a single self-contained .md
file that can be moved, renamed or uploaded like any other.

Usage:  python pdf_to_mobile.py input.pdf [output.md] [--max-image-width 2400]
Needs:  pip install pymupdf
"""
import argparse
import base64
import collections
import os
import re
import sys

import pymupdf

# Symbol / Wingdings private-use characters commonly used for bullets and arrows.
PUA = {"": "•", "": "▪", "": "➢", "": "→", "": "✓", "": "-", "": "❖"}
BULLETS = "•▪➢→❖✓-–"
FOOTER_MARGIN = 60  # pt from the top/bottom treated as header/footer area


def clean(text):
    text = "".join(PUA.get(c, "" if "" <= c <= "" else c) for c in text)
    # Fonts without a Unicode map turn curly quotes and apostrophes into U+FFFD.
    return text.replace("�", "'").replace(" ", " ")


def is_bold(span):
    return bool(span["flags"] & 16) or "bold" in span["font"].lower()


def md_escape(text):
    # Only escape what would accidentally start Markdown syntax.
    text = re.sub(r"([*_`\\])", r"\\\1", text)
    return re.sub(r"^(\s*)([#>]|\d+\.)", r"\1\\\2", text)


class Line:
    def __init__(self, line):
        self.spans = [s for s in line["spans"] if clean(s["text"])]
        self.bbox = pymupdf.Rect(line["bbox"])
        self.text = clean("".join(s["text"] for s in self.spans)).strip()
        main = max(self.spans, key=lambda s: len(s["text"].strip()), default=None)
        self.size = round(main["size"], 1) if main else 0
        visible = [s for s in self.spans if s["text"].strip()]
        self.all_bold = bool(visible) and all(is_bold(s) for s in visible)

    def markdown(self):
        """Line text with inline **bold** runs."""
        out, run, run_bold = [], "", None
        for s in self.spans:
            t = clean(s["text"])
            b = is_bold(s) and t.strip() != ""
            if run_bold is None or b == run_bold or not t.strip():
                run += t
                run_bold = b if run_bold is None or t.strip() else run_bold
            else:
                out.append((run, run_bold))
                run, run_bold = t, b
        if run:
            out.append((run, run_bold))
        parts = []
        for t, b in out:
            lead, core, trail = re.match(r"^(\s*)(.*?)(\s*)$", t, re.S).groups()
            core = md_escape(core)
            parts.append(lead + (f"**{core}**" if b and core else core) + trail)
        return "".join(parts).strip()


def body_size(doc):
    sizes = collections.Counter()
    for page in doc:
        for b in page.get_text("dict")["blocks"]:
            for l in b.get("lines", []):
                for s in l["spans"]:
                    sizes[round(s["size"], 1)] += len(s["text"].strip())
    return sizes.most_common(1)[0][0] if sizes else 10


def left_edge(doc):
    """The usual x position where body text starts."""
    xs = collections.Counter()
    for page in doc:
        for b in page.get_text("dict")["blocks"]:
            for l in b.get("lines", []):
                xs[round(l["bbox"][0])] += 1
    return xs.most_common(1)[0][0] if xs else 0


def repeated_lines(doc):
    """Text that appears in the header/footer area of most pages (titles, dates, licences)."""
    seen = collections.Counter()
    for page in doc:
        h = page.rect.height
        texts = set()
        for b in page.get_text("dict")["blocks"]:
            for l in b.get("lines", []):
                y0, y1 = l["bbox"][1], l["bbox"][3]
                if y1 < FOOTER_MARGIN or y0 > h - FOOTER_MARGIN:
                    t = clean("".join(s["text"] for s in l["spans"])).strip()
                    if t:
                        texts.add(re.sub(r"\d+", "#", t))
        seen.update(texts)
    return {t for t, n in seen.items() if n >= max(2, doc.page_count // 2)}


def heading_level(line, body):
    if not line.text or len(line.text) > 120:
        return 0
    if line.size >= body * 1.6:
        return 1
    if line.size >= body * 1.35:
        return 2
    if line.size >= body * 1.15 and line.all_bold:
        return 3
    # Short bold line at body size, like "Rigging:" or "Description:".
    if line.all_bold and abs(line.size - body) < 0.6 and len(line.text) <= 70 and line.text.endswith(":"):
        return 3
    return 0


def image_regions(page, min_side=40):
    """Rectangles of pictures: embedded images (adjacent strips merged) and large drawings."""
    h = page.rect.height
    rects = []
    for b in page.get_text("dict")["blocks"]:
        if b["type"] == 1:
            r = pymupdf.Rect(b["bbox"])
            if r.width >= min_side and r.height >= min_side / 2 and r.y0 < h - FOOTER_MARGIN:
                rects.append(r)
    try:
        for r in page.cluster_drawings():
            if r.width >= 100 and r.height >= 100 and r.y0 < h - FOOTER_MARGIN:
                rects.append(pymupdf.Rect(r))
    except Exception:
        pass
    # Merge touching or overlapping rectangles (e.g. a map split into horizontal strips).
    merged = True
    while merged:
        merged = False
        out = []
        for r in rects:
            for i, o in enumerate(out):
                if (r + (-3, -3, 3, 3)).intersects(o):
                    out[i] = o | r
                    merged = True
                    break
            else:
                out.append(r)
        rects = out
    return sorted(rects, key=lambda r: (r.y0, r.x0))


def render_image(page, rect, max_width):
    # Native resolution of the embedded images where possible, capped for file size.
    zoom = 4.0
    for img in page.get_images(full=True):
        try:
            for r in page.get_image_rects(img[0]):
                if r.intersects(rect) and r.width > 0:
                    zoom = max(zoom, img[2] / r.width)
        except Exception:
            pass
    zoom = min(zoom, max_width / max(rect.width, 1), 8.0)
    pix = page.get_pixmap(matrix=pymupdf.Matrix(zoom, zoom), clip=rect, alpha=False)
    jpg = pix.tobytes("jpeg", jpg_quality=82)
    png = pix.tobytes("png")
    data, mime = (png, "image/png") if len(png) < len(jpg) else (jpg, "image/jpeg")
    return f"data:{mime};base64,{base64.b64encode(data).decode()}", pix.width, pix.height


def convert(path, max_width=2400):
    doc = pymupdf.open(path)
    body = body_size(doc)
    left_margin = left_edge(doc)
    repeated = repeated_lines(doc)
    blocks_out = []  # list of (kind, text)
    stats = collections.Counter()

    for page in doc:
        h = page.rect.height
        pictures = image_regions(page)
        stats["images"] += len(pictures)
        pending = list(pictures)
        page_items = []

        for b in page.get_text("dict", sort=True)["blocks"]:
            if b["type"] != 0:
                continue
            lines = [Line(l) for l in b["lines"]]
            lines = [l for l in lines if l.text]
            # Drop header/footer furniture and text that sits inside a picture (labels on a map).
            lines = [
                l for l in lines
                if not ((l.bbox.y1 < FOOTER_MARGIN or l.bbox.y0 > h - FOOTER_MARGIN)
                        and (re.sub(r"\d+", "#", l.text) in repeated or l.size < body - 0.4))
                and not any(p.contains(l.bbox) for p in pictures)
            ]
            if lines:
                page_items.append((lines[0].bbox.y0, "text", lines))
        for p in pending:
            page_items.append((p.y0, "image", p))
        page_items.sort(key=lambda it: it[0])

        for _, kind, item in page_items:
            if kind == "image":
                uri, w, hgt = render_image(page, item, max_width)
                blocks_out.append(("image", f"![Picture, page {page.number + 1}]({uri})"))
                continue
            para = []
            prev = None
            bullet_x = None  # a bullet glyph on its own line: the next line is a list item
            for l in item:
                if all(c in BULLETS + " " for c in l.text):
                    if para:
                        blocks_out.append(("para", para))
                        para = []
                    bullet_x = l.bbox.x0
                    continue
                level = heading_level(l, body)
                if level:
                    if para:
                        blocks_out.append(("para", para))
                        para = []
                    blocks_out.append(("heading", "#" * level + " " + md_escape(l.text.rstrip(":").strip())))
                    stats["headings"] += 1
                    prev = None
                    continue
                # A gap bigger than a line break starts a new paragraph.
                if prev is not None and l.bbox.y0 - prev.bbox.y1 > max(prev.bbox.height, 6) * 0.9:
                    blocks_out.append(("para", para))
                    para = []
                if bullet_x is not None or (l.text[:1] in BULLETS and l.text[1:2] == " "):
                    if para:
                        blocks_out.append(("para", para))
                    x = bullet_x if bullet_x is not None else l.bbox.x0
                    para = [("bullet2" if x - left_margin > 20 else "bullet", l)]
                    bullet_x = None
                else:
                    para.append(("line", l))
                prev = l
            if para:
                blocks_out.append(("para", para))

    # Render paragraphs: join lines, undo hyphenation, mark side notes and bullets.
    md, last_para_open = [], False
    for kind, item in blocks_out:
        if kind != "para":
            md.append(item)
            last_para_open = False
            continue
        first_kind, first = item[0]
        text = ""
        for _, l in item:
            t = l.markdown()
            if text.endswith("-") and t[:1].islower():
                text = text[:-1] + t
            else:
                text = (text + " " + t).strip()
        if not text:
            continue
        smaller = all(l.size < body - 0.4 for _, l in item)
        text = re.sub(r"\s*(\\?-){4,}\s*", " — ", text)  # dot-leader dashes in contents lists
        if first_kind in ("bullet", "bullet2"):
            prefix = "  - " if first_kind == "bullet2" else "- "
            text = prefix + re.sub(r"^\\?[" + re.escape(BULLETS) + r"]\s*", "", text)
        elif smaller:
            text = "> " + text
        # A paragraph that continues from the previous page (no full stop, starts lower case).
        if last_para_open and md and text[:1].islower() and not md[-1].lstrip().startswith(("#", "!", "- ", ">")):
            md[-1] = md[-1] + " " + text
        else:
            md.append(text)
        last_para_open = not re.search(r"[.!?:)\"']\**$", text)
    title = next((m[2:] for m in md if m.startswith("# ")), os.path.splitext(os.path.basename(path))[0])
    return "\n\n".join(md) + "\n", title, stats


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("pdf")
    ap.add_argument("output", nargs="?")
    ap.add_argument("--max-image-width", type=int, default=2400)
    a = ap.parse_args()
    out = a.output or os.path.splitext(a.pdf)[0] + ".md"
    text, title, stats = convert(a.pdf, a.max_image_width)
    with open(out, "w", encoding="utf-8", newline="\n") as f:
        f.write(text)
    print(f"OK {out} | headings={stats['headings']} images={stats['images']} size={os.path.getsize(out)}")


if __name__ == "__main__":
    sys.exit(main())
