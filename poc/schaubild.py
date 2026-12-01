#!/usr/bin/env python3
"""Schaubild fuer pdf-canvas: warum die Seite breiter wird und nicht unendlich."""
import matplotlib
matplotlib.use("Agg")
import matplotlib.pyplot as plt
from matplotlib.patches import Rectangle, FancyArrow

GREY, INK, BLUE, RED, DIM = "0.35", "0.12", "#1240c4", "#c01818", "0.55"

fig, ax = plt.subplots(figsize=(13, 7.6), dpi=140)
ax.set_xlim(0, 13)
ax.set_ylim(0, 7.6)
ax.axis("off")


def skript_lines(x, y, w, h, n=22, gap=1):
    """graue Textzeilen als Skript-Andeutung"""
    step = h / n
    for i in range(n):
        ax.add_patch(Rectangle((x + 0.08, y + h - (i + 1.2) * step), w - 0.22 - (i % 4) * 0.05,
                               0.022, color=GREY, lw=0))


# --- Seite 1: A4 heute ------------------------------------------------------
ax.add_patch(Rectangle((0.8, 3.9), 1.6, 2.26, fc="white", ec=INK, lw=1.4))
skript_lines(0.8, 3.9, 1.6, 2.26)
ax.text(1.6, 3.62, "A4 · 210 × 297 mm", ha="center", va="top", fontsize=12, color=INK)
ax.text(1.6, 3.28, "heute: kein Platz für Aufgaben", ha="center", va="top",
        fontsize=10.5, color=DIM)

# --- Pfeil ------------------------------------------------------------------
ax.add_patch(FancyArrow(2.62, 5.0, 0.78, 0, width=0.02, head_width=0.16,
                        head_length=0.14, color=INK, length_includes_head=True))
ax.text(3.01, 5.18, "App verbreitert\ndie Seite", ha="center", va="bottom",
        fontsize=10.5, color=INK, linespacing=1.3)

# --- Seite 2: A3 quer -------------------------------------------------------
ax.add_patch(Rectangle((3.6, 3.9), 3.2, 2.26, fc="#f2f6ff", ec=INK, lw=1.4))
ax.add_patch(Rectangle((3.6, 3.9), 1.6, 2.26, fc="white", ec="none"))
skript_lines(3.6, 3.9, 1.6, 2.26)
ax.plot([5.2, 5.2], [3.9, 6.16], ls=(0, (4, 3)), lw=0.9, color=DIM)
ax.text(5.2, 6.28, "Rand = Aufgaben", ha="center", va="bottom", fontsize=10,
        color=BLUE)

# Handschrift im Rand
xs = [5.32, 5.45, 5.52, 5.66, 5.78]
ys = [5.55, 5.75, 5.45, 5.70, 5.52]
ax.plot(xs, ys, color=BLUE, lw=2.2, solid_capstyle="round")
ax.plot([5.32, 5.5, 5.62, 5.78, 5.9, 6.1, 6.3],
        [5.28, 5.42, 5.20, 5.38, 5.18, 5.32, 5.22], color=BLUE, lw=2.0)
ax.plot([5.32, 6.42], [5.10, 5.09], color=RED, lw=2.4)
ax.add_patch(Rectangle((5.32, 4.42), 1.28, 0.5, fc="none", ec=BLUE, lw=1.1))
ax.text(5.96, 4.67, "U = 115 V", ha="center", va="center", fontsize=10, color=BLUE)

ax.text(5.2, 3.62, "A3 quer · 420 × 297 mm", ha="center", va="top", fontsize=12,
        color=INK)
ax.text(5.2, 3.28, "Skript unverändert links, Aufgaben rechts", ha="center", va="top",
        fontsize=10.5, color=DIM)

# --- Ablauf rechts ----------------------------------------------------------
steps = [
    ("1", "Du lädst das Skript-PDF in die App."),
    ("2", "App zeigt die Seite breiter:\nSkript links, leerer Rand rechts."),
    ("3", "Du schreibst mit dem Stift –\nim Skript und im Rand."),
    ("4", "Speichern = ein PDF.\nPC: Skript links, Lösung rechts."),
]
y = 6.55
for num, txt in steps:
    ax.add_patch(plt.Circle((7.55, y + 0.02), 0.17, fc=INK, ec="none"))
    ax.text(7.55, y + 0.02, num, ha="center", va="center", fontsize=11,
            color="white", fontweight="bold")
    ax.text(7.85, y + 0.02, txt, ha="left", va="center", fontsize=11.5, color=INK,
            linespacing=1.35)
    y -= 0.62

ax.text(7.55, 4.02, "kein unendliches Whiteboard –\nein breiteres Blatt Papier.",
        ha="left", va="top", fontsize=11.5, color=DIM, style="italic", linespacing=1.35)

ax.text(0.8, 2.55, "Warum das reicht", fontsize=13, fontweight="bold", color=INK)
notes = [
    "PDF kennt nur feste Seiten. „Unendlich“ gibt es nicht – beim Export müsste man Objekte zerschneiden.",
    "Breiter machen ist nur ein Zahlenwert im PDF (MediaBox) – deshalb bleibt alles 1:1, druckbar und am PC lesbar.",
    "Deine Striche werden als Vektorbefehle in die Seite geschrieben, nicht als Bild. Scharf in jedem Zoom.",
]
y = 2.12
for n in notes:
    ax.add_patch(plt.Circle((0.92, y - 0.02), 0.045, fc=DIM, ec="none"))
    ax.text(1.12, y, n, ha="left", va="center", fontsize=10.8, color="0.25")
    y -= 0.5

plt.tight_layout()
plt.savefig("out/schaubild.png", bbox_inches="tight", facecolor="white")
print("out/schaubild.png")
