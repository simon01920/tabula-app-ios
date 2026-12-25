#!/usr/bin/env python3
"""Realistic timetable pictures with ground truth, for measuring the photo import on real pixels.

    py -3 scripts/import-images.py        # needs Chrome, Pillow, numpy, opencv; writes Tests/Fixtures/import-images/

Every name is invented. `truth.json` lists per picture: days, and lessons as [day 1-7, start, end|null, subject, room|null,
teacher|null]. .github/workflows/import-ocr.yml runs Apple Vision over the pictures; `ImportImageEvalTests` scores the
parser on what Vision saw.
"""
import json, os, pathlib, subprocess, sys, tempfile
import cv2
import numpy as np

ROOT = pathlib.Path(__file__).resolve().parent.parent
OUT = ROOT / "Packages/TimetableCore/Tests/Fixtures/import-images"
CHROME = os.environ.get("CHROME", r"C:\Program Files\Google\Chrome\Application\chrome.exe")
TRUTH = {}


def shot(name, html, w, h, scale=2):
    with tempfile.TemporaryDirectory(ignore_cleanup_errors=True) as tmp:
        page = pathlib.Path(tmp, "p.html")
        page.write_text("<!doctype html><meta charset=utf-8><style>*{box-sizing:border-box}body{margin:0;background:#fff;"
                        "font-family:Arial}table{border-collapse:collapse}</style>" + html, encoding="utf-8")
        png = pathlib.Path(tmp, "p.png")
        subprocess.run([CHROME, "--headless=new", "--disable-gpu", "--hide-scrollbars", f"--user-data-dir={tmp}/u",
                        f"--window-size={w},{h}", f"--force-device-scale-factor={scale}", f"--screenshot={png}",
                        page.as_uri()], check=True, capture_output=True, timeout=90)
        image = cv2.imdecode(np.frombuffer(png.read_bytes(), np.uint8), cv2.IMREAD_COLOR)
    save(name, image)
    return image


def save(name, image, quality=88):
    OUT.mkdir(parents=True, exist_ok=True)
    (OUT / f"{name}.jpg").write_bytes(cv2.imencode(".jpg", image, [cv2.IMWRITE_JPEG_QUALITY, quality])[1].tobytes())


def photo(name, image, quad, size=(3024, 2268), shade=0.45, blur=1.2, noise=5, seed=1):
    """A phone photo: the page in perspective on a desk, uneven light, blur, sensor noise."""
    rng = np.random.default_rng(seed)
    w, h = size
    desk = np.full((h, w, 3), (70, 95, 125), np.float32) + rng.normal(0, 6, (h, 1, 3))
    ih, iw = image.shape[:2]
    pad = int(iw * 0.05)
    page = cv2.copyMakeBorder(image, pad, pad, pad, pad, cv2.BORDER_CONSTANT, value=(250, 250, 250))
    ih, iw = page.shape[:2]
    m = cv2.getPerspectiveTransform(np.float32([[0, 0], [iw, 0], [iw, ih], [0, ih]]),
                                    np.float32([[x * w, y * h] for x, y in quad]))
    warped = cv2.warpPerspective(page, m, size, flags=cv2.INTER_AREA).astype(np.float32)
    mask = cv2.warpPerspective(np.ones((ih, iw), np.float32), m, size)[..., None]
    out = desk * (1 - mask) + warped * mask
    x, y = np.meshgrid(np.linspace(0, 1, w), np.linspace(0, 1, h))
    out *= (1 - shade * (0.6 * x + 0.4 * y))[..., None]
    out = cv2.GaussianBlur(out, (0, 0), blur) + rng.normal(0, noise, out.shape)
    save(name, np.clip(out, 0, 255).astype(np.uint8), 80)


# ---- content ----

ASC_STARTS = "7:00 7:50 8:40 9:30 10:20 11:10 12:00 12:50 13:50 14:40 15:30 16:20 17:10".split()
ASC = [  # day, first period, span, subject, room, colour
    (1, 2, 6, "prax", "aaa", "#e83430"), (2, 2, 1, "SPAJ", "3P1", "#ffff7a"), (2, 3, 2, "SAL", "3S1", "#ffff7a"),
    (2, 5, 1, "SPAJ", "Aula", "#ffff7a"), (2, 8, 2, "TPVAJ1", "Aula", "#ffff7a"), (2, 10, 1, "TPVAJ1", "3S1", "#ffff7a"),
    (3, 3, 1, "MPV", "1S1", "#489edb"), (3, 4, 1, "ZaExk", "3P1", "#ffff7a"),
    (3, 8, 2, "Muzejná pedagogika", "H5S1", "#d067ba"), (4, 3, 3, "Teor. a prax vyuč. hist. I", "H4P1", "#d067ba"),
    (4, 6, 2, "Reg. dej. vo vyuč. dej. str.", "H4P1", "#d067ba"), (5, 9, 1, "MPV", "Aula", "#489edb"),
    (5, 12, 1, "SAL", "Aula", "#ffff7a")]


