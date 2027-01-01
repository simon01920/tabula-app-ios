"""Generates the app's own symbols (vector drawables, one closed fill path each) and IconTable.kt.
Run: py -3 android/tools/icons.py [preview.png]     needs: pip install skia-pathops fonttools (skia-python for the preview)
Our own shapes, typed by hand; the stroke weight and overall size suit the text next to them. No outline was extracted or
auto-traced. Recipes that use LUCIDE start from Lucide 1.96.0 paths, their filled variants fill the same outline (ISC, see
design/src/main/assets/licenses). Unit: 1 = 1pt when the text next to it is 17pt. Never paste Apple outlines here."""
import math, pathlib, sys
import pathops
from fontTools.pens.basePen import BasePen
from fontTools.svgLib.path import parse_path

OUT = pathlib.Path(__file__).resolve().parents[1] / "design/src/main"
W = 1.6   # stroke of a regular symbol next to 17pt text

class G:
    def __init__(self, p=None): self.p = p or pathops.Path()
    def __add__(self, o): return G(pathops.op(self.p, o.p, pathops.PathOp.UNION))
    def __sub__(self, o): return G(pathops.op(self.p, o.p, pathops.PathOp.DIFFERENCE))
    def __and__(self, o): return G(pathops.op(self.p, o.p, pathops.PathOp.INTERSECTION))
    def t(self, s=1.0, dx=0.0, dy=0.0, rot=0.0):
        a = math.radians(rot); c, n = math.cos(a) * s, math.sin(a) * s
        return G(self.p.transform(c, n, -n, c, dx, dy))
    def out(self, w):   # grown by w on every side
        q = pathops.Path(self.p); q.stroke(2 * w, pathops.LineCap.ROUND_CAP, pathops.LineJoin.ROUND_JOIN, 4); q.convertConicsToQuads(.05); return self + G(q)
    @property
    def box(self): return self.p.bounds

def F(d):
    p = pathops.Path(); parse_path(d, p.getPen()); return G(p)
def P(d, w=W, cap=pathops.LineCap.ROUND_CAP, join=pathops.LineJoin.ROUND_JOIN):
    r = G()
    for part in [s for s in d.split("|") if s]:
        p = pathops.Path(); parse_path(part, p.getPen(glyphSet=None)); p.stroke(w, cap, join, 4); p.convertConicsToQuads(.05); r = r + G(p)
    return r
def L(pts, w=W): return P("M" + " L".join(pts.split()), w)
def C(x, y, r): return F(f"M{x-r},{y} a{r},{r} 0 1 0 {2*r},0 a{r},{r} 0 1 0 {-2*r},0 Z")
def O(x, y, r, w=W): return C(x, y, r + w / 2) - C(x, y, r - w / 2)
def E(x, y, rx, ry): return F(f"M{x-rx},{y} a{rx},{ry} 0 1 0 {2*rx},0 a{rx},{ry} 0 1 0 {-2*rx},0 Z")
def EO(x, y, rx, ry, w=W): return E(x, y, rx + w/2, ry + w/2) - E(x, y, rx - w/2, ry - w/2)
def R(x, y, w, h, r): return F(f"M{x+r},{y} h{w-2*r} a{r},{r} 0 0 1 {r},{r} v{h-2*r} a{r},{r} 0 0 1 {-r},{r} h{-(w-2*r)} a{r},{r} 0 0 1 {-r},{-r} v{-(h-2*r)} a{r},{r} 0 0 1 {r},{-r} Z")
def RO(x, y, w, h, r, s=W): return R(x-s/2, y-s/2, w+s, h+s, r+s/2) - R(x+s/2, y+s/2, w-s, h-s, max(r-s/2, .1))   # x..h: centre line

