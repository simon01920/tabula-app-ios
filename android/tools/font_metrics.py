"""Gives every bundled font the line box of SF Pro (1.193 x size, as every iOS font has), so one line is as high as on iOS.
Run after replacing a font: py -3 android/tools/font_metrics.py"""
import pathlib
from fontTools.ttLib import TTFont
for path in (pathlib.Path(__file__).resolve().parents[1] / "design/src/main/res/font").iterdir():
    font = TTFont(path); em = font["head"].unitsPerEm; up, down = round(.952148 * em), round(.241211 * em)
    font["hhea"].ascent, font["hhea"].descent, font["hhea"].lineGap = up, -down, 0
    font["OS/2"].sTypoAscender, font["OS/2"].sTypoDescender, font["OS/2"].sTypoLineGap = up, -down, 0
    font["OS/2"].usWinAscent, font["OS/2"].usWinDescent = up, down
    font.save(path)