def asc():
    td = "border:2px solid #000;height:54px;"
    head = "".join(f"<td style='{td}height:19px;background:#f3c4fa;width:74px'>{i+1}</td>" for i in range(13))
    times = "".join(f"<td style='{td}height:19px;background:#f3c4fa'>{t.replace(':', '.')}</td>" for t in ASC_STARTS)
    rows = ""
    for d, label in enumerate("Po Ut St Št Pi".split(), 1):
        rows += f"<tr><td style='{td}background:#f3c4fa;font-weight:bold'>{label}</td>"
        p = 1
        while p <= 13:
            hit = next((l for l in ASC if l[0] == d and l[1] == p), None)
            if hit:
                rows += (f"<td colspan={hit[2]} style='{td}background:{hit[5]}'><b>{hit[3]}</b>"
                         f"<div style='text-align:right;padding-right:18px;font-size:10px'>{hit[4]}</div></td>")
                p += hit[2]
            else:
                rows += f"<td style='{td}background:#c0c0c0'></td>"
                p += 1
        rows += "</tr>"
    html = (f"<table style='font-size:11px;text-align:center;table-layout:fixed;width:1000px'><tr><td style='{td}height:19px;"
            f"background:#1840f0;color:#fff;width:34px'>→</td>{head}</tr><tr><td style='{td}height:19px;background:#1840f0;"
            f"color:#fff'>←</td>{times}</tr>{rows}</table>")
    lessons = [[d, ASC_STARTS[p - 1], None, s, r, None] for d, p, n, s, r, _ in ASC]
    for (d, p, n, *_), lesson in zip(ASC, lessons):
        lesson.append(n)
    return html, lessons


BELLS = ["7:10-7:55", "8:00-8:45", "8:55-9:40", "9:50-10:35", "10:55-11:40", "11:50-12:35", "12:45-13:30", "13:40-14:25", "14:30-15:15"]


def bakalari():
    """Czech school system look: abbreviation in the middle, teacher code below, room top right; halves for groups."""
    data = {1: [None, "M Nov 204", "ČJL Dvo 112", "AJ Kuč U3|AJ Beč U5", "F Hor LF", "D Pro 112", "TV Sýk TV1"],
            2: ["AJ Kuč U3", "ČJL Dvo 112", "M Nov 204", "CH Mal LCH", "ZSV Pro 112", "IVT Ber PC1|IVT Kra PC2"],
            3: [None, "BI Zel LBI", "M Nov 204", "NJ Web U7|FJ Roc U8", "ČJL Dvo 112", "Z Hor 112", "HV Lis HV"],
            4: [None, "F Hor LF", "F Hor LF", "M Nov 204", "AJ Kuč U3|AJ Beč U5", "D Pro 112", None, "TV Sýk TV1"],
            5: [None, "ČJL Dvo 112", "CH Mal 112", "BI Zel 112", "NJ Web U7|FJ Roc U8", "M Nov 204"]}
    td = "border:1px solid #9ab;"
    head = "".join(f"<td style='{td}background:#e8eef4;width:104px;height:44px'><b>{i}</b><br><span style='font-size:10px'>"
                   f"{b.replace('-', ' - ')}</span></td>" for i, b in enumerate(BELLS))
    rows, lessons = "", []

    def cell(text, half):
        s, t, r = text.split()
        size = 15 if half else 20
        return (f"<div style='position:relative;height:{33 if half else 66}px;background:#f7fbff;{'border-bottom:1px solid #9ab' if half else ''}'>"
                f"<span style='position:absolute;right:4px;top:2px;font-size:10px'>{r}</span>"
                f"<b style='font-size:{size}px;line-height:{20 if half else 42}px'>{s}</b><div style='font-size:10px'>{t}</div></div>")

    for d, label in enumerate("Po Út St Čt Pá".split(), 1):
        rows += f"<tr><td style='{td}background:#e8eef4;font-weight:bold;width:52px'>{label}<br><span style='font-size:10px'>{d + 6}.9.</span></td>"
        for p in range(9):
            text = data[d][p] if p < len(data[d]) else None
            parts = text.split("|") if text else []
            rows += f"<td style='{td}height:68px;padding:0'>{''.join(cell(x, len(parts) > 1) for x in parts)}</td>"
            for x in parts:
                s, t, r = x.split()
                lessons.append([d, *BELLS[p].split("-"), s, r, t])
        rows += "</tr>"
    return (f"<div style='padding:14px'><h2 style='margin:4px 0 12px'>Rozvrh třídy 2.B</h2><table style='text-align:center;font-size:14px'>"
            f"<tr><td style='{td}background:#e8eef4'></td>{head}</tr>{rows}</table></div>"), lessons