LUCIDE = {
 "building": "M10 12h4|M10 8h4|M14 21v-3a2 2 0 0 0-4 0v3|M6 10H4a2 2 0 0 0-2 2v7a2 2 0 0 0 2 2h16a2 2 0 0 0 2-2V9a2 2 0 0 0-2-2h-2|M6 21V5a2 2 0 0 1 2-2h8a2 2 0 0 1 2 2v16",
 "tag": "M12.586 2.586A2 2 0 0 0 11.172 2H4a2 2 0 0 0-2 2v7.172a2 2 0 0 0 .586 1.414l8.704 8.704a2.426 2.426 0 0 0 3.42 0l6.58-6.58a2.426 2.426 0 0 0 0-3.42z",
 "paperclip": "m16 6-8.414 8.586a2 2 0 0 0 2.829 2.829l8.414-8.586a4 4 0 1 0-5.657-5.657l-8.379 8.551a6 6 0 1 0 8.485 8.485l8.379-8.551",
 "hourglass": "M5 22h14|M5 2h14|M17 22v-4.172a2 2 0 0 0-.586-1.414L12 12l-4.414 4.414A2 2 0 0 0 7 17.828V22|M7 2v4.172a2 2 0 0 0 .586 1.414L12 12l4.414-4.414A2 2 0 0 0 17 6.172V2",
 "trash": "M10 11v6|M14 11v6|M19 6v14a2 2 0 0 1-2 2H7a2 2 0 0 1-2-2V6|M3 6h18|M8 6V4a2 2 0 0 1 2-2h4a2 2 0 0 1 2 2v2",
 "cw": "M21 12a9 9 0 1 1-9-9c2.52 0 4.93 1 6.74 2.74L21 8|M21 3v5h-5",
 "ccw": "M3 12a9 9 0 1 0 9-9 9.75 9.75 0 0 0-6.74 2.74L3 8|M3 3v5h5",
 "binoculars": "M10 10h4|M19 7V4a1 1 0 0 0-1-1h-2a1 1 0 0 0-1 1v3|M20 21a2 2 0 0 0 2-2v-3.851c0-1.39-2-2.962-2-4.829V8a1 1 0 0 0-1-1h-4a1 1 0 0 0-1 1v11a2 2 0 0 0 2 2z|M22 16H2|M4 21a2 2 0 0 1-2-2v-3.851c0-1.39 2-2.962 2-4.829V8a1 1 0 0 1 1-1h4a1 1 0 0 1 1 1v11a2 2 0 0 1-2 2z|M9 7V4a1 1 0 0 0-1-1H6a1 1 0 0 0-1 1v3",
 "book": "M4 19.5v-15A2.5 2.5 0 0 1 6.5 2H19a1 1 0 0 1 1 1v18a1 1 0 0 1-1 1H6.5a1 1 0 0 1 0-5H20",
 "badge-check": "M3.85 8.62a4 4 0 0 1 4.78-4.77 4 4 0 0 1 6.74 0 4 4 0 0 1 4.78 4.78 4 4 0 0 1 0 6.74 4 4 0 0 1-4.77 4.78 4 4 0 0 1-6.75 0 4 4 0 0 1-4.78-4.77 4 4 0 0 1 0-6.76Z|m9 12 2 2 4-4",
 "utensils": "M3 2v7c0 1.1.9 2 2 2h4a2 2 0 0 0 2-2V2|M7 2v20|M21 15V2a5 5 0 0 0-5 5v6c0 1.1.9 2 2 2zm0 0v7",
 "globe": "M12 2a14.5 14.5 0 0 0 0 20 14.5 14.5 0 0 0 0-20|M2 12h20",
 "hammer": "m15 12-9.373 9.373a1 1 0 0 1-3.001-3L12 9|m18 15 4-4|m21.5 11.5-1.914-1.914A2 2 0 0 1 19 8.172v-.344a2 2 0 0 0-.586-1.414l-1.657-1.657A6 6 0 0 0 12.516 3H9l1.243 1.243A6 6 0 0 1 12 8.485V10l2 2h1.172a2 2 0 0 1 1.414.586L18.5 14.5",
 "hand": "M18 11V6a2 2 0 0 0-2-2 2 2 0 0 0-2 2|M14 10V4a2 2 0 0 0-2-2 2 2 0 0 0-2 2v2|M10 10.5V6a2 2 0 0 0-2-2 2 2 0 0 0-2 2v8|M18 8a2 2 0 1 1 4 0v6a8 8 0 0 1-8 8h-2c-2.8 0-4.5-.86-5.99-2.34l-3.6-3.6a2 2 0 0 1 2.83-2.82L7 15",
 "cloud": "M17.5 19H9a7 7 0 1 1 6.71-9h1.79a4.5 4.5 0 1 1 0 9z",
 "bug": "M12 20v-9|M14 7a4 4 0 0 1 4 4v3a6 6 0 0 1-12 0v-3a4 4 0 0 1 4-4z|M14.12 3.88 16 2|M21 21a4 4 0 0 0-3.81-4|M21 5a4 4 0 0 1-3.55 3.97|M22 13h-4|M3 21a4 4 0 0 1 3.81-4|M3 5a4 4 0 0 0 3.55 3.97|M6 13H2|m8 2 1.88 1.88|M9 7.13V6a3 3 0 1 1 6 0v1.13",
 "link": "m11 6 1.5-1.5a5 5 0 0 1 8.415 3.51A5 5 0 0 1 19.5 11.5L18 13|m13 18-1.5 1.5a5 5 0 0 1-8.415-3.51A5 5 0 0 1 4.5 12.5L6 11|m9 15 6-6",
 "mic": "M12 19v3|M19 10v2a7 7 0 0 1-14 0v-2",
 "palette": "M12 22a1 1 0 0 1 0-20 10 9 0 0 1 10 9 5 5 0 0 1-5 5h-2.25a1.75 1.75 0 0 0-1.4 2.8l.3.4a1.75 1.75 0 0 1-1.4 2.8z",
 "scan": "M3 7V5a2 2 0 0 1 2-2h2|M17 3h2a2 2 0 0 1 2 2v2|M21 17v2a2 2 0 0 1-2 2h-2|M7 21H5a2 2 0 0 1-2-2v-2",
 "layer1": "M12.83 2.18a2 2 0 0 0-1.66 0L2.6 6.08a1 1 0 0 0 0 1.83l8.58 3.91a2 2 0 0 0 1.66 0l8.58-3.9a1 1 0 0 0 0-1.83z",
 "compass": "m16.24 7.76-1.804 5.411a2 2 0 0 1-1.265 1.265L7.76 16.24l1.804-5.411a2 2 0 0 1 1.265-1.265z",
 "sparkle": "M11.017 2.814a1 1 0 0 1 1.966 0l1.051 5.558a2 2 0 0 0 1.594 1.594l5.558 1.051a1 1 0 0 1 0 1.966l-5.558 1.051a2 2 0 0 0-1.594 1.594l-1.051 5.558a1 1 0 0 1-1.966 0l-1.051-5.558a2 2 0 0 0-1.594-1.594l-5.558-1.051a1 1 0 0 1 0-1.966l5.558-1.051a2 2 0 0 0 1.594-1.594z",
 "star": "M11.525 2.295a.53.53 0 0 1 .95 0l2.31 4.679a2.12 2.12 0 0 0 1.595 1.16l5.166.756a.53.53 0 0 1 .294.904l-3.736 3.638a2.12 2.12 0 0 0-.611 1.878l.882 5.14a.53.53 0 0 1-.771.56l-4.618-2.428a2.12 2.12 0 0 0-1.973 0L6.396 21.01a.53.53 0 0 1-.77-.56l.881-5.139a2.12 2.12 0 0 0-.611-1.879L2.16 9.795a.53.53 0 0 1 .294-.906l5.165-.755a2.12 2.12 0 0 0 1.597-1.16z",
 "tray": "M22 12 L16 12 14 15 10 15 8 12 2 12|M5.45 5.11 2 12v6a2 2 0 0 0 2 2h16a2 2 0 0 0 2-2v-6l-3.45-6.89A2 2 0 0 0 16.76 4H7.24a2 2 0 0 0-1.79 1.11z",
 "eye": "M2.062 12.348a1 1 0 0 1 0-.696 10.75 10.75 0 0 1 19.876 0 1 1 0 0 1 0 .696 10.75 10.75 0 0 1-19.876 0z",
 "folder": "M20 20a2 2 0 0 0 2-2V8a2 2 0 0 0-2-2h-7.9a2 2 0 0 1-1.69-.9L9.6 3.9A2 2 0 0 0 7.93 3H4a2 2 0 0 0-2 2v13a2 2 0 0 0 2 2Z",
 "atom": "M20.2 20.2c2.04-2.03.02-7.36-4.5-11.9-4.54-4.52-9.87-6.54-11.9-4.5-2.04 2.03-.02 7.36 4.5 11.9 4.54 4.52 9.87 6.54 11.9 4.5z|M15.7 15.7c4.52-4.54 6.54-9.87 4.5-11.9-2.03-2.04-7.36-.02-11.9 4.5-4.52 4.54-6.54 9.87-4.5 11.9 2.03 2.04 7.36.02 11.9-4.5z",
 "tubes": "M9 2v17.5A2.5 2.5 0 0 1 6.5 22 2.5 2.5 0 0 1 4 19.5V2|M20 2v17.5a2.5 2.5 0 0 1-2.5 2.5 2.5 2.5 0 0 1-2.5-2.5V2|M3 2h7|M14 2h7|M9 16H4|M20 16h-5",
 "earth": "M21.54 15H17a2 2 0 0 0-2 2v4.54|M7 3.34V5a3 3 0 0 0 3 3 2 2 0 0 1 2 2c0 1.1.9 2 2 2a2 2 0 0 0 2-2c0-1.1.9-2 2-2h3.17|M11 21.95V18a2 2 0 0 0-2-2 2 2 0 0 1-2-2v-1a2 2 0 0 0-2-2H2.05",
 "music": "M21 16V3a1 1 0 0 0-1.28-.96l-10 2.917a1 1 0 0 0-.72.96V19",
 "laptop": "M18 5a2 2 0 0 1 2 2v8.526a2 2 0 0 0 .212.897l1.068 2.127a1 1 0 0 1-.9 1.45H3.62a1 1 0 0 1-.9-1.45l1.068-2.127A2 2 0 0 0 4 15.526V7a2 2 0 0 1 2-2z|M20.054 15.987H3.946",
 "mask1": "M22 5c0 9-4 12-6 12s-6-3-6-12q0-3 6-3c6 0 6 1 6 3z",
 "leaf": "M11 20a10 10 0 0 0 10-10 25.9 25.9 0 0 0-1.04-7.281 1 1 0 0 0-1.755-.325C15.833 5.5 13 5.5 9.8 6.1A7 7 0 0 0 11 20z",
 "roof": "M11.119 2.205a2 2 0 0 1 1.762 0l7.84 3.846A.5.5 0 0 1 20.5 7h-17a.5.5 0 0 1-.22-.949z",
 "flag": "M4 4a1 1 0 0 1 .4-.8A6 6 0 0 1 8 2c3 0 5 2 7.333 2q2 0 3.067-.8A1 1 0 0 1 20 4v10a1 1 0 0 1-.4.8A6 6 0 0 1 16 16c-3 0-5-2-8-2a6 6 0 0 0-4 1.528z",
 "camera": "M13.997 4a2 2 0 0 1 1.76 1.05l.486.9A2 2 0 0 0 18.003 7H20a2 2 0 0 1 2 2v9a2 2 0 0 1-2 2H4a2 2 0 0 1-2-2V9a2 2 0 0 1 2-2h1.997a2 2 0 0 0 1.759-1.048l.489-.904A2 2 0 0 1 10.004 4z",
 "heart": "M2 9.5a5.5 5.5 0 0 1 9.591-3.676.56.56 0 0 0 .818 0A5.49 5.49 0 0 1 22 9.5c0 2.29-1.5 4-3 5.5l-5.492 5.313a2 2 0 0 1-3 .019L5 15c-1.5-1.5-3-3.2-3-5.5z",
 "brain": "M12 18V5|M15 13a4.17 4.17 0 0 1-3-4 4.17 4.17 0 0 1-3 4|M17.707 6.294A3 3 0 1 0 12 5a3 3 0 1 0-5.707 1.294|M17.996 5.125a4 4 0 0 1 2.526 5.77|M18 18a4 4 0 0 0 2-7.465|M19.967 17.482a4 4 0 1 1-7.967.517 4 4 0 1 1-7.967-.517|M6 18a4 4 0 0 1-2-7.465|M6.004 5.125a4 4 0 0 0-2.526 5.77",
 "cup": "M16 8a1 1 0 0 1 1 1v8a4 4 0 0 1-4 4H7a4 4 0 0 1-4-4V9a1 1 0 0 1 1-1h14a4 4 0 1 1 0 8h-1",
 "cap": "M21.42 10.922a1 1 0 0 0-.019-1.838L12.83 5.18a2 2 0 0 0-1.66 0L2.6 9.08a1 1 0 0 0 0 1.832l8.57 3.908a2 2 0 0 0 1.66 0z|M22 10v6|M6 12.5V16a6 3 0 0 0 12 0v-3.5",
 "backpack": "M4 10a4 4 0 0 1 4-4h8a4 4 0 0 1 4 4v10a2 2 0 0 1-2 2H6a2 2 0 0 1-2-2z|M8 10h8|M8 18h8|M8 22v-6a2 2 0 0 1 2-2h4a2 2 0 0 1 2 2v6|M9 6V4a2 2 0 0 1 2-2h2a2 2 0 0 1 2 2v2",
 "map-pin": "M20 10c0 4.993-5.539 10.193-7.399 11.799a1 1 0 0 1-1.202 0C9.539 20.193 4 14.993 4 10a8 8 0 0 1 16 0",
 "stethoscope": "M11 2v2|M5 2v2|M5 3H4a2 2 0 0 0-2 2v4a6 6 0 0 0 12 0V5a2 2 0 0 0-2-2h-1|M8 15a6 6 0 0 0 12 0v-3",
 "list-todo": "M13 5h8|M13 12h8|M13 19h8|m3 17 2 2 4-4|M4 4h4a1 1 0 0 1 1 1v4a1 1 0 0 1-1 1H4a1 1 0 0 1-1-1V5a1 1 0 0 1 1-1z",
 "library-big": "M4 3h6a1 1 0 0 1 1 1v16a1 1 0 0 1-1 1H4a1 1 0 0 1-1-1V4a1 1 0 0 1 1-1z|M7 3v18|M20.4 18.9c.2.5-.1 1.1-.6 1.3l-1.9.7c-.5.2-1.1-.1-1.3-.6L11.1 5.1c-.2-.5.1-1.1.6-1.3l1.9-.7c.5-.2 1.1.1 1.3.6Z",
 "clipboard-pen-line": "M9 2h6a1 1 0 0 1 1 1v2a1 1 0 0 1-1 1H9a1 1 0 0 1-1-1V3a1 1 0 0 1 1-1z|M8 4H6a2 2 0 0 0-2 2v14a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2v-.5|M16 4h2a2 2 0 0 1 1.73 1|M8 18h1|M21.378 12.626a1 1 0 0 0-3.004-3.004l-4.01 4.012a2 2 0 0 0-.506.854l-.837 2.87a.5.5 0 0 0 .62.62l2.87-.837a2 2 0 0 0 .854-.506z",
 "clipboard-paste": "M9 2h6a1 1 0 0 1 1 1v2a1 1 0 0 1-1 1H9a1 1 0 0 1-1-1V3a1 1 0 0 1 1-1z|M8 4H6a2 2 0 0 0-2 2v14a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2v-.37|M16 4h2a2 2 0 0 1 2 2v2.37|M12 14h8|m17 17 3-3-3-3",
 "bell": "M3.262 15.326A1 1 0 0 0 4 17h16a1 1 0 0 0 .74-1.673C19.41 13.956 18 12.499 18 8A6 6 0 0 0 6 8c0 4.499-1.411 5.956-2.738 7.326z|M10.268 21a2 2 0 0 0 3.464 0",
 "calendar-days": "M5 3h14a2 2 0 0 1 2 2v14a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2z|M8 2v3|M16 2v3|M3 9h18",
 "user": "M19 21v-2a4 4 0 0 0-4-4H9a4 4 0 0 0-4 4v2",
 "users": "M16 21v-2a4 4 0 0 0-4-4H6a4 4 0 0 0-4 4v2|M16 3.128a4 4 0 0 1 0 7.744|M22 21v-2a4 4 0 0 0-3-3.87",
 "gauge": "m12 14 4-4|M3.34 19a10 10 0 1 1 17.32 0",
 "moon": "M20.985 12.486a9 9 0 1 1-9.473-9.472c.405-.022.617.46.402.803a6 6 0 0 0 8.268 8.268c.344-.215.825-.004.803.401",
 "chart-no-axes-column-increasing": "M5 21v-6|M12 21V9|M19 21V3",
}
def U(name, w=W): return P(LUCIDE[name], w)
def LU(name, s=1.0, w=W, parts=slice(None)):   # centred on 0,0 and scaled, the stroke stays [w]
    return P("|".join(LUCIDE[name].split("|")[parts]), w / s).t(s, -12 * s, -12 * s)
