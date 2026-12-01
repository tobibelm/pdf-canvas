#!/usr/bin/env python3
"""Beweis: pro Seite unterschiedlich verbreitern, gemischt in EINEM PDF.

Seite 1 bleibt A4 (kein Rand), Seite 2 bekommt +210 mm (A3 quer),
Seite 3 bekommt +110 mm (nur ein schmaler Rechenrand).
"""
from io import BytesIO
from pathlib import Path

import matplotlib
matplotlib.use("Agg")
import matplotlib.pyplot as plt
import matplotlib.image as mpimg
from pypdf import PdfReader, PdfWriter
from reportlab.pdfgen import canvas

SRC = Path(__file__).resolve().parent.parent / "docs/screenshots/Beispiel-Skript.pdf"
OUT = Path("out")
MM = 72 / 25.4
EXTRA = {0: 0.0, 1: 210 * MM, 2: 110 * MM}      # Seite -> zusaetzliche Breite in pt


def overlay(w: float, h: float, extra: float) -> bytes:
    buf = BytesIO()
    c = canvas.Canvas(buf, pagesize=(w + extra, h))
    c.setStrokeColorRGB(0.72, 0.72, 0.72)
    c.setLineWidth(0.4)
    c.setDash(3, 4)
    c.line(w, 0, w, h)
    c.setDash()
    c.setStrokeColorRGB(0.05, 0.2, 0.75)
    c.setLineWidth(2.0)
    x = w + 14
    p = c.beginPath()
    p.moveTo(x, h - 120)
    p.curveTo(x + extra * 0.25, h - 90, x + extra * 0.5, h - 140, x + extra * 0.8, h - 110)
    c.drawPath(p)
    c.setFillGray(0.4)
    c.setFont("Helvetica-Bold", 9)
    c.drawString(x, h - 70, f"Rand: +{extra/MM:.0f} mm")
    c.showPage()
    c.save()
    return buf.getvalue()


def main() -> None:
    OUT.mkdir(exist_ok=True)
    reader = PdfReader(str(SRC))
    writer = PdfWriter()
    for i in range(3):
        page = reader.pages[i]
        w, h = float(page.mediabox.width), float(page.mediabox.height)
        extra = EXTRA[i]
        if extra:
            page.mediabox.upper_right = (w + extra, h)
            page.cropbox.upper_right = (w + extra, h)
            page.merge_page(PdfReader(BytesIO(overlay(w, h, extra))).pages[0])
        writer.add_page(page)
    dst = OUT / "gemischte-seitenbreiten.pdf"
    with open(dst, "wb") as f:
        writer.write(f)

    chk = PdfReader(str(dst))
    for i, p in enumerate(chk.pages):
        m = p.mediabox
        print(f"Seite {i+1}: {float(m.width)/MM:6.1f} x {float(m.height)/MM:6.1f} mm")
    print("Datei:", dst, f"({dst.stat().st_size/1024:.0f} kB)")

    imgs = []
    for i in range(3):
        base = f"out/mix-s{i+1}"
        import subprocess
        subprocess.run(["pdftoppm", "-r", "80", "-png", "-f", str(i + 1), "-l", str(i + 1),
                        "-singlefile", str(dst), base], check=True)
        imgs.append(mpimg.imread(base + ".png"))

    widths = [float(p.mediabox.width) for p in chk.pages]
    fig, axes = plt.subplots(1, 3, figsize=(15, 5.2), dpi=110,
                             gridspec_kw={"width_ratios": widths})
    titles = ["Seite 1: A4 (nicht verbreitert)", "Seite 2: +210 mm = A3 quer",
              "Seite 3: +110 mm (schmaler Rechenrand)"]
    for a, img, t in zip(axes, imgs, titles):
        a.imshow(img)
        a.set_title(t, fontsize=10.5)
        a.axis("off")
    fig.suptitle("Drei Seiten, drei Breiten - ein PDF, ein Viewer",
                 fontsize=13, fontweight="bold")
    plt.tight_layout()
    plt.savefig(OUT / "gemischte-seitenbreiten.png", bbox_inches="tight", facecolor="white")
    print("out/gemischte-seitenbreiten.png")


if __name__ == "__main__":
    main()
