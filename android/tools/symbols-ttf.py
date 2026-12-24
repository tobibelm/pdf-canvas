# Baut app/src/main/assets/fonts/Symbols.ttf: Zeichen aus DejaVu Sans 2.37, die Liberation Sans nicht hat (∠ ✓ ⇒ ∈ ℝ …).
#   python symbols-ttf.py DejaVuSans.ttf LiberationSans-Regular.ttf ../app/src/main/assets/fonts/Symbols.ttf      (braucht fonttools)
# Umbenannt, weil die Lizenz das bei Änderungen verlangt; ihr Text steht in fonts/LICENSES.txt.
import sys
from fontTools import subset
from fontTools.ttLib import TTFont

src, liberation, out = sys.argv[1:4]
def r(a, b): return set(range(a, b + 1))
blocks = (r(0x2010, 0x2027) | r(0x2030, 0x205E) | r(0x2070, 0x209F) | r(0x20A0, 0x20CF) | r(0x2100, 0x218F) | r(0x2190, 0x21FF) | r(0x2200, 0x22FF)
    | r(0x2300, 0x23FF) | r(0x2460, 0x24FF) | r(0x2500, 0x25FF) | r(0x2600, 0x27BF) | r(0x27C0, 0x27FF) | r(0x2900, 0x297F) | r(0x2980, 0x2AFF)
    | r(0x2B00, 0x2BFF) | r(0x1D400, 0x1D7FF))
# zeigt Android von sich aus als farbiges Emoji: die kommen als Bild in die PDF
emoji = (r(0x231A, 0x231B) | r(0x23E9, 0x23EC) | {0x23F0, 0x23F3} | r(0x25FD, 0x25FE) | r(0x2614, 0x2615) | r(0x2648, 0x2653) | {0x267F, 0x2693, 0x26A1}
    | r(0x26AA, 0x26AB) | r(0x26BD, 0x26BE) | r(0x26C4, 0x26C5) | {0x26CE, 0x26D4, 0x26EA} | r(0x26F2, 0x26F3) | {0x26F5, 0x26FA, 0x26FD, 0x2705}
    | r(0x270A, 0x270B) | {0x2728, 0x274C, 0x274E} | r(0x2753, 0x2755) | {0x2757} | r(0x2795, 0x2797) | {0x27B0, 0x27BF} | r(0x2B1B, 0x2B1C) | {0x2B50, 0x2B55})
font = TTFont(src)
want = sorted((blocks & set(font.getBestCmap())) - set(TTFont(liberation).getBestCmap()) - emoji)
o = subset.Options(); o.layout_features = []; o.hinting = False; o.name_IDs = [0, 1, 2, 3, 4, 5, 6, 13, 14]; o.notdef_outline = True
o.drop_tables += ["GSUB", "GPOS", "GDEF", "FFTM", "kern"]
s = subset.Subsetter(o); s.populate(unicodes=want); s.subset(font)
for n in font["name"].names:
    n.string = {1: "PDF Canvas Symbols", 3: "PDF Canvas Symbols 1", 4: "PDF Canvas Symbols", 6: "PDFCanvasSymbols"}.get(n.nameID, n.toUnicode())
font.save(out)
print(len(want), "Zeichen")