def LF(d, s=1.0): return F(d).t(s, -12 * s, -12 * s)   # the area inside a Lucide outline
def UF(name, w=W): return F(LUCIDE[name].split("|")[0]) + U(name, w)   # filled variant

# --- parts -------------------------------------------------------------------------------------------------------
def plus(a=4.6, w=1.8): return L(f"{-a},0 {a},0", w) + L(f"0,{-a} 0,{a}", w)
def cross(a=3.4, w=1.8): return L(f"{-a},{-a} {a},{a}", w) + L(f"{-a},{a} {a},{-a}", w)
def tick(s=1.0, w=2.0): return L(f"{-4.2*s},{0.6*s} {-1.3*s},{3.7*s} {4.2*s},{-4.1*s}", w)
def bang(s=1.0, w=2.0): return L(f"0,{-5*s} 0,{1.0*s}", w) + C(0, 4.5*s, 1.25*s if s > .6 else 1.05*s+.15)
def eye_i(w=1.8): return L("-1.6,-1.4 0.2,-1.4 0.2,4.8", w) + L("-2,4.9 2.4,4.9", w) + C(0, -5, 1.35)
def quest(w=1.8): return P("M-3,-2.9 a3 2.9 0 1 1 4.3,2.6 C0.3,0.3 0,0.9 0,1.9", w) + C(0, 5.1, 1.2)
def ring(g, r=10.0): return O(0, 0, r) + g
def disc(g, r=10.8): return C(0, 0, r) - g
def badge(base, g, x, y, r=4.7, gap=1.2): return (base - C(x, y, r + gap)) + (C(x, y, r) - g.t(1, x, y))
clockhands = L("0,-5.8 0,0.6 -5,0.6")
clock = ring(clockhands)
clock_fill = disc(clockhands)
# Shapes of the families below: Lucide outlines; the filled ones fill the same outline.
CAL = .96
calendar = LU("calendar-days", CAL) + sum((C((x - 12) * CAL, (y - 12) * CAL, 1.0) for x in (8, 12, 16) for y in (13, 17)), G())
PAGE = "M-5.6,-10.7 H1.3 L8,-4 V8 a2.7 2.7 0 0 1 -2.7 2.7 H-5.3 a2.7 2.7 0 0 1 -2.7 -2.7 V-8 a2.7 2.7 0 0 1 2.7 -2.7 Z"
doc = P(PAGE) + P("M1.3,-10.4 V-5.4 a1.6 1.6 0 0 0 1.6 1.6 H7.7")
doc_text = doc + L("-4,1.4 4,1.4") + L("-4,5.6 4,5.6")
BL = 1.06
bell = LU("bell", BL)
bell_fill = bell + LF(LUCIDE["bell"].split("|")[0], BL)
bell_badge = (bell - C(5.6, -7.2, 4.9)) + C(5.6, -7.2, 3.7)
bell_badge_fill = (bell_fill - C(5.6, -7.2, 4.9)) + C(5.6, -7.2, 3.7)
def LO(x, y, r, s=1.0): return O((x - 12) * s, (y - 12) * s, r * s)   # <circle> of a Lucide symbol
person = LU("user") + LO(12, 7, 4)
person_x = (LF(LUCIDE["users"].split("|")[0] + "z") + C(-3, -5, 4)).out(W / 2) + cross(2.6, 1.8).t(1, 7.6, -1.6)
CP = 1.2
CAPTOP, CAPBODY = LUCIDE["cap"].split("|")[0], LUCIDE["cap"].split("|")[2] + "z"
cap = LU("cap", CP)
cap_top = LF(CAPTOP, CP) + LU("cap", CP, parts=slice(0, 1))
cap_fill = ((LF(CAPBODY, CP) + LU("cap", CP, parts=slice(2, 3))) - cap_top.out(1.1)) + cap_top + LU("cap", CP, 1.9, slice(1, 2))
def warn_shape(k=1.0): return F("M-1.95,-8.9 a2.25 2.25 0 0 1 3.9 0 L10,5.6 a2.25 2.25 0 0 1 -1.95 3.4 H-8.05 A2.25 2.25 0 0 1 -10,5.6 Z")
warn_fill = warn_shape().out(.3) - bang(.92, 2.1).t(1, 0, 1.4)
warn = P("M-1.95,-8.9 a2.25 2.25 0 0 1 3.9 0 L10,5.6 a2.25 2.25 0 0 1 -1.95 3.4 H-8.05 A2.25 2.25 0 0 1 -10,5.6 Z") + bang(.9, 1.8).t(1, 0, 1.4)
OCT = "M-3.6,-9.6 H3.6 a1.6 1.6 0 0 1 1.13 .47 L9.13,-4.73 a1.6 1.6 0 0 1 .47 1.13 V3.6 a1.6 1.6 0 0 1 -.47 1.13 L4.73,9.13 a1.6 1.6 0 0 1 -1.13 .47 H-3.6 a1.6 1.6 0 0 1 -1.13 -.47 L-9.13,4.73 a1.6 1.6 0 0 1 -.47 -1.13 V-3.6 a1.6 1.6 0 0 1 .47 -1.13 L-4.73,-9.13 a1.6 1.6 0 0 1 1.13 -.47 Z"
def row3(x, ys, x2, w=1.7): return sum((L(f"{x},{y} {x2},{y}", w) for y in ys), G())
G.__radd__ = lambda self, o: self
checklist = LU("list-todo", 1.2, 1.7)
bullets = row3(-5.6, (-5.8, 0, 5.8), 8.4) + sum((C(-9, y, 1.25) for y in (-5.8, 0, 5.8)), G())
indent = L("-6.5,-5.4 5,-5.4", 1.6) + L("-4.4,0 7,0", 1.6) + L("-2.4,5.4 9,5.4", 1.6) + C(-9.6, -5.4, 1.1) + C(-7.5, 0, 1.1) + C(-5.5, 5.4, 1.1)
def arrowhead(x, y, rot, s=1.0): return F("M0,-3.4 L4.6,0 a.0 .0 0 0 1 0 0 L0,3.4 Z").out(.35).t(s, x, y, rot)
repeat = P("M-9.6,1.2 V-1.2 a3.8 3.8 0 0 1 3.8 -3.8 H3.4") + arrowhead(3.4, -5, 0) + P("M9.6,-1.2 V1.2 a3.8 3.8 0 0 1 -3.8 3.8 H-3.4") + arrowhead(-3.4, 5, 180)
def gear(fill):
    n, r1, r2, g = 8, 7.9, 10.6, C(0, 0, 8.3)
    for i in range(n): g = g + R(-2.6, -10.9, 5.2, 6, 2.1).t(1, 0, 0, i * 360 / n)
    return g - C(0, 0, 3.7) if fill else (g - (C(0, 0, 6.8) + sum((R(-.9, -9.3, 1.8, 6, .6).t(1, 0, 0, i * 45) for i in range(8)), G()))) + O(0, 0, 3.2)