UNI = [(1, "8:00", "9:40", "Matematická analýza 1", "Prednáška", "AB300", "doc. Horváth"),
       (1, "10:00", "11:40", "Programovanie v C", "Cvičenie", "PC-12", "Ing. Malý"),
       (1, "13:00", "14:40", "Fyzika", "Prednáška", "AB150", "prof. Krátka"),
       (2, "9:00", "10:40", "Lineárna algebra", "Seminár", "C208", "Mgr. Biela"),
       (2, "11:00", "12:40", "Matematická analýza 1", "Cvičenie", "C104", "Mgr. Biela"),
       (3, "8:00", "9:40", "Úvod do inžinierstva", "Prednáška", "AB300", "prof. Sokol"),
       (3, "12:00", "13:40", "Angličtina B2", "Seminár", "J21", "PhDr. Veselá"),
       (4, "10:00", "11:40", "Lineárna algebra", "Prednáška", "AB150", "doc. Horváth"),
       (4, "14:00", "16:40", "Fyzika", "Laboratórium", "L3", "Ing. Malý"),
       (5, "9:00", "10:40", "Programovanie v C", "Prednáška", "AB300", "doc. Rybár")]


def minutes(t):
    h, m = t.split(":")
    return int(h) * 60 + int(m)


def uni_week(dark=False):
    """A calendar-style week: days across, an hour scale down the side, lessons as coloured blocks."""
    bg, fg, line = ("#16181d", "#eee", "#333844") if dark else ("#fff", "#222", "#ddd")
    out = f"<div style='position:relative;width:1100px;height:860px;background:{bg};color:{fg}'>"
    for d, label in enumerate("Pondelok Utorok Streda Štvrtok Piatok".split()):
        out += f"<b style='position:absolute;left:{70 + d * 204}px;width:200px;top:14px;text-align:center'>{label}</b>"
    for h in range(7, 19):
        y = 50 + (h - 7) * 66
        out += (f"<div style='position:absolute;left:60px;right:0;top:{y}px;border-top:1px solid {line}'></div>"
                f"<span style='position:absolute;left:12px;top:{y - 8}px;font-size:13px'>{h}:00</span>")
    colours = dict(zip(sorted({l[3] for l in UNI}), ["#3f6fd8", "#c2542d", "#2c8a5b", "#8b4fb8", "#b88a1e", "#b23a5e"]))
    lessons = []
    for d, a, b, s, kind, room, teacher in UNI:
        top, height = 50 + (minutes(a) - 420) * 1.1, (minutes(b) - minutes(a)) * 1.1
        out += (f"<div style='position:absolute;left:{72 + (d - 1) * 204}px;width:196px;top:{top}px;height:{height}px;background:{colours[s]};"
                f"color:#fff;border-radius:6px;padding:6px 8px;font-size:13px;line-height:18px'><b>{s}</b><br>{a} - {b}<br>{kind} · {room}<br>{teacher}</div>")
        lessons.append([d, a, b, s, room, teacher])
    return out + "</div>", lessons


def uni_no_times():
    """The same week without times printed in the blocks: the hour scale is the only clue."""
    html, lessons = uni_week()
    for _, a, b, *_ in UNI:
        html = html.replace(f"<br>{a} - {b}<br>", "<br>")
    return html, lessons


COLUMNS_DE = {1: ["Mathematik", "Mathematik", "Deutsch", "Englisch", "Sport", "Sport"], 2: ["Biologie", "Deutsch", "Kunst", "Kunst", "Physik", ""],
              3: ["Englisch", "Chemie", "Mathematik", "Geschichte", "Religion", "Musik"], 4: ["Deutsch", "Physik", "Erdkunde", "Mathematik", "Englisch", ""],
              5: ["Geschichte", "Englisch", "Chemie", "Deutsch", "Biologie", ""]}
DE_TIMES = ["7:45-8:30", "8:30-9:15", "9:35-10:20", "10:20-11:05", "11:20-12:05", "12:05-12:50"]


def columns(font="Arial", rule="1px solid #444", size=17, jitter=False):
    """A plain table made by a pupil: days across, times down the side, a break row."""
    td = f"border:{rule};padding:9px 6px;text-align:center;"
    rows, lessons = "", []
    for p, t in enumerate(DE_TIMES):
        if p in (2, 4):
            rows += f"<tr><td style='{td}padding:3px' colspan=6><i>Pause</i></td></tr>"
        rows += f"<tr><td style='{td}'>{t}</td>"
        for d in range(1, 6):
            s = COLUMNS_DE[d][p]
            tilt = f"display:inline-block;transform:rotate({((d * 7 + p * 5) % 5) - 2}deg)" if jitter else ""
            rows += f"<td style='{td}'><span style='{tilt}'>{s}</span></td>"
            if s:
                lessons.append([d, *t.split("-"), s, None, None])
        rows += "</tr>"
    head = "".join(f"<td style='{td}width:150px'><b>{x}</b></td>" for x in "Montag Dienstag Mittwoch Donnerstag Freitag".split())
    return (f"<div style=\"padding:24px;font-family:'{font}';font-size:{size}px\"><h2 style='margin:0 0 14px'>Stundenplan 7c</h2>"
            f"<table><tr><td style='{td}width:120px'>Zeit</td>{head}</tr>{rows}</table></div>"), lessons


