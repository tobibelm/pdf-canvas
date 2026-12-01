#!/usr/bin/env python3
"""Skript durch die Seitenverbreiterung + massstabsgetreuer Vergleich.

Quelle: docs/screenshots/Beispiel-Skript.pdf, Seite 2 (A4, 210x297)
Ziel:   A3 quer (420x297): Skript bleibt links, rechte Haelfte = Aufgabenrand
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
PAGE = 1
OUT = Path("out")
MM = 72 / 25.4


def overlay(w: float, h: float, margin: float) -> bytes:
    """Handschrift im neuen Rand - reine Vektorstriche, Groesse an Seitenhoehe angepasst."""
    buf = BytesIO()
    c = canvas.Canvas(buf, pagesize=(w + margin, h))
    x = w + 20                      # Anfang Rand
    s = h / 842.0                   # Skalierung relativ zu A4-Hoehe
    sx = margin / 595.0 * 1.6       # Randinhalt darf den Rand ausfuellen
    blue, red = (0.05, 0.2, 0.75), (0.75, 0.1, 0.1)

    # Kopfzeile im Rand
    c.setStrokeColorRGB(0.72, 0.72, 0.72)
    c.setLineWidth(0.4)
    c.setDash(3, 4)
    c.line(w, 0, w, h)              # Trennlinie Original | Rand
    c.setDash()
    c.setFillGray(0.4)
    c.setFont("Helvetica-Bold", 9 * s)
    c.drawString(x, h - 62 * s, "Aufgabe 4  (Zugversuch)")

    # Handschrift: Krafteinleitung skizziert
    c.setStrokeColorRGB(*blue)
    c.setLineWidth(1.7 * s)
    p = c.beginPath()
    p.moveTo(x + 6, h - 120 * s)
    p.curveTo(x + 40, h - 100 * s, x + 70, h - 140 * s, x + 105, h - 115 * s)
    c.drawPath(p)

    # Rechenweg (Polyline wie mit Stift gezogen)
    p = c.beginPath()
    p.moveTo(x + 6, h - 175 * s)
    for dx, dy in [(45, 22), (80, -10), (120, 16), (160, -14), (200, 6)]:
        p.lineTo(x + dx * sx, h - 175 * s + dy * s)
    c.drawPath(p)

    # rote Markierung darunter
    c.setStrokeColorRGB(*red)
    c.setLineWidth(2.3 * s)
    c.line(x + 6, h - 195 * s, x + 200 * sx, h - 197 * s)

    # Spannungs-Dehnungs-Skizze
    c.setStrokeColorRGB(0.15, 0.15, 0.15)
    c.setLineWidth(1.0 * s)
    c.line(x + 10, h - 320 * s, x + 10, h - 240 * s)        # y-Achse
    c.line(x + 10, h - 320 * s, x + 215 * sx, h - 320 * s)  # x-Achse
    c.setStrokeColorRGB(*blue)
    c.setLineWidth(1.8 * s)
    p = c.beginPath()
    p.moveTo(x + 10, h - 320 * s)
    p.curveTo(x + 70 * sx, h - 250 * s, x + 130 * sx, h - 300 * s, x + 155 * sx, h - 290 * s)
    p.curveTo(x + 195 * sx, h - 280 * s, x + 235 * sx, h - 305 * s, x + 260 * sx, h - 300 * s)
    c.drawPath(p)

    # Loesungskasten
    c.setStrokeColorRGB(*blue)
    c.setLineWidth(1.1 * s)
    c.rect(x + 6, h - 430 * s, 250 * sx, 62 * s, stroke=1, fill=0)
    c.setFillGray(0.15)
    c.setFont("Helvetica-Oblique", 9 * s)
    c.drawString(x + 14, h - 400 * s, "R_p0,2 aus Diagramm: 235 N/mm^2")
    c.drawString(x + 14, h - 418 * s, "A_0 = pi/4 * (10mm)^2 = 78,5 mm^2")
    c.drawString(x + 14, h - 432 * s, "-> F = 18,4 kN")

    # Randnotiz unten
    c.setFillGray(0.35)
    c.setFont("Helvetica", 8.2 * s)
    c.drawString(x, h - 470 * s, "rechnen + nachschlagen, direkt neben der Folie")
    c.showPage()
    c.save()
    return buf.getvalue()


def main() -> None:
    OUT.mkdir(exist_ok=True)
    reader = PdfReader(str(SRC))
    page = reader.pages[PAGE]
    w, h = float(page.mediabox.width), float(page.mediabox.height)
    margin = w                                  # A4 -> A3 quer

    writer = PdfWriter()
    page.mediabox.upper_right = (w + margin, h)
    page.cropbox.upper_right = (w + margin, h)
    page.merge_page(PdfReader(BytesIO(overlay(w, h, margin))).pages[0])
    writer.add_page(page)
    dst = OUT / "skript-mit-breitem-rand.pdf"
    with open(dst, "wb") as f:
        writer.write(f)

    m = PdfReader(str(dst)).pages[0].mediabox
    print(f"{SRC.name} S.{PAGE+1}: {w/MM:.0f}x{h/MM:.0f} mm  ->  "
          f"{float(m.width)/MM:.0f}x{float(m.height)/MM:.0f} mm   ({dst})")
    print(f"Dateigroesse: {dst.stat().st_size/1024:.0f} kB (Original "
          f"{SRC.stat().st_size/1024/1024:.1f} MB / {len(reader.pages)} Seiten)")

    # Vergleichsbild, massstabsgetreu: links A4, rechts A3 quer
    import subprocess
    subprocess.run(["pdftoppm", "-r", "100", "-png", "-f", str(PAGE + 1), "-l", str(PAGE + 1),
                    "-singlefile", str(SRC), "out/vgl-original"], check=True)
    subprocess.run(["pdftoppm", "-r", "100", "-png", "-singlefile", str(dst),
                    "out/vgl-mit-rand"], check=True)

    fig, (a1, a2) = plt.subplots(1, 2, figsize=(15, 6.4), dpi=110,
                                 gridspec_kw={"width_ratios": [w, w + margin]})
    a1.imshow(mpimg.imread("out/vgl-original.png"))
    a2.imshow(mpimg.imread("out/vgl-mit-rand.png"))
    for a, t in ((a1, "vorher: 210 x 297 mm\nkein Platz fur Aufgaben"),
                 (a2, "nachher: 420 x 297 mm (A3 quer)\nSkript unverandert links, Handschrift rechts")):
        a.set_title(t, fontsize=11)
        a.axis("off")
    fig.suptitle("Skript, Seite 2 - durch die App verbreitert",
                 fontsize=13, fontweight="bold")
    plt.tight_layout()
    plt.savefig(OUT / "vergleich-echtes-skript.png", bbox_inches="tight", facecolor="white")
    print("out/vergleich-echtes-skript.png")


if __name__ == "__main__":
    main()