def sun(fill):
    g = C(0, 0, 5.1) if fill else O(0, 0, 4.4)
    for i in range(8): g = g + L("0,-8.6 0,-10.5", 1.9 if fill else 1.7).t(1, 0, 0, i * 45)
    return g
pencil = F("M-9.4,9.4 C-9.9,9.6 -10.2,9.2 -10,8.7 L-8.4,5 L4.7,-8 L7.5,-5.2 L-5.6,7.8 Z").out(.2) + F("M5.6,-8.9 L7.2,-10.4 a1.98 1.98 0 0 1 2.8 2.8 L8.5,-6 Z").out(.1)
pencil = pencil.t(.82)
lockbody = R(-7, -1.6, 14, 11.6, 2.4)
lock_fill = lockbody + P("M-4.4,-1.6 V-5.6 a4.4 4.6 0 0 1 8.8 0 V-1.6", 1.9)
arrow_dn = L("0,-9 0,3.4") + L("-4.2,-0.6 0,3.6 4.2,-0.6")
tray_box = P("M-4.2,-4.9 H-5.9 a2.9 2.9 0 0 0 -2.9 2.9 V7.4 a2.9 2.9 0 0 0 2.9 2.9 H5.9 a2.9 2.9 0 0 0 2.9 -2.9 V-2 a2.9 2.9 0 0 0 -2.9 -2.9 H4.2")
share_dn = tray_box + L("0,-11.4 0,4") + L("-3.9,0.2 0,4.1 3.9,0.2")
share_up = tray_box + L("0,3.4 0,-12") + L("-3.9,-8.3 0,-12.2 3.9,-8.3")
backpack = LU("backpack", 1.06)
def tray2(x, y, s=1): return 0
stack2 = RO(-10, -3, 13, 13, 2.8)
search_plus = RO(-3.4, -10, 13.4, 13.4, 2.8)
squares2 = search_plus + P("M-6.4,-3.4 H-7.2 a2.8 2.8 0 0 0 -2.8 2.8 V7.2 a2.8 2.8 0 0 0 2.8 2.8 H.6 a2.8 2.8 0 0 0 2.8 -2.8 V6.4")
arrows_circle = P("M-9.2,-1.2 A9.3 9.3 0 0 1 7.6,-5.4") + arrowhead(7.4, -5.2, 62, .95) + P("M9.2,1.2 A9.3 9.3 0 0 1 -7.6,5.4") + arrowhead(-7.4, 5.2, 242, .95)
history = P("M-8.6,-5 A10 10 0 1 1 -10,0.6") + arrowhead(-9.4, -5.2, 125, .85) + L("0,-5.6 0,0.6 4.2,3")
books = LU("library-big", 1.04)
BIG = LUCIDE["library-big"].split("|")
books_fill = (LF(BIG[0], 1.04) + LU("library-big", 1.04, parts=slice(0, 1)) - LU("library-big", 1.04, 1.1, slice(1, 2))) + LF(BIG[2], 1.04) + LU("library-big", 1.04, parts=slice(2, 3))
pin = LU("map-pin") + LO(12, 10, 3)
def clip(g): return g
note_text = RO(-9.4, -9, 18.8, 18, 3.4) + row3(-5.4, (-4.2, 0), 5.4, 1.4) + L("-5.4,4.2 1.4,4.2", 1.4)
grid9 = sum((RO(-9.4 + c * 6.27, -9.4 + r * 6.27, 6.27, 6.27, .3 if (r, c) not in ((0, 0), (0, 2), (2, 0), (2, 2)) else 1.6, 1.4) for r in range(3) for c in range(3)), G()) & R(-10.1, -10.1, 20.2, 20.2, 3)
grid9_fill = sum((R(-10 + c * 7, -10 + r * 7, 6, 6, 1.1) for r in range(3) for c in range(3)), G()) & R(-10, -10, 20, 20, 3)
alarm = O(0, 1, 8.4) + L("0,-4 0,1.4 3.4,3.4") + L("-10,-6.4 -6.4,-9.6", 1.9) + L("10,-6.4 6.4,-9.6", 1.9) + L("-6.6,7.4 -8.6,9.6") + L("6.6,7.4 8.6,9.6")
alarm_fill = (C(0, 1, 9.2) - L("0,-4 0,1.4 3.4,3.4")) + L("-10.4,-6.6 -6.6,-10", 2.4) + L("10.4,-6.6 6.6,-10", 2.4) + (L("-7,8 -8.8,10") + L("7,8 8.8,10"))
timer = P("M0,-9.7 A9.7 9.7 0 1 1 -7.3,-6.4") + L("0,-9.7 0,-6.6") + F("M-5.4,-5.4 L1.5,-1 A1.9 1.9 0 0 1 -1,1.5 Z").out(.25)
drive = P("M-10.6,3 L-7.4,-6.4 a2.6 2.6 0 0 1 2.5 -1.8 H4.9 a2.6 2.6 0 0 1 2.5 1.8 L10.6,3") + RO(-10.8, 1.6, 21.6, 7, 2.6) + C(7, 5.1, 1.1)
drive_fill = F("M-10.2,-.4 L-7.7,-7 a3 3 0 0 1 2.8 -2 H4.9 a3 3 0 0 1 2.8 2 L10.2,-.4 Z") + (R(-11.2, 1, 22.4, 8, 3) - C(7, 5, 1.2))
photo = RO(-11, -8.6, 22, 17.2, 3) + O(-5.2, -3.4, 1.9, 1.4) + P("M-10.8,5 L-5.6,1.4 a1.6 1.6 0 0 1 1.9 .1 L-1,4 L4.4,-1.2 a1.6 1.6 0 0 1 2.2 0 L10.8,3")
def viewfinder(g): return U("scan").t(1.12, -13.44, -13.44) + g
def chev(d, w=2.2): return L({"l": "3.6,-7.4 -3.8,0 3.6,7.4", "r": "-3.6,-7.4 3.8,0 -3.6,7.4", "u": "-5,2.6 0,-2.6 5,2.6", "d": "-5,-2.6 0,2.6 5,-2.6"}[d], w)
def arrow(rot, w=1.8): return (L("0,8 0,-7.6", w) + L("-5.6,-2.4 0,-8 5.6,-2.4", w)).t(1, 0, 0, rot)
sliders = sum((L(f"-10.6,{y} {x-2.9},{y}") + L(f"{x+2.9},{y} 10.6,{y}") + RO(x-2.9, y-1.9, 5.8, 3.8, 1.9, 1.5) for y, x in ((-6.6, 4.4), (0, -3.6), (6.6, 4.4))), G())
stethoscope = LU("stethoscope", 1.08) + LO(20, 10, 2, 1.08)
umbrella_beach = (F("M-9.6,1.6 A10.2 10.2 0 0 1 9,-6.8 Z").out(.4) - P("M-3.8,-1.1 Q-3.6,-7.4 .6,-10.4", 1.1) - P("M3,-4.2 Q3.4,-8 .8,-10.4", 1.1)) + L("-.2,-3 5,9.4", 1.7) + P("M-10,9.6 H10.4", 1.7)
umbrella = P("M-10,.6 A10.4 10.4 0 0 1 8.6,-7.8 Z") + P("M-4.2,-1.8 Q-4,-7.6 .4,-10.8", 1.4) + P("M2.8,-5 Q3.2,-8.2 .6,-10.8", 1.4) + L("-.4,-3.4 4.8,9.4") + L("-9.6,9.6 10,9.6")
tv = lambda g: g
warm = P("M-4,-8.4 q1.6,-1.6 0,-3.2|M0,-8.4 q1.6,-1.6 0,-3.2|M4,-8.4 q1.6,-1.6 0,-3.2", 1.4)
cup = U("cup").t(1, -11, -13)