def vulcan():
    """Polish register look: number and hours on the left, "subject / teacher / room" lines in the cell."""
    times = ["8:00-8:45", "8:50-9:35", "9:45-10:30", "10:50-11:35", "11:45-12:30", "12:40-13:25", "13:30-14:15"]
    data = {1: ["matematyka|Kowalska A.|14", "język polski|Nowak J.|21", "historia|Wójcik P.|8", "fizyka|Lis M.|30", "wf|Zając T.|sala g."],
            2: ["język angielski|Duda K.|11", "matematyka|Kowalska A.|14", "chemia|Maj E.|32", "język polski|Nowak J.|21", "geografia|Bąk R.|17", "religia|Wrona S.|5"],
            3: ["biologia|Maj E.|32", "język polski|Nowak J.|21", "język polski|Nowak J.|21", "matematyka|Kowalska A.|14", "informatyka|Lis M.|K1"],
            4: ["", "historia|Wójcik P.|8", "język angielski|Duda K.|11", "wf|Zając T.|sala g.", "wf|Zając T.|sala g.", "matematyka|Kowalska A.|14", "plastyka|Bąk R.|9"],
            5: ["fizyka|Lis M.|30", "geografia|Bąk R.|17", "matematyka|Kowalska A.|14", "język angielski|Duda K.|11", "godz. wych.|Nowak J.|21"]}
    td = "border:1px solid #ccc;padding:6px 8px;vertical-align:top;"
    rows, lessons = "", []
    for p, t in enumerate(times):
        rows += f"<tr><td style='{td}'>{p + 1}</td><td style='{td}white-space:nowrap'>{t.replace('-', ' - ')}</td>"
        for d in range(1, 6):
            text = data[d][p] if p < len(data[d]) else ""
            rows += f"<td style='{td}height:66px'>" + (("<b>%s</b><br><span style='font-size:12px;color:#444'>%s<br>%s</span>" % tuple(text.split("|"))) if text else "") + "</td>"
            if text:
                s, teacher, room = text.split("|")
                lessons.append([d, *t.split("-"), s, room, teacher])
        rows += "</tr>"
    head = "".join(f"<td style='{td}width:150px;background:#eee'>{x}</td>" for x in "poniedziałek wtorek środa czwartek piątek".split())
    return (f"<div style='padding:10px;font-size:14px'><table><tr><td style='{td}background:#eee'>Nr</td><td style='{td}background:#eee'>Godziny</td>"
            f"{head}</tr>{rows}</table></div>"), lessons


def agenda():
    """A phone app's list screenshot: one heading per day, then time, subject, room."""
    data = {1: [("08:30", "09:20", "Maths", "Room 14"), ("09:25", "10:15", "English", "Room 3"), ("10:35", "11:25", "Biology", "Lab 2")],
            2: [("08:30", "09:20", "History", "Room 9"), ("09:25", "10:15", "Maths", "Room 14"), ("11:30", "12:20", "Art", "Studio")],
            3: [("09:25", "10:15", "Physics", "Lab 1"), ("10:35", "11:25", "English", "Room 3"), ("11:30", "12:20", "Geography", "Room 7")]}
    names = ["", "Monday", "Tuesday", "Wednesday"]
    out, lessons = "<div style='width:393px;padding:58px 16px 0;background:#f2f2f7;height:852px'><h1 style='margin:0 0 6px'>Timetable</h1>", []
    for d, items in data.items():
        out += f"<h3 style='margin:14px 0 6px'>{names[d]}</h3><div style='background:#fff;border-radius:12px'>"
        for a, b, s, r in items:
            out += (f"<div style='display:flex;padding:9px 14px;border-bottom:1px solid #e5e5ea'><div style='width:70px;font-size:13px;color:#666'>{a}<br>{b}</div>"
                    f"<div><b>{s}</b><br><span style='font-size:13px;color:#666'>{r}</span></div></div>")
            lessons.append([d, a, b, s, r, None])
        out += "</div>"
    return out + "</div>", lessons


# ---- pictures the parser was not tuned on (prefix "new-"), made after it scored 89 % on the ones above ----

def borderless():
    """A minimal web table: no lines, only zebra-free text columns."""
    data = {"Mon": ["Maths/12", "Physics/Lab 2", "English/7", "", "PE/Gym"], "Tue": ["History/5", "Maths/12", "", "Art/A1", "English/7"],
            "Wed": ["Chemistry/Lab 1", "", "Maths/12", "Geography/9", "Music/M2"], "Thu": ["English/7", "Biology/Lab 3", "History/5", "Maths/12", ""],
            "Fri": ["PE/Gym", "Maths/12", "Physics/Lab 2", "English/7", "Drama/Hall"]}
    times = ["09:00 - 09:50", "10:00 - 10:50", "11:10 - 12:00", "12:10 - 13:00", "14:00 - 14:50"]
    head = "".join(f"<td style='width:150px;padding:10px;color:#888'>{t}</td>" for t in times)
    rows, lessons = "", []
    for d, (day, items) in enumerate(data.items(), 1):
        rows += f"<tr><td style='padding:14px 10px;font-weight:bold'>{day}</td>"
        for t, item in zip(times, items):
            s, r = item.split("/") if item else ("", "")
            rows += f"<td style='padding:14px 10px;vertical-align:top'>{s}<br><span style='color:#999;font-size:12px'>{r}</span></td>"
            if item:
                lessons.append([d, *t.split(" - "), s, r, None])
        rows += "</tr>"
    return f"<div style='padding:20px;font-size:15px'><table><tr><td style='width:70px'></td>{head}</tr>{rows}</table></div>", lessons


