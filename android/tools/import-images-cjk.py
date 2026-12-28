#!/usr/bin/env python3
"""Japanese and Chinese timetable pictures with ground truth, in the manner of scripts/import-images.py (which stays as it is).

    py -3 android/tools/import-images-cjk.py <out dir>     # needs what that script needs, and the Windows fonts Meiryo and Microsoft YaHei

Every name is invented; the teachers stand without a title in the Japanese table and with one ("王老师") in the Chinese table. "ja-…" and "zh-…" are read as an app in that language would, "auto-…" is the same page for an app in another language.
"""
import importlib.util, json, pathlib, sys

sys.dont_write_bytecode = True

ROOT = pathlib.Path(__file__).resolve().parents[2]
spec = importlib.util.spec_from_file_location("images", ROOT / "scripts/import-images.py")
images = importlib.util.module_from_spec(spec)

spec.loader.exec_module(images)

TIMES = ["8:50-9:40", "9:50-10:40", "10:50-11:40", "11:50-12:40", "13:30-14:20", "14:30-15:20"]
JAPANESE = {1: ["数学|2-1教室|佐藤", "英語|2-1教室|高橋", "国語|2-1教室|田中", "理科|理科室|鈴木", "体育|体育館|山本", ""],
            2: ["国語|2-1教室|田中", "社会|2-1教室|中村", "数学|2-1教室|佐藤", "音楽|音楽室|小林", "英語|2-1教室|高橋", "美術|美術室|加藤"],
            3: ["英語|2-1教室|高橋", "数学|2-1教室|佐藤", "体育|体育館|山本", "国語|2-1教室|田中", "", ""],
            4: ["理科|理科室|鈴木", "国語|2-1教室|田中", "技術家庭|被服室|吉田", "技術家庭|被服室|吉田", "数学|2-1教室|佐藤", "社会|2-1教室|中村"],
            5: ["社会|2-1教室|中村", "理科|理科室|鈴木", "英語|2-1教室|高橋", "数学|2-1教室|佐藤", "道徳|2-1教室|田中", ""]}
CHINESE = {1: ["语文|301|王老师", "数学|301|李老师", "英语|301|张老师", "物理|实验楼202|刘老师", "体育|体育馆|陈老师", "历史|301|赵老师"],
           2: ["数学|301|李老师", "语文|301|王老师", "化学|实验楼105|孙老师", "英语|301|张老师", "地理|301|周老师", ""],
           3: ["英语|301|张老师", "物理|实验楼202|刘老师", "数学|301|李老师", "语文|301|王老师", "音乐|艺术楼3|吴老师", "信息技术|机房2|郑老师"],
           4: ["语文|301|王老师", "英语|301|张老师", "数学|301|李老师", "生物|实验楼108|黄老师", "体育|体育馆|陈老师", ""],
           5: ["数学|301|李老师", "化学|实验楼105|孙老师", "语文|301|王老师", "政治|301|徐老师", "英语|301|张老师", ""]}


def table(title, font, days, period, data):
    td = "border:1px solid #444;text-align:center;"
    head = "".join(f"<td style='{td}background:#eef2f7;width:170px;height:34px'><b>{x}</b></td>" for x in days)
    rows, lessons = "", []
    for p, time in enumerate(TIMES):
        rows += f"<tr><td style='{td}width:110px;height:74px;background:#eef2f7'>{period(p + 1)}<br><span style='font-size:12px'>{time}</span></td>"
        for d in range(1, 6):
            text = data[d][p]
            subject, room, teacher = text.split("|") if text else ("", "", "")
            rows += f"<td style='{td}'><b>{subject}</b><br><span style='font-size:13px'>{room}<br>{teacher}</span></td>"
            if text:
                lessons.append([d, *time.split("-"), subject, room, teacher])
        rows += "</tr>"
    return (f"<div style='padding:16px;font-size:17px;font-family:{font}'><h3 style='margin:0 0 10px'>{title}</h3><table><tr><td style='{td}'></td>{head}"
            f"</tr>{rows}</table></div>"), lessons


images.OUT = pathlib.Path(sys.argv[1])
for name, other, page, quad in (
    ("ja-junior-high", "auto-kanji", table("2年1組 時間割", "Meiryo", "月火水木金", lambda n: f"{n}限", JAPANESE), [(.06, .05), (.95, .09), (.92, .95), (.08, .91)]),
    ("zh-middle-school", "auto-hanzi", table("初二(3)班 课程表", "Microsoft YaHei", ["星期" + x for x in "一二三四五"], lambda n: f"第{n}节", CHINESE),
     [(.05, .09), (.93, .05), (.96, .92), (.07, .95)]),
):
    html, lessons = page
    flat = images.shot(name, html, 1010, 590)
    images.save(other, flat)
    images.photo(name + "-photo", flat, quad, seed=len(name))
    for picture in (name, other, name + "-photo"):
        images.add(picture, lessons)
(images.OUT / "truth.json").write_text(json.dumps(images.TRUTH, ensure_ascii=False, indent=1), encoding="utf-8")