I = {
 "mappin.and.ellipse": pin, "building.2": U("building"), "person": person, "tag": U("tag") + C(7.5, 7.5, 1.3), "note.text": note_text, "backpack": backpack, "clock": clock,
 "clock.badge.exclamationmark": badge(clock, bang(.5, 1.5), 7.6, 6.2), "clock.badge.checkmark": badge(clock, tick(.52, 1.4), 7.6, 6.2),
 "arrow.right.square": RO(-9, -9, 18, 18, 3.4) + arrow(90, 1.7).t(.62), "person.2.badge.gearshape": (LU("users", 1.05) + LO(9, 7, 4, 1.05) - C(8.6, 7, 5.6)) + gear(True).t(.42, 8.6, 7),
 "arrow.left.arrow.right": L("-10.6,-6.4 10.6,-6.4", 1.9) + L("-4.6,-12 -10.4,-6.4 -4.6,-.8", 1.9) + L("-10.6,6.4 10.6,6.4", 1.9) + L("4.6,.8 10.4,6.4 4.6,12", 1.9),
 "asterisk.circle": ring(sum((L("0,-4.6 0,4.6", 1.7).t(1, 0, 0, a) for a in (0, 60, 120)), G())), "xmark.circle.fill": disc(cross(3.6)), "xmark.circle": ring(cross(3.4, 1.7)), "plus.circle.fill": disc(plus(4.8, 1.8)), "plus.circle": ring(plus(4.6, 1.7)),
 "calendar.badge.minus": badge(calendar, L("-2.2,0 2.2,0", 1.5), 8.2, 7), "calendar.badge.exclamationmark": badge(calendar, bang(.5, 1.5), 8.2, 7),
 "calendar.badge.clock": (calendar - C(7.8, 6.6, 6.2)) + O(7.8, 6.6, 4.3, 1.4) + L("7.8,4.2 7.8,6.8 5.7,6.8", 1.2), "calendar": calendar,
 "calendar.day.timeline.left": RO(-3.4, -9, 13, 18, 2.8) + L("-9.6,0 -5.6,0", 1.6) + C(-9.6, 0, 1.7) + L("-.2,-3.6 6.4,-3.6", 1.4) + L("-.2,3.6 6.4,3.6", 1.4),
 "arrow.turn.up.right": P("M-8.6,8.6 V1.4 a4.2 4.2 0 0 1 4.2 -4.2 H8", 1.8) + L("3.4,-8.2 8.8,-2.8 3.4,2.6", 1.8), "exclamationmark.circle": ring(bang(.95, 1.8)), "exclamationmark.circle.fill": disc(bang(1, 2.1)),
 "checklist": checklist, "graduationcap.fill": cap_fill, "graduationcap": cap, "exclamationmark.triangle.fill": warn_fill, "exclamationmark.triangle": warn, "repeat": repeat, "paperclip": U("paperclip"), "list.bullet.indent": indent, "list.bullet": bullets,
 "exclamationmark.2": bang(1.35, 2.4).t(1, -2.6) + bang(1.35, 2.4).t(1, 2.6), "exclamationmark.3": bang(1.35, 2.4).t(1, -5.2) + bang(1.35, 2.4) + bang(1.35, 2.4).t(1, 5.2),
 "checkmark.circle.fill": disc(tick(1.02, 1.8)), "checkmark.circle": ring(tick(.98, 1.7)), "checkmark.seal": U("badge-check"), "circle": O(0, 0, 10), "circle.fill": C(0, 0, 10.8), "hourglass": U("hourglass"), "beach.umbrella": umbrella,
 "person.fill.xmark": person_x, "person.badge.key": (person - C(9, -1, 4.4) - R(6.6, -2, 7, 13, 1)) + O(9, -1, 2.3, 1.6) + L("9,1.4 9,8.8", 1.6) + L("9,5 11.4,5", 1.5) + L("9,8.2 11.4,8.2", 1.5),
 "person.3": person.t(.78, 0, 1) + sum((O(x, -3.6, 2.5) + P(f"M{x * 1.42},7.4 v-1.2 a3.6 3.6 0 0 0 -3.6 -3.6", 1.6) if x > 0 else O(x, -3.6, 2.5) + P(f"M{x * 1.42},7.4 v-1.2 a3.6 3.6 0 0 1 3.6 -3.6", 1.6) for x in (-9, 9)), G()), "gauge.with.dots.needle.100percent": U("gauge") + sum((C(12 + 6.6 * math.cos(math.radians(a)), 14 - 6.6 * math.sin(math.radians(a)), .95) for a in (0, 90, 135, 180)), G()),
 "exclamationmark.octagon": P(OCT) + bang(.95, 1.8), "exclamationmark.octagon.fill": F(OCT).out(.7) - bang(1, 2.1), "xmark.octagon.fill": F(OCT).out(.7) - cross(3.4, 1.9),
 "bell": bell, "bell.fill": bell_fill, "bell.badge": bell_badge, "bell.badge.fill": bell_badge_fill, "alarm": alarm, "alarm.fill": alarm_fill, "sun.max": sun(False), "sun.max.fill": sun(True), "gearshape": gear(False), "gearshape.fill": gear(True),
 "lock.fill": lock_fill, "iphone": RO(-6.2, -10.4, 12.4, 20.8, 2.8, 1.5) + L("-1.6,7.6 1.6,7.6", 1.4), "lock.iphone": RO(-6.2, -10.4, 12.4, 20.8, 2.8, 1.5) + lock_fill.t(.42, 0, .1),
 "doc.on.clipboard": LU("clipboard-paste", 1.0), "lock.circle": ring(lock_fill.t(.52, 0, .2)), "plus": plus(8.2, 1.9), "minus": L("-8,0 8,0", 1.9), "pencil": pencil, "trash": U("trash"), "info.circle": ring(eye_i(1.5).t(.92)), "info.circle.fill": disc(eye_i(1.8)),
 "archivebox": RO(-10.6, -8.6, 21.2, 5, 1.4) + P("M-9,-3.6 V6.4 a2.6 2.6 0 0 0 2.6 2.6 H6.4 a2.6 2.6 0 0 0 2.6 -2.6 V-3.6") + L("-3,.6 3,.6"),
 "arrow.clockwise": U("cw", 1.7), "arrow.counterclockwise": U("ccw", 1.7), "arrow.counterclockwise.circle": ring(U("ccw", 2.4).t(.5, -6, -6)), "arrow.down": arrow(180), "arrow.up": arrow(0), "arrow.down.circle": ring(arrow(180, 2.4).t(.62)), "arrow.up.forward": L("-5.4,5.4 5.2,-5.2", 1.7) + L("-3.4,-5.4 5.4,-5.4 5.4,3.4", 1.7),
 "arrow.up.forward.square": RO(-9, -9, 18, 18, 3.4) + L("-3.6,3.6 3.4,-3.4") + L("-2.2,-3.6 3.6,-3.6 3.6,2.2"), "arrow.down.doc": doc + L("0,-3 0,6.6") + L("-3.4,3.4 0,6.8 3.4,3.4"), "arrow.up.doc": doc + L("0,7 0,-2.2") + L("-3.4,1 0,-2.4 3.4,1"),
 "arrow.uturn.backward": P("M-9.4,-3.6 H4 a5.8 5.8 0 0 1 0 11.6 H-1", 1.8) + L("-4.4,-9 -9.8,-3.6 -4.4,1.8", 1.8), "arrow.uturn.backward.circle": ring((P("M-9.4,-3.6 H4 a5.8 5.8 0 0 1 0 11.6 H-1", 2.8) + L("-4.4,-9 -9.8,-3.6 -4.4,1.8", 2.8)).t(.5, 0, .2)), "arrow.triangle.2.circlepath": arrows_circle,
 "binoculars": U("binoculars"), "book.closed": U("book"), "book.closed.fill": (F("M6.5,1.2 H19 a1.8 1.8 0 0 1 1.8 1.8 V21 a1.8 1.8 0 0 1 -1.8 1.8 H6.5 A3.3 3.3 0 0 1 3.2,19.5 V4.5 A3.3 3.3 0 0 1 6.5,1.2 Z") - L("6.5,19.6 19.4,19.6", 1.9)), "book.fill": (F("M-1,-7 C-3,-9 -7,-9.4 -11.6,-8.6 V7 C-7,6.2 -3,6.8 -1,8.6 Z").out(.4) + F("M1,-7 C3,-9 7,-9.4 11.6,-8.6 V7 C7,6.2 3,6.8 1,8.6 Z").out(.4)),
 "books.vertical": books, "books.vertical.fill": books_fill, "checkmark": tick(1.75, 2.0), "chevron.backward": chev("l"), "chevron.forward": chev("r"), "chevron.left": chev("l"), "chevron.right": chev("r"), "chevron.up": chev("u", 2), "chevron.down": chev("d", 2), "chevron.up.chevron.down": L("-4.4,-3 0,-7.2 4.4,-3", 1.6) + L("-4.4,3 0,7.2 4.4,3", 1.6),
 "clock.arrow.circlepath": history, "clock.fill": clock_fill, "doc": doc, "doc.text": doc_text, "doc.questionmark": doc + quest(1.6).t(.72, 0, 2.2), "doc.viewfinder": viewfinder(doc_text.t(.52)), "doc.viewfinder.fill": viewfinder((F(PAGE).out(.8) - L("-4,1.4 4,1.4", 2) - L("-4,5.6 4,5.6", 2)).t(.52)),
 "envelope": RO(-11.6, -8, 23.2, 16, 2.6) + P("M-10.8,-7 L-1.9,1 a2.9 2.9 0 0 0 3.8 0 L10.8,-7") + L("-10.8,7 -3.2,.2") + L("10.8,7 3.2,.2"),
 "externaldrive.fill": drive_fill, "externaldrive.badge.exclamationmark": badge(drive, bang(.5, 1.5), 9.4, 7), "eye": U("eye") + O(12, 12, 3.2), "folder": U("folder") + L("2,10 22,10", 1.5), "fork.knife": U("utensils", 1.7), "globe": O(12, 12, 10) + U("globe") , "globe.europe.africa.fill": C(12, 12, 10.8) - U("earth", 1.7),
 "hammer": U("hammer"), "hammer.fill": UF("hammer") + F("M21.5 11.5 L19.586 9.586 A2 2 0 0 1 19 8.172 v-.344 a2 2 0 0 0 -.586 -1.414 l-1.657 -1.657 A6 6 0 0 0 12.516 3 H9 l1.243 1.243 A6 6 0 0 1 12 8.485 V10 l2 2 h1.172 a2 2 0 0 1 1.414 .586 L18.5 14.5 Z"), "hand.raised": U("hand"), "icloud.fill": UF("cloud"), "ladybug": U("bug"), "link": U("link"), "link.badge.plus": badge(LU("link", .96), plus(2.3, 1.5), 8, 7), "mic": U("mic") + RO(9, 2, 6, 13, 3), "mic.fill": U("mic") + R(8.4, 1.4, 7.2, 14.2, 3.6), "minus.circle.fill": disc(L("-4.8,0 4.8,0", 1.9)), "minus.circle": ring(L("-4.6,0 4.6,0", 1.7)),
 "number": L("-2.2,-9.8 -5.2,9.8", 1.7) + L("5,-9.8 2,9.8", 1.7) + L("-8.2,-3.6 9,-3.6", 1.7) + L("-9.2,3.6 8,3.6", 1.7), "paintpalette.fill": UF("palette") - C(13.5, 6.4, 1.7) - C(17.6, 10.5, 1.7) - C(6.6, 12.6, 1.7) - C(8.5, 7.5, 1.7),
 "pause.fill": R(-6.6, -8, 4.6, 16, 1.2) + R(2, -8, 4.6, 16, 1.2), "pause.circle.fill": disc(R(-4, -4.6, 2.6, 9.2, .8) + R(1.4, -4.6, 2.6, 9.2, .8)), "play.fill": F("M-5.4,-7.2 L7,0 L-5.4,7.2 Z").out(1.2), "play.circle.fill": disc(F("M-2.6,-4 L4.4,0 L-2.6,4 Z").out(.7)), "play.rectangle": RO(-11, -8, 22, 16, 3) + F("M-2.6,-3.4 L3.4,0 L-2.6,3.4 Z").out(.6), "stop.fill": R(-7.2, -7.2, 14.4, 14.4, 2.2), "stop.circle": ring(R(-3.8, -3.8, 7.6, 7.6, 1.2)),
 "pencil.and.list.clipboard": LU("clipboard-pen-line", 1.06), "photo": photo, "photo.on.rectangle": (photo.t(.86, 2.2, 2) + P("M-10.8,3.4 H-11 a2 2 0 0 1 -2 -2 V-6.6 a2.8 2.8 0 0 1 2.8 -2.8 H5.8 a2 2 0 0 1 2 2 V-7.2")),
 "plus.square.on.square": squares2 + plus(3.6, 1.6).t(1, 3.3, -3.3), "qrcode.viewfinder": viewfinder(sum((RO(x, y, 3.6, 3.6, .4, 1.4) for x, y in ((-5, -5), (1.4, -5), (-5, 1.4))), G()) + R(1, 1, 1.8, 1.8, .2) + R(4, 4, 1.8, 1.8, .2) + R(4, 1, 1.8, 1.8, .2) + R(1, 4, 1.8, 1.8, .2)),
 "questionmark.circle": ring(quest(1.7).t(.98)), "questionmark.square.dashed": (RO(-9, -9, 18, 18, 3.4) - sum((R(-1, -11, 2, 4, .1).t(1, dx, 0, 0) + R(-1, 7, 2, 4, .1).t(1, dx, 0) + R(-11, -1, 4, 2, .1).t(1, 0, dx) + R(7, -1, 4, 2, .1).t(1, 0, dx) for dx in (-3.4, 3.4)), G())) + quest(1.7).t(.95),
 "rectangle.compress.vertical": L("-9,-1.9 9,-1.9") + L("-9,1.9 9,1.9") + L("0,-10.6 0,-5") + L("-2.8,-7.4 0,-4.8 2.8,-7.4") + L("0,10.6 0,5") + L("-2.8,7.4 0,4.8 2.8,7.4"), "rectangle.stack.fill": R(-10.6, -2.6, 21.2, 12.4, 2.8) + L("-8,-5.6 8,-5.6", 1.7) + L("-5.8,-9 5.8,-9", 1.7), "rectangle.grid.1x2": RO(-9.4, -9, 18.8, 7.4, 2) + RO(-9.4, 1.6, 18.8, 7.4, 2), "list.bullet.rectangle": RO(-11, -8.4, 22, 16.8, 3) + row3(-3, (-3.8, 0, 3.8), 7, 1.4) + sum((C(-6.6, y, 1) for y in (-3.8, 0, 3.8)), G()),
 "safari": O(12, 12, 10) + U("compass"), "slider.horizontal.3": sliders, "sparkles": F(LUCIDE["sparkle"]).t(.84, 4.6, 4) + F(LUCIDE["sparkle"]).t(.42, 1.4, 4.4) + F(LUCIDE["sparkle"]).t(.3, 9, -.6), "square.and.arrow.down": share_dn, "square.and.arrow.up": share_up, "square.and.pencil": (P("M2.4,-8.6 H-6 a3 3 0 0 0 -3 3 V6.4 a3 3 0 0 0 3 3 H6 a3 3 0 0 0 3 -3 V-2") - pencil.t(1, 2.6, -2.6).out(1.1)) + pencil.t(1, 2.6, -2.6),
 "square.grid.3x3": grid9, "square.grid.3x3.fill": grid9_fill, "square.stack.3d.up.fill": UF("layer1") + P("M2.4,12 L11.2,16 a2 2 0 0 0 1.6 0 L21.6,12", 2.2) + P("M2.4,16.8 L11.2,20.8 a2 2 0 0 0 1.6 0 L21.6,16.8", 2.2), "star": U("star"), "star.fill": UF("star"), "stethoscope": stethoscope,
 "tablecells": RO(-11, -8.6, 22, 17.2, 3) + L("-10.6,-3 10.6,-3", 1.4) + L("-10.6,2.8 10.6,2.8", 1.4) + L("-3.8,-8 -3.8,8", 1.4) + L("3.8,-8 3.8,8", 1.4), "timer": timer, "tray": U("tray"), "xmark": cross(7.4, 2.0), "zzz": L("-9.6,1 -3.4,1 -9.6,8.6 -3.2,8.6", 1.9) + L("-1.6,-5 3.4,-5 -1.6,1.2 3.6,1.2", 1.7) + L("5.4,-10.4 9.4,-10.4 5.4,-5.6 9.6,-5.6", 1.5),
 "line.3.horizontal.decrease.circle": ring(L("-6,-3.6 6,-3.6", 1.7) + L("-4,.4 4,.4", 1.7) + L("-2,4.4 2,4.4", 1.7)), "line.3.horizontal.decrease.circle.fill": disc(L("-6,-3.6 6,-3.6", 1.7) + L("-4,.4 4,.4", 1.7) + L("-2,4.4 2,4.4", 1.7)), "line.3.horizontal": row3(-8.4, (-5, 0, 5), 8.4, 1.7), "magnifyingglass": O(-2, -2, 6.8, 1.9) + L("3.2,3.2 8.6,8.6", 2.1), "ellipsis": C(-7.6, 0, 1.9) + C(0, 0, 1.9) + C(7.6, 0, 1.9),
 "cup.and.saucer": cup + L("-9,11 7,11"), "cup.and.heat.waves": cup + warm.t(1, -1, 1.6),
 "moon": LU("moon", 1.05, 1.7), "chart.bar": LU("chart-no-axes-column-increasing", 1.0, 2.6),
 "moon.zzz": P("M20.985 12.486a9 9 0 1 1-9.473-9.472c.405-.022.617.46.402.803a6 6 0 0 0 8.268 8.268c.344-.215.825-.004.803.401", 1.7).t(1, -13, -11) + P("M1.4,-10.6 H6 L1.4,-5 H6|M8.2,-12.6 H11.4 L8.2,-8.8 H11.4", 1.5),
   "figure.walk": C(1, -9.4, 2.2) + P("M.4,-5.6 L-.8,1 L3.4,4.6 L4.8,10.4|M-.8,1 L-2.2,5.8 L-5.6,10.2|M.2,-5.2 L-4,-2.6 L-4.8,1.4|M.8,-5 L3,-1.4 L6.2,-.2", 2.3),
 "studentdesk": R(-5, -11, 10, 6.6, 1.6) + R(-11, -2.6, 22, 2, 1) + R(-4, .8, 8, 2.6, 1.1) + L("-7.6,-1.6 -9.4,10.6", 1.8) + L("7.6,-1.6 9.4,10.6", 1.8) + L("-8.4,6.2 8.4,6.2", 1.6),
 "sidebar.left": RO(-10.6, -8.4, 21.2, 16.8, 3) + L("-3.6,-8 -3.6,8", 1.5) + L("-8,-4.4 -6.2,-4.4", 1.3) + L("-8,-1.4 -6.2,-1.4", 1.3),
 "function": P("M4.6,-9 C2,-10 .4,-8.6 -.2,-6 L-3,6.4 C-3.6,8.8 -5.2,10 -7.6,9", 1.8) + L("-5,-2.6 3.4,-2.6", 1.6), "atom": U("atom") + C(12, 12, 1.8), "testtube.2": U("tubes"), "music.note": P("M2,7 V-9 C3,-6 8,-6 7,-.6", 1.9) + E(-1.6, 7.2, 4.3, 3.4), "figure.run": C(3.4, -9.4, 2.2) + P("M-5.6,-3.6 L-2.4,-6 L1.6,-5.4 L-1,1 L3,4.4 L1.6,10.4|M1.6,-5.4 L4,-1.8 L7.8,-1.8|M-1.4,2.4 L-3.4,6.2 L-8,6.4", 2.3), "laptopcomputer": P("M-7.6,5 V-5.6 a2 2 0 0 1 2 -2 H5.6 a2 2 0 0 1 2 2 V5") + R(-12, 5, 24, 2.4, 1.2), "theatermasks.fill": ((F("M-10.6,-1 C-10.6,7 -7,10.6 -4.6,10.6 C-2.2,10.6 1.4,7 1.4,-1 C1.4,-2.6 -10.6,-2.6 -10.6,-1 Z") - C(-7, 2, 1.1) - C(-2.4, 2, 1.1) - P("M-7,7.4 Q-4.6,5.2 -2.2,7.4", 1.2)) - F(LUCIDE["mask1"]).t(1, -11, -13).out(1.6)) + (F(LUCIDE["mask1"]).t(1, -11, -13).out(.6) - C(2.8, -7, 1.1) - C(7.2, -7, 1.1) - P("M2.6,-2.6 Q5,-.2 7.4,-2.6", 1.2)),
 "leaf.fill": UF("leaf") + P("M2 21a5 5 0 0 1 2.911-4.544C7.613 15.212 8.351 15.24 11 13", 1.9), "building.columns": U("roof") + L("3,22 21,22") + sum((L(f"{x},11 {x},18") for x in (6, 10, 14, 18)), G()), "building.columns.fill": UF("roof") + L("3,22 21,22", 2.2) + L("4.6,19 19.4,19", 1.6) + sum((L(f"{x},9.6 {x},17", 2.2) for x in (6.4, 12, 17.6)), G()), "character.book.closed.fill": (F("M6.5,1.2 H19 a1.8 1.8 0 0 1 1.8 1.8 V21 a1.8 1.8 0 0 1 -1.8 1.8 H6.5 A3.3 3.3 0 0 1 3.2,19.5 V4.5 A3.3 3.3 0 0 1 6.5,1.2 Z") - L("6.5,19.6 19.4,19.6", 1.9) - L("8.4,13.4 12,5 15.6,13.4", 1.6) - L("9.6,10.8 14.4,10.8", 1.5)), "flag.fill": UF("flag") + L("4,3.6 4,22", 1.9), "camera.fill": UF("camera") - O(12, 13, 3.9, 1.6), "heart.fill": UF("heart"), "brain.head.profile": U("brain"),
 "waveform": sum((R(x - .9, -h, 1.8, 2 * h, .9) for x, h in ((-10, 1.6), (-6, 4.6), (-2, 9), (2, 5.6), (6, 7.4), (10, 2.4))), G()), "film": RO(-10.6, -8.4, 21.2, 16.8, 3) + L("-5.6,-8 -5.6,8", 1.4) + L("5.6,-8 5.6,8", 1.4) + L("-5.6,0 5.6,0", 1.4) + sum((L(f"{x},{y} {x + 4.6},{y}", 1.3) for x in (-10.2, 5.8) for y in (-3.4, 0, 3.4)), G()),
 "doc.zipper": doc + sum((R(x, y, 2.2, 1.7, .4) for x, y in ((-2.2, -9.6), (0, -7.4), (-2.2, -5.2), (0, -3), (-2.2, -.8))), G()) + RO(-1.9, 2.4, 3.8, 5, 1.2, 1.4), "doc.richtext": doc + RO(-4, -1.6, 8, 5, 1, 1.3) + L("-4,6.6 4,6.6", 1.4),
}
CASES = {"room": "mappin.and.ellipse"}