def hungarian_cards():
    """Rounded coloured cards with gaps, days across, period number and start-end on the left."""
    times = ["8:00-8:45", "8:55-9:40", "9:55-10:40", "10:50-11:35", "11:45-12:30", "12:40-13:25"]
    data = {1: ["matematika|Kiss P.|21", "magyar|Nagy É.|14", "testnevelés|Tóth G.|torna", "angol|Szabó K.|33", "fizika|Varga I.|F1"],
            2: ["történelem|Balogh L.|14", "matematika|Kiss P.|21", "biológia|Molnár R.|B2", "magyar|Nagy É.|14", "ének|Farkas Z.|8", "angol|Szabó K.|33"],
            3: ["angol|Szabó K.|33", "kémia|Molnár R.|K1", "matematika|Kiss P.|21", "informatika|Varga I.|G3", "informatika|Varga I.|G3"],
            4: ["magyar|Nagy É.|14", "fizika|Varga I.|F1", "földrajz|Balogh L.|17", "matematika|Kiss P.|21", "rajz|Farkas Z.|8"],
            5: ["testnevelés|Tóth G.|torna", "angol|Szabó K.|33", "történelem|Balogh L.|14", "osztályfőnöki|Nagy É.|14"]}
    colours = ["#dbe7ff", "#ffe3d3", "#d9f2df", "#f1ddf7", "#fff1c2", "#d7f0f2"]
    lessons = []
    out = "<div style='padding:16px;display:grid;grid-template-columns:90px repeat(5,170px);gap:8px;font-size:14px'><div></div>"
    out += "".join(f"<b style='text-align:center'>{x}</b>" for x in "Hétfő Kedd Szerda Csütörtök Péntek".split())
    for p, t in enumerate(times):
        out += f"<div style='text-align:center;padding-top:14px'><b>{p + 1}.</b><br><span style='font-size:11px'>{t}</span></div>"
        for d in range(1, 6):
            text = data[d][p] if p < len(data[d]) else None
            if not text:
                out += "<div></div>"
                continue
            s, teacher, room = text.split("|")
            out += (f"<div style='background:{colours[hash_of(s) % 6]};border-radius:10px;padding:9px 12px;height:70px'><b>{s}</b><br>"
                    f"<span style='font-size:12px'>{teacher}<br>{room}</span></div>")
            lessons.append([d, *t.split("-"), s, room, teacher])
    return out + "</div>", lessons


def hash_of(text):
    return sum(map(ord, text))


def asc_teachers():
    """aSc print of one class: days down, room top left, teacher bottom right, a double lesson, a title above."""
    starts = ["8:00", "8:55", "9:50", "10:55", "11:50", "12:45", "13:40"]
    ends = ["8:45", "9:40", "10:35", "11:40", "12:35", "13:30", "14:25"]
    data = {1: [(1, 1, "Mat", "Hudák", "12"), (2, 1, "SJL", "Lacková", "12"), (3, 1, "Geo", "Polák", "GEO"), (4, 2, "TSV", "Benko", "TEL")],
            2: [(1, 1, "ANJ", "Urbanová", "J2"), (2, 2, "Che", "Ferko", "CHE"), (4, 1, "Mat", "Hudák", "12"), (5, 1, "Dej", "Polák", "12")],
            3: [(1, 1, "SJL", "Lacková", "12"), (2, 1, "Mat", "Hudák", "12"), (3, 1, "ANJ", "Urbanová", "J2"), (4, 1, "Fyz", "Ferko", "FYZ"), (6, 2, "INF", "Mrva", "PC2")],
            4: [(2, 1, "Bio", "Vargová", "BIO"), (3, 1, "SJL", "Lacková", "12"), (4, 1, "Mat", "Hudák", "12"), (5, 1, "ANJ", "Urbanová", "J2")],
            5: [(1, 1, "Fyz", "Ferko", "12"), (2, 1, "Dej", "Polák", "12"), (3, 1, "NEJ", "Weissová", "J3"), (4, 1, "Bio", "Vargová", "12"), (5, 1, "OBN", "Polák", "12")]}
    td = "border:1.5px solid #333;"
    head = "".join(f"<td style='{td}width:112px;height:40px'><b style='font-size:17px'>{i + 1}</b><br><span style='font-size:10px'>{a} - {b}</span></td>"
                   for i, (a, b) in enumerate(zip(starts, ends)))
    rows, lessons = "", []
    for d, label in enumerate("Pondelok Utorok Streda Štvrtok Piatok".split(), 1):
        rows += f"<tr><td style='{td}font-size:15px;font-weight:bold;width:100px'>{label}</td>"
        p = 1
        while p <= 7:
            hit = next((x for x in data[d] if x[0] == p), None)
            if not hit:
                rows += f"<td style='{td}height:76px'></td>"
                p += 1
                continue
            _, n, s, teacher, room = hit
            rows += (f"<td colspan={n} style='{td}height:76px;padding:0'><div style='position:relative;height:76px'>"
                     f"<span style='position:absolute;left:4px;top:2px;font-size:11px'>{room}</span><b style='font-size:24px;line-height:76px'>{s}</b>"
                     f"<span style='position:absolute;right:4px;bottom:2px;font-size:11px'>{teacher}</span></div></td>")
            lessons.append([d, starts[p - 1], ends[p + n - 2], s, room, teacher])
            p += n
        rows += "</tr>"
    return (f"<div style='padding:16px'><div style='display:flex;justify-content:space-between'><b>Základná škola Lipová 4</b><b style='font-size:22px'>4.A</b></div>"
            f"<table style='text-align:center;margin-top:8px'><tr><td style='{td}'></td>{head}</tr>{rows}</table>"
            f"<div style='font-size:10px;margin-top:6px'>Rozvrh vytvorený: 1. 9. 2026</div></div>"), lessons


