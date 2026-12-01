#!/usr/bin/env python3
"""POC: PDF-Seite nach rechts verbreitern und im neuen Rand vektoriell schreiben.

Beweist die Kernidee von pdf-canvas:
  1. MediaBox/CropBox wachsen nach rechts -> Platz fuer Aufgaben neben dem Skript
  2. Originalinhalt bleibt unveraendert links
  3. Handschrift/Striche werden als PDF-Pfadoperatoren geschrieben -> Vektor, kein Bitmap
  4. Ergebnis bleibt ein 100% normales PDF (jeder PC-Viewer zeigt es)

Lauf: python3 seitenrand.py
"""
from io import BytesIO

from pypdf import PdfReader, PdfWriter
from reportlab.lib.pagesizes import A4
from reportlab.pdfgen import canvas

W, H = A4                      # 595.28 x 841.89 pt
MARGIN = 90 * 72 / 25.4        # 90 mm rechter Rand in pt  (~255 pt)
OUT = "out/"


def make_skript_page(path: str) -> None:
    """Fake-Skriptseite: Textzeilen + Formelblock, reines A4."""
    c = canvas.Canvas(path, pagesize=A4)
    c.setFont("Helvetica-Bold", 16)
    c.drawString(60, H - 70, "KTM Skript - Seite 12")
    c.setFont("Helvetica", 9)
    y = H - 110
    for i in range(34):                       # Textzeilen als graue Balken
        c.setFillGray(0.35)
        c.rect(60, y, 470 - (i % 5) * 22, 5, stroke=0, fill=1)
        y -= 18
    c.setFillGray(0.9)                        # Formelblock
    c.rect(60, 120, 470, 90, stroke=0, fill=1)
    c.setFillGray(0.1)
    c.setFont("Helvetica-Oblique", 11)
    c.drawString(80, 175, "u(t) = R*i(t) + L*di/dt + 1/C * INT i dt")
    c.drawString(80, 140, "Bode-Diagramm: 20*log|G(jw)|  ,  phi = arg G(jw)")
    c.showPage()
    c.save()


def make_rand_overlay(margin: float) -> bytes:
    """Overlay in Groesse der verbreiterten Seite: Handschrift im rechten Rand.

    Alles hier sind Vektorstriche (Bezier/Polygon) - genau das, was ein
    Stylus-Editor als Stroke-Liste speichern und als Pfad exportieren wuerde.
    """
    buf = BytesIO()
    c = canvas.Canvas(buf, pagesize=(W + margin, H))
    x0 = W + 14                               # Rand beginnt rechts der Seite

    c.setFont("Helvetica-Bold", 9)
    c.setFillGray(0.35)
    c.drawString(x0, H - 60, "Aufgabe 3")

    # "Handschrift" 1: Integral, blau, per Bezier
    p = c.beginPath()
    p.moveTo(x0 + 4, 600)
    p.curveTo(x0 + 30, 640, x0 + 40, 570, x0 + 62, 615)
    c.setStrokeColorRGB(0.05, 0.2, 0.75)
    c.setLineWidth(1.6)
    c.drawPath(p)

    # "Handschrift" 2: Rechenweg als Polyline
    p = c.beginPath()
    p.moveTo(x0 + 6, 560)
    for i, (dx, dy) in enumerate([(30, 25), (55, -8), (85, 18), (110, -14), (140, 10)]):
        p.lineTo(x0 + dx, 560 + dy)
    c.drawPath(p)

    # Unterstreichung in rot (wichtig-Markierung)
    c.setStrokeColorRGB(0.8, 0.1, 0.1)
    c.setLineWidth(2.2)
    c.line(x0 + 6, 545, x0 + 150, 543)

    # Kasten: Loesung eingerahmt
    c.setStrokeColorRGB(0.05, 0.2, 0.75)
    c.setLineWidth(1.0)
    c.rect(x0 + 4, 300, 170, 60, stroke=1, fill=0)
    c.setFillGray(0.15)
    c.setFont("Helvetica-Oblique", 8)
    c.drawString(x0 + 12, 340, "U_2 = 230V * (R2/(R1+R2))")
    c.drawString(x0 + 12, 322, "    = 230 * (4k7/9k4) = 115V")

    # Rand-Trennlinie: zeigt, wo die Originalseite aufhoert
    c.setStrokeColorRGB(0.75, 0.75, 0.75)
    c.setLineWidth(0.4)
    c.setDash(3, 4)
    c.line(W, 0, W, H)
    c.showPage()
    c.save()
    return buf.getvalue()


def widen(src: str, dst: str, margin: float) -> None:
    reader = PdfReader(src)
    writer = PdfWriter()
    for page in reader.pages:
        r = page.mediabox
        page.mediabox.upper_right = (float(r.width) + margin, float(r.height))
        page.cropbox.upper_right = (float(r.width) + margin, float(r.height))
        overlay = PdfReader(BytesIO(make_rand_overlay(margin))).pages[0]
        page.merge_page(overlay)          # Striche kommen als Content-Stream dazu
        writer.add_page(page)
    with open(dst, "wb") as f:
        writer.write(f)


if __name__ == "__main__":
    make_skript_page(OUT + "skript-original.pdf")
    widen(OUT + "skript-original.pdf", OUT + "skript-mit-rand.pdf", MARGIN)
    print(f"Rand: {MARGIN:.1f} pt = 90 mm")
    for f in ("skript-original.pdf", "skript-mit-rand.pdf"):
        p = PdfReader(OUT + f).pages[0]
        m = p.mediabox
        print(f"{f:24s} MediaBox {float(m.width):7.1f} x {float(m.height):6.1f} pt "
              f"({float(m.width)/72*25.4:5.1f} x {float(m.height)/72*25.4:5.1f} mm)")
