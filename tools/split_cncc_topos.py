# Splits the CNCC combined rigging topo PDF into one file per cave.
# Usage: python split_cncc_topos.py "CNCC Rigging Topos.pdf" <out_dir> <ease_gill_dir>
# Needs: pip install pypdf, and pdftotext (poppler) on PATH.
import re, subprocess, sys, os
from pypdf import PdfReader, PdfWriter
src, out_all, out_eg = sys.argv[1], sys.argv[2], sys.argv[3]
EASE_GILL = ["county pot", "cow pot", "lancaster hole", "pool sink", "sylvester pot",
             "top sink", "wretched rabbit", "hall of the mountain king", "boundary pot", "borehole"]

def first_line(p):
    t = subprocess.run(["pdftotext", "-f", str(p), "-l", str(p), "-layout", src, "-"],
                       capture_output=True, text=True, encoding="utf-8", errors="replace").stdout
    return next((l.strip() for l in t.splitlines() if l.strip()), "")

reader = PdfReader(src)
groups, carry = [], []
for p in range(3, len(reader.pages) + 1):
    fl = first_line(p)
    if p == 3:
        groups.append(["CNCC Safety Information", [p]]); continue
    if "pull-through" in fl.lower() or fl.lower().startswith("important safety information"):
        carry.append(p); continue                       # belongs to the next cave
    if carry and fl.startswith("Rigging locked-off"):
        carry.append(p); continue
    if "Version:" in fl:
        title = re.split(r"\s{3,}|Version:", fl)[0].strip()
        base = re.sub(r"\s*\(.*\)$|\s+Notes$", "", title).strip()
        if groups and groups[-1][0] == base:              # Large Pot sections, Marble Sink notes
            groups[-1][1] += carry + [p]
        else:
            groups.append([base, carry + [p]])
        carry = []
    else:
        groups[-1][1].append(p)

os.makedirs(out_all, exist_ok=True); os.makedirs(out_eg, exist_ok=True)
for title, pages in groups:
    name = re.sub(r'[\/:*?"<>|]', "", title.replace(" / ", " & ")).strip()
    eg = any(k in title.lower() for k in EASE_GILL)
    path = os.path.join(out_eg, f"Rigging Topo - {name}.pdf") if eg else os.path.join(out_all, f"{name}.pdf")
    w = PdfWriter()
    for p in pages: w.add_page(reader.pages[p - 1])
    with open(path, "wb") as f: w.write(f)
    print(("EG " if eg else "   ") + f"{pages[0]:>3}-{pages[-1]:<3} {os.path.basename(path)}")
print(len(groups), "files")