def google_calendar():
    """A calendar app: light blocks with a coloured edge, a 12-hour scale, two lessons side by side."""
    items = [(1, "9:00", "10:30", "Linear Algebra", "Room 204"), (1, "11:00", "12:00", "Academic Writing", "B12"), (2, "10:00", "11:30", "Microeconomics", "Hall A"),
             (2, "13:00", "15:00", "Statistics Lab", "PC 3"), (3, "9:00", "10:30", "Linear Algebra", "Room 204"), (3, "14:00", "15:30", "Philosophy", "C5"),
             (4, "10:00", "11:30", "Microeconomics", "Hall A"), (4, "12:00", "13:00", "Spanish A2", "L7"), (5, "9:30", "11:00", "Statistics", "Hall B")]
    out = "<div style='position:relative;width:1000px;height:700px;font-size:12px;color:#3c4043'>"
    for d, (label, n) in enumerate(zip("MON TUE WED THU FRI".split(), range(14, 19))):
        out += f"<div style='position:absolute;left:{60 + d * 188}px;width:188px;top:8px;text-align:center'>{label}<div style='font-size:22px'>{n}</div></div>"
        out += f"<div style='position:absolute;left:{60 + d * 188}px;top:58px;bottom:0;border-left:1px solid #dadce0'></div>"
    for i, h in enumerate(range(8, 18)):
        y = 70 + i * 62
        out += f"<div style='position:absolute;left:52px;right:0;top:{y}px;border-top:1px solid #dadce0'></div>"
        out += f"<span style='position:absolute;right:{1000 - 46}px;top:{y - 7}px;font-size:10px'>{(h - 1) % 12 + 1} {'AM' if h < 12 else 'PM'}</span>"
    colours = ["#d2e3fc", "#fad2cf", "#ceead6", "#feefc3", "#e9d2fd"]
    lessons = []
    for d, a, b, s, r in items:
        top, height = 70 + (minutes(a) - 480) * 62 / 60, (minutes(b) - minutes(a)) * 62 / 60 - 2
        out += (f"<div style='position:absolute;left:{62 + (d - 1) * 188}px;width:176px;top:{top}px;height:{height}px;background:{colours[hash_of(s) % 5]};"
                f"border-radius:4px;padding:4px 8px'><b>{s}</b><br>{r}</div>")
        lessons.append([d, a, b, s, r, None])
    return out + "</div>", lessons


# ---- second unseen batch (prefix "blind-"), made after the "new-" ones were fixed; see IMPORT_EVAL.md for its first score ----

def word_table():
    """A teacher's Word table: serif type, days down, a Lunch column, long names that wrap, doubles as merged cells."""
    times = ["8:15 - 9:15", "9:15 - 10:15", "10:35 - 11:35", "Lunch", "12:30 - 13:30", "13:30 - 14:30"]
    data = {"Monday": [(0, 2, "Design and Technology", "Workshop"), (2, 1, "Mathematics", "M4"), (4, 1, "French", "L2"), (5, 1, "Religious Education", "H1")],
            "Tuesday": [(0, 1, "English Literature", "E3"), (1, 1, "Mathematics", "M4"), (2, 1, "Geography", "H5"), (4, 2, "Physical Education", "Sports Hall")],
            "Wednesday": [(0, 1, "Science", "S1"), (1, 1, "Science", "S1"), (2, 1, "French", "L2"), (4, 1, "History", "H3"), (5, 1, "Computing", "IT2")],
            "Thursday": [(0, 1, "Mathematics", "M4"), (1, 1, "English Language", "E3"), (2, 1, "Music", "MU1"), (4, 1, "Science", "S1"), (5, 1, "Drama", "Studio")],
            "Friday": [(0, 1, "Geography", "H5"), (1, 1, "History", "H3"), (2, 1, "Mathematics", "M4"), (4, 1, "English Language", "E3")]}
    td = "border:1px solid #000;padding:6px;text-align:center;"
    rows, lessons = "", []
    for d, (day, items) in enumerate(data.items(), 1):
        rows += f"<tr><td style='{td}'><b>{day}</b></td>"
        p = 0
        while p < 6:
            hit = next((x for x in items if x[0] == p), None)
            if p == 3 and d == 1:
                rows += f"<td rowspan=5 style='{td}background:#eee'>Lunch</td>"
            elif p != 3:
                rows += f"<td colspan={hit[1] if hit else 1} style='{td}height:58px'>{f'{hit[2]}<br>({hit[3]})' if hit else ''}</td>"
            if hit:
                lessons.append([d, times[p].split(" - ")[0], times[p + hit[1] - 1].split(" - ")[1], hit[2], hit[3], None])
                p += hit[1] - 1
            p += 1
        rows += "</tr>"
    head = "".join(f"<td style='{td}width:125px'><b>{t}</b></td>" for t in times)
    return (f"<div style='padding:22px;font-family:\"Times New Roman\";font-size:15px'><div style='font-size:22px;text-align:center;margin-bottom:12px'>Year 8 Timetable</div>"
            f"<table><tr><td style='{td}width:95px'></td>{head}</tr>{rows}</table></div>"), lessons