class PathPen(BasePen):
    def __init__(self): super().__init__(None); self.d = []
    @staticmethod
    def f(v): return f"{v:.2f}".rstrip("0").rstrip(".").replace("-0", "-0") if abs(v) > .004 else "0"
    def pt(self, p): return f"{self.f(p[0])},{self.f(p[1])}"
    def _moveTo(self, p): self.d.append("M" + self.pt(p))
    def _lineTo(self, p): self.d.append("L" + self.pt(p))
    def _curveToOne(self, a, b, c): self.d.append(f"C{self.pt(a)} {self.pt(b)} {self.pt(c)}")
    def _qCurveToOne(self, a, b): self.d.append(f"Q{self.pt(a)} {self.pt(b)}")
    def _closePath(self): self.d.append("Z")

class SkiaPen(BasePen):   # preview only
    def __init__(self, q): super().__init__(None); self.q = q
    def _moveTo(self, p): self.q.moveTo(*p)
    def _lineTo(self, p): self.q.lineTo(*p)
    def _curveToOne(self, a, b, c): self.q.cubicTo(*a, *b, *c)
    def _qCurveToOne(self, a, b): self.q.quadTo(*a, *b)
    def _closePath(self): self.q.close()

def res(name): return "ic_" + name.replace(".", "_")
def main():
    folder = OUT / "res/drawable"; folder.mkdir(parents=True, exist_ok=True)
    for old in folder.glob("ic_*.xml"):
        if not old.name.startswith("ic_launcher"): old.unlink()   # the app icon is not ours
    svgs = {}
    for name, g in I.items():
        p = pathops.Path(g.p); p.simplify(fix_winding=True)
        x0, y0, x1, y1 = p.bounds; p = p.transform(1, 0, 0, 1, -x0, -y0); w, h = x1 - x0, y1 - y0
        pen = PathPen(); p.draw(pen); d = "".join(pen.d); svgs[name] = (d, w, h)
        (folder / f"{res(name)}.xml").write_text(f'''<vector xmlns:android="http://schemas.android.com/apk/res/android" android:width="{w:.2f}dp" android:height="{h:.2f}dp" android:viewportWidth="{w:.2f}" android:viewportHeight="{h:.2f}">
    <path android:fillColor="#FF000000" android:pathData="{d}" />
</vector>
''', "utf-8", newline="\n")
    kt = ["// Generated by android/tools/icons.py. Do not edit.", "package sk.simondev.tabula.design", "",
          "/** SF Symbol name (as in the Swift code and in stored subjects) -> our own drawable. */", "internal val iconTable: Map<String, Int> = mapOf("]
    kt += [f'    "{n}" to R.drawable.{res(n)},' for n in sorted(I)] + [")", ""]
    target = OUT / "kotlin/sk/simondev/tabula/design/IconTable.kt"; target.parent.mkdir(parents=True, exist_ok=True)
    target.write_text("\n".join(kt), "utf-8", newline="\n"); print(len(I), "icons")
    if len(sys.argv) > 1:
        import skia
        k, cols = 100, 16; rows = -(-len(svgs) // cols); s = skia.Surface(k * cols, k * rows); c = s.getCanvas(); c.clear(0xFFFFFFFF); font = skia.Font(None, 9)
        for i, (n, (d, w, h)) in enumerate(svgs.items()):
            c.save(); c.translate((i % cols) * k + 50 - w * 1.5, (i // cols) * k + 44 - h * 1.5); c.scale(3, 3)
            q = skia.Path(); parse_path(d, SkiaPen(q)); c.drawPath(q, skia.Paint(AntiAlias=True)); c.restore()
            c.drawString(n[-19:], (i % cols) * k + 2, (i // cols) * k + 96, font, skia.Paint(Color=0xFF0000FF))
        s.makeImageSnapshot().save(sys.argv[1])
if __name__ == "__main__": main()
