"""Open Runde (OFL) has no tabular figures; iOS times use SF Rounded with monospaced digits. Gives all digits one width.
py -3 android/tools/rounded_font.py <OpenRunde folder with the .otf files>"""
import pathlib, sys
from fontTools.ttLib import TTFont
from fontTools.pens.t2CharStringPen import T2CharStringPen
from fontTools.pens.transformPen import TransformPen
OUT = pathlib.Path(__file__).resolve().parents[1] / "design/src/main/res/font"
for style in ("Regular", "Semibold", "Bold"):
    font = TTFont(pathlib.Path(sys.argv[1]) / f"OpenRunde-{style}.otf"); cmap, glyphs = font.getBestCmap(), font.getGlyphSet()
    digits = [cmap[ord(d)] for d in "0123456789"]; width = max(font["hmtx"][g][0] for g in digits)
    top = font["CFF "].cff.topDictIndex[0]
    for g in digits:
        old, lsb = font["hmtx"][g]; shift = (width - old) // 2
        pen = T2CharStringPen(width, glyphs); glyphs[g].draw(TransformPen(pen, (1, 0, 0, 1, shift, 0)))
        cs = top.CharStrings[g]; new = pen.getCharString(cs.private, cs.globalSubrs); top.CharStrings[g] = new
        font["hmtx"][g] = (width, lsb + shift)
    name = f"Tabula Rounded {style}"   # a changed font must not keep the original's name
    for i, value in ((1, name), (3, name), (4, name), (6, name.replace(" ", "")), (16, "Tabula Rounded")): font["name"].setName(value, i, 3, 1, 0x409)
    font["GPOS"] = font["GPOS"]; font.save(OUT / f"rounded_{style.lower()}.otf")