def romanian_ab():
    """University plan: rows are two-hour slots per day block, days across, diacritics, type codes in brackets."""
    slots = ["08:00 - 10:00", "10:00 - 12:00", "12:00 - 14:00", "14:00 - 16:00", "16:00 - 18:00"]
    data = {1: ["Analiză matematică (C)|A101|Popescu I.", "Algebră liniară (S)|B12|Ionescu M.", "", "Programare (L)|Lab 3|Radu A."],
            2: ["", "Fizică (C)|A101|Stan D.", "Limba engleză (S)|C4|Marin E."], 3: ["Programare (C)|A2|Radu A.", "Analiză matematică (S)|B12|Popescu I.", "", "", "Sport|Sala 1|Dinu V."],
            4: ["Algebră liniară (C)|A101|Ionescu M.", "", "Fizică (L)|Lab 1|Stan D."], 5: ["", "Economie (C)|A2|Toma L.", "Economie (S)|C4|Toma L."]}
    td = "border:1px solid #7a8;padding:7px;text-align:left;vertical-align:top;"
    rows, lessons = "", []
    for p, t in enumerate(slots):
        rows += f"<tr><td style='{td}font-weight:bold;white-space:nowrap'>{t}</td>"
        for d in range(1, 6):
            text = data[d][p] if p < len(data[d]) else ""
            rows += f"<td style='{td}height:74px;background:{'#eef8f2' if text else '#fff'}'>{text.replace('|', '<br>')}</td>"
            if text:
                s, r, teacher = text.split("|")
                lessons.append([d, *t.split(" - "), s.split(" (")[0], r, teacher])
        rows += "</tr>"
    head = "".join(f"<td style='{td}width:185px;background:#2b7a57;color:#fff'>{x}</td>" for x in "Luni Marți Miercuri Joi Vineri".split())
    return f"<div style='padding:12px;font-size:14px'><table><tr><td style='{td}background:#2b7a57;color:#fff'>Ora</td>{head}</tr>{rows}</table></div>", lessons


def dark_phone():
    """A dark phone screenshot of a week grid: narrow columns, abbreviations, status bar and tab bar around it."""
    data = {1: ["MAT", "SJL", "ANJ", "FYZ", "TSV"], 2: ["ANJ", "MAT", "BIO", "SJL"], 3: ["CHE", "DEJ", "MAT", "ANJ", "INF"], 4: ["SJL", "GEO", "MAT", "NEJ"], 5: ["MAT", "NEJ", "OBN"]}
    rooms = {"MAT": "204", "SJL": "112", "ANJ": "J1", "FYZ": "F1", "TSV": "T1", "BIO": "B2", "CHE": "C3", "DEJ": "118", "INF": "P2", "GEO": "120", "NEJ": "J2", "OBN": "110"}
    starts = ["8:00", "8:55", "9:50", "10:55", "11:50"]
    ends = ["8:45", "9:40", "10:35", "11:40", "12:35"]
    tint = ["#2f4b7c", "#7c3f58", "#2f6b52", "#6b5a2f", "#4f3f7c"]
    out = "<div style='width:393px;height:852px;background:#0c0d10;color:#f2f2f2;padding:16px 10px;font-size:12px'><div style='display:flex;justify-content:space-between;font-weight:bold'><span>9:41</span><span>5G</span></div><h2 style='margin:18px 6px 10px'>Rozvrh</h2>"
    out += "<div style='display:grid;grid-template-columns:42px repeat(5,1fr);gap:4px'><span></span>" + "".join(f"<b style='text-align:center'>{x}</b>" for x in "Po Ut St Št Pi".split())
    lessons = []
    for p in range(5):
        out += f"<div style='font-size:10px;color:#aaa;padding-top:14px'>{starts[p]}<br>{ends[p]}</div>"
        for d in range(1, 6):
            s = data[d][p] if p < len(data[d]) else None
            out += f"<div style='height:62px;border-radius:8px;text-align:center;padding-top:14px;background:{tint[hash_of(s) % 5] if s else '#191b20'}'>" + (f"<b>{s}</b><br><span style='font-size:10px'>{rooms[s]}</span>" if s else "") + "</div>"
            if s:
                lessons.append([d, starts[p], ends[p], s, rooms[s], None])
    return out + "</div><div style='position:absolute;bottom:20px;left:30px;right:30px;display:flex;justify-content:space-between;color:#999'><span>Dnes</span><span>Rozvrh</span><span>Úlohy</span><span>Viac</span></div></div>", lessons


def add(name, lessons):
    keys = ("day", "start", "end", "subject", "room", "teacher", "span")
    TRUTH[name] = [{k: v for k, v in zip(keys, lesson) if v is not None} for lesson in lessons]


def main():
    html, lessons = asc()
    flat = shot("sk-asc-screenshot", html, 1000, 312)
    photo("sk-asc-photo", flat, [(.06, .22), (.95, .16), (.98, .74), (.03, .70)])
    add("sk-asc-screenshot", lessons), add("sk-asc-photo", lessons)
    html, lessons = bakalari()
    flat = shot("cs-bakalari-screenshot", html, 1040, 480)
    photo("cs-bakalari-photo", flat, [(.05, .12), (.93, .16), (.96, .86), (.02, .80)], seed=2)
    add("cs-bakalari-screenshot", lessons), add("cs-bakalari-photo", lessons)
    html, lessons = uni_week()
    shot("sk-uni-week", html, 1100, 860), add("sk-uni-week", lessons)
    html, lessons = uni_week(dark=True)
    shot("sk-uni-week-dark", html, 1100, 860), add("sk-uni-week-dark", lessons)
    html, lessons = uni_no_times()
    shot("sk-uni-week-no-times", html, 1100, 860), add("sk-uni-week-no-times", lessons)
    html, lessons = columns()
    flat = shot("de-columns-screenshot", html, 960, 470)
    photo("de-columns-photo", flat, [(.10, .10), (.92, .05), (.97, .92), (.04, .88)], shade=.6, blur=1.8, seed=3)
    add("de-columns-screenshot", lessons), add("de-columns-photo", lessons)
    html, lessons = columns(font="Ink Free", rule="2px solid #345", size=21, jitter=True)
    flat = shot("tmp", html, 960, 560)
    (OUT / "tmp.jpg").unlink()
    photo("de-handwritten-photo", flat, [(.05, .06), (.96, .10), (.93, .94), (.08, .90)], seed=4)
    add("de-handwritten-photo", lessons)
    html, lessons = vulcan()
    shot("pl-vulcan-screenshot", html, 960, 600), add("pl-vulcan-screenshot", lessons)
    html, lessons = agenda()
    shot("en-agenda-phone", html, 393, 852, 3), add("en-agenda-phone", lessons)
    for name, page, w, h, scale in (("new-en-borderless", borderless, 900, 440, 2), ("new-hu-cards", hungarian_cards, 1020, 600, 2),
                                    ("new-en-google-calendar", google_calendar, 1000, 700, 2)):
        html, lessons = page()
        shot(name, html, w, h, scale), add(name, lessons)
    html, lessons = asc_teachers()
    flat = shot("new-sk-asc-teachers", html, 940, 520)
    photo("new-sk-asc-teachers-photo", flat, [(.09, .08), (.97, .13), (.92, .90), (.04, .95)], shade=.55, blur=1.6, noise=7, seed=9)
    add("new-sk-asc-teachers", lessons), add("new-sk-asc-teachers-photo", lessons)
    html, lessons = word_table()
    flat = shot("blind-en-word", html, 940, 520)
    photo("blind-en-word-photo", flat, [(.04, .14), (.90, .07), (.98, .83), (.07, .93)], shade=.5, blur=1.5, noise=7, seed=12)
    add("blind-en-word", lessons), add("blind-en-word-photo", lessons)
    html, lessons = romanian_ab()
    shot("blind-ro-university", html, 1110, 520), add("blind-ro-university", lessons)
    html, lessons = dark_phone()
    shot("blind-sk-dark-phone", html, 393, 852, 3), add("blind-sk-dark-phone", lessons)
    (OUT / "truth.json").write_text(json.dumps(TRUTH, ensure_ascii=False, indent=1), encoding="utf-8")
    print(len(TRUTH), "pictures,", sum(map(len, TRUTH.values())), "lessons")


def ppm(target):
    """The pictures at CellRegions.workingSide as PPM, for `IMPORT_EVAL_PPM` (Linux cannot decode JPEG in Swift)."""
    pathlib.Path(target).mkdir(parents=True, exist_ok=True)
    for path in OUT.glob("*.jpg"):
        image = cv2.imdecode(np.frombuffer(path.read_bytes(), np.uint8), cv2.IMREAD_COLOR)
        scale = min(1, 1600 / max(image.shape[:2]))
        image = cv2.resize(image, None, fx=scale, fy=scale, interpolation=cv2.INTER_AREA)
        pathlib.Path(target, path.stem + ".ppm").write_bytes(cv2.imencode(".ppm", image)[1].tobytes())


if __name__ == "__main__":
    ppm(sys.argv[2]) if sys.argv[1:2] == ["--ppm"] else main()
