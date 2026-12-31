#!/usr/bin/env python3
"""Clean saved MAIS pages before they are shared (docs/checklists/MAIS_OWNER_TEST.md).

Runs only on the owner's own computer, needs only Python 3 (standard library), sends nothing anywhere.
It asks for your name, login, optional other names (teachers) and student number, writes a cleaned UTF-8 copy next to
every file ("index.html" -> "index.clean.html"; the original is never changed) and checks the copy again, also in
encoded forms (&aacute;, %C3%A1, \\u00e1). Each file ends with "HOTOVO" or "POZOR: skontrolujte" and the line.

Replaced: names (both orders, every part also of double surnames, with or without diacritics, in any of the encodings
above), login, student number, e-mail addresses, phone numbers, birth numbers, IBANs, numbers of 7 or more digits,
codes of 20 or more letters and digits, the code after jsessionid= / jsessionid%3D / sid=, long values in value="...",
lines that start with Cookie: or Set-Cookie:.

Usage:  py clean-mais-page.py index.html terminy.html      (python3 on Linux/macOS; no files: every .html here)
        py clean-mais-page.py --self-test
"""
import html
import html.entities
import pathlib
import re
import sys
import tempfile
import unicodedata
import urllib.parse

LETTER = r"[^\W\d_]"


def fold(text):
    return "".join(c for c in unicodedata.normalize("NFD", text.lower()) if not unicodedata.combining(c))


# Every Latin letter (Slovak, Czech, Hungarian, Polish …) by its base letter.
BASE = {}
for _cp in list(range(0x41, 0x5B)) + list(range(0x61, 0x7B)) + list(range(0xC0, 0x250)):
    _base = fold(chr(_cp))
    if len(_base) == 1 and _base.isalpha():
        BASE.setdefault(_base, set()).update(c for c in (chr(_cp), chr(_cp).upper()) if len(c) == 1)


def forms(ch):
    """Regex alternatives for one character: itself, &#225; &#xe1; &aacute;, %C3%A1, \\u00e1."""
    cp = ord(ch)
    out = [re.escape(ch), f"&#0*{cp};", f"&#x0*{cp:x};", "".join(f"%{b:02x}" for b in ch.encode()), f"\\\\u{cp:04x}"]
    if cp in html.entities.codepoint2name:
        out.append(f"&{html.entities.codepoint2name[cp]};")
    return out


def loose(word):
    """A pattern for `word` that ignores case, diacritics and those encodings."""
    pattern = ""
    for c in fold(word):
        chars = sorted(BASE.get(c, {c}))
        pattern += "(?:" + "|".join(f for ch in chars for f in forms(ch)) + ")"
    return pattern


SPACE = r"(?:\s|&nbsp;|&#160;|%20|\+)+"


def words(name):
    return [w for w in re.split(r"[\s\-]+", name.strip()) if len(w) >= 3]


def people(name, others):
    return [n for n in [name] + [o.strip() for o in others] if n.strip()]


def clean(text, name, login, others=(), number=""):
    counts = {}

    def sub(kind, pattern, replacement, flags=re.IGNORECASE):
        nonlocal text
        text, n = re.subn(pattern, replacement, text, flags=flags)
        if n:
            counts[kind] = counts.get(kind, 0) + n

    sub("cookie", r"^\s*(set-)?cookie\s*:.*$", "", re.IGNORECASE | re.MULTILINE)
    sub("jsessionid", r"(jsessionid(?:=|%3d))[^\s\"'&?;<>%]+", r"\1X")
    sub("sid", r"([?&;](?:sid|sessionid|token)=)[^\s\"'&<>]+", r"\1X")
    for person in people(name, others):
        parts = [w for w in re.split(r"\s+", person.strip()) if w]
        if len(parts) >= 2:
            sub("meno", rf"(?<!{LETTER})" + SPACE.join(loose(p) for p in parts) + rf"(?!{LETTER})", "Meno Priezvisko")
            sub("meno", rf"(?<!{LETTER})" + SPACE.join(loose(p) for p in reversed(parts)) + rf"(?!{LETTER})", "Priezvisko Meno")
        for part in words(person):
            sub("meno", rf"(?<!{LETTER})" + loose(part) + rf"(?!{LETTER})", "Xxx")
    for secret, kind in [(login.strip(), "login"), (number.strip(), "študentské číslo")]:
        if len(secret) >= 3:
            sub(kind, "".join("(?:" + "|".join(forms(ch)) + ")" for ch in secret), "x")
    sub("e-mail", r"[\w.+-]+(?:@|%40|&#64;)[\w-]+(?:\.[\w-]+)+", "x@x.sk")
    sub("IBAN", r"\b[A-Z]{2}\d{2}(?:\s?\d{4}){4,7}\b", "SK00 0000 0000 0000 0000 0000", 0)
    sub("rodné číslo", r"\b\d{6}\s?/\s?\d{3,4}\b", "000000/0000")
    sub("telefón", r"(?:\+421|00421)\s?\d{3}\s?\d{3}\s?\d{3}\b|\b0\d{3}\s?/?\s?\d{3}\s?\d{3}\b", "0000000000")
    sub("dlhá hodnota", r"(value\s*=\s*[\"'])(\d{5,}|[A-Za-z0-9+/=_-]{20,})([\"'])", r"\g<1>0\3")
    sub("kód", r"(?<![A-Za-z0-9])(?=[A-Za-z0-9]*\d)(?=[A-Za-z0-9]*[A-Za-z])[A-Za-z0-9]{20,}(?![A-Za-z0-9])", "X", 0)
    sub("dlhé číslo", r"(?<!\d)(?<!\d[.,])\d{7,}(?!\d|[.,]\d)", lambda m: "0" * len(m.group(0)))
    return text, counts


def views(line):
    """The line as written and decoded: HTML entities, percent-encoding, \\uXXXX."""
    unicode = re.sub(r"\\u([0-9a-fA-F]{4})", lambda m: chr(int(m.group(1), 16)), line)
    return [fold(v) for v in {line, html.unescape(line), urllib.parse.unquote(line), unicode, html.unescape(urllib.parse.unquote(unicode))}]


def leftovers(text, name, login, others=(), number=""):
    """What still looks personal: [(line number, what, masked excerpt)]."""
    checks = []
    for person in people(name, others):
        for part in words(person):
            checks.append(("meno", rf"(?<!{LETTER}){re.escape(fold(part))}(?!{LETTER})"))
    for secret, kind in [(login.strip(), "login"), (number.strip(), "študentské číslo")]:
        if len(secret) >= 3:
            checks.append((kind, re.escape(fold(secret))))
    checks += [
        ("e-mail", r"[\w.+-]+@(?!x\.sk\b)[\w-]+(?:\.[\w-]+)+"),
        ("jsessionid", r"jsessionid(?:=|%3d)(?!x(?![a-z0-9]))"),
        ("sid", r"[?&;](?:sid|sessionid|token)=(?!x(?![a-z0-9]))"),
        ("dlhé číslo", r"(?<!\d)(?<!\d[.,])\d{7,}(?!\d|[.,]\d)"),
        ("kód", r"(?<![a-z0-9])(?=[a-z0-9]*\d)(?=[a-z0-9]*[a-z])[a-z0-9]{20,}(?![a-z0-9])"),
        ("telefón", r"(?:\+421|00421)\s?\d{3}\s?\d{3}\s?\d{3}\b|\b0\d{3}\s?/?\s?\d{3}\s?\d{3}\b"),
    ]
    found = []
    for number_, line in enumerate(text.splitlines(), 1):
        for view in views(line):
            for kind, pattern in checks:
                # Replaced numbers are all zeros.
                match = next((m for m in re.finditer(pattern, view)
                              if kind not in ("telefón", "dlhé číslo") or re.search("[1-9]", m.group(0))), None)
                if match:
                    excerpt = view[max(0, match.start() - 12):match.start()] + match.group(0)[:1] + "***"
                    found.append((number_, kind, excerpt.strip()))
                    break
            else:
                continue
            break
    return found


def read(path):
    raw = path.read_bytes()
    if raw[:2] in (b"\xff\xfe", b"\xfe\xff"):
        return raw.decode("utf-16")
    try:
        return raw.decode("utf-8-sig")
    except UnicodeDecodeError:
        return raw.decode("cp1250", errors="replace")


def run(files, answers=None):
    def ask(question):
        if answers is not None:
            return answers.pop(0) if answers else ""
        try:
            return input(question)
        except EOFError:
            return ""

    name = ask("Vaše meno a priezvisko (ako ich ukazuje MAIS): ").strip()
    if len(name.split()) < 2:
        print("Zadajte meno aj priezvisko.")
        return 2
    login = ask("Váš login do MAIS: ").strip()
    others = [o for o in ask("Iné mená na odstránenie, napr. vyučujúcich (oddelené čiarkou, môžete nechať prázdne): ").split(",") if o.strip()]
    number = ask("Vaše študentské číslo (môžete nechať prázdne): ").strip()
    status = 0
    for path in files:
        source = pathlib.Path(path)
        if source.name.endswith(".clean" + source.suffix) or ".clean." in source.name:
            print(f"{source.name}: toto je už vyčistená kópia, preskakujem ju.")
            status = max(status, 2)
            continue
        if not source.is_file():
            print(f"{source.name}: súbor neexistuje.")
            status = max(status, 2)
            continue
        cleaned, counts = clean(read(source), name, login, others, number)
        target = source.with_name(source.stem + ".clean" + source.suffix)
        target.write_text(cleaned, encoding="utf-8")
        print(f"\n{source.name} -> {target.name}: " + (", ".join(f"{k} {v}x" for k, v in counts.items()) or "nič sa nenahradilo"))
        rest = leftovers(cleaned, name, login, others, number)
        if rest:
            status = max(status, 1)
            for line, kind, excerpt in rest[:10]:
                print(f"POZOR: skontrolujte {target.name}, riadok {line} ({kind}): …{excerpt}…")
            if len(rest) > 10:
                print(f"POZOR: a ďalších {len(rest) - 10} miest.")
        else:
            print(f"HOTOVO: {target.name} (aj tak ho raz otvorte a pozrite)")
    return status


def self_test():
    name, login = "Jana Vzorová", "jvzorova"
    clean_cases = {
        "order": "<p>Vzorová Jana</p><p>Jana Vzorová</p>",
        "noaccent": "<p>Jana Vzorova</p>",
        "caps": "<p>JANA VZOROVÁ</p><p>VZOROVÁ, Jana</p>",
        "entity": "<p>Vzorov&aacute; J&#97;na</p><p>Vzorov&#xE1;</p>",
        "attr": "<input value='Vzorová Jana'><img alt=\"Jana Vzorová\">",
        "urlenc": "<a href='foto.mais?meno=Vzorov%C3%A1'>x</a>",
        "urlplain": "<a href='/student/Vzorova'>x</a>",
        "js": "<script>var u='Vzorov\\u00e1';var s=\"jvzorova\";</script>",
        "comment": "<!-- user: Vzorová Jana, login jvzorova -->",
        "mail": "<p>jvzorova@student.truni.sk</p><p>JVZOROVA</p><p>jana.v%40example.sk</p>",
        "birth": "<p>RČ: 015512/1234</p><p>RČ 0155121234</p><p>RČ 015512 / 123</p>",
        "jsess": "<a href=\"home.mais;jsessionid=1A2B3C4D5E6F.node1?x=1\">a</a><form action='rozvrhy.mais;JSESSIONID=ABCDEF0123456789'></form>",
        "jsess_enc": "<a href='x.mais%3Bjsessionid%3D0A1B2C3D4E5F6A7B'>a</a>",
        "sid": "<a href='x.mais?sid=0A1B2C3D4E5F6A7B8C9D'>a</a><a href='y?a=1&token=abc'>b</a>",
        "token": "<input type=hidden name=t value=\"x\"><span>Q1W2E3R4T5Y6U7I8O9P0aa</span>",
        "phone": "<p>0905/123 456</p><p>+421 905 123 456</p><p>0905 123 456</p>",
        "number": "<p>Študentské číslo: 5512345678, ID 77-31</p><input value='1234567890'>",
        "iban": "<p>SK31 1200 0000 1987 4263 7541</p>",
        "cookie": "Set-Cookie: JSESSIONID=ABCDEF; Path=/student\n  cookie: a=b",
    }
    for case, body in clean_cases.items():
        cleaned, _ = clean(body, name, login, ["Peter Učiteľ"], "77-31")
        assert leftovers(cleaned, name, login, ["Peter Učiteľ"], "77-31") == [], (case, cleaned, leftovers(cleaned, name, login))
    # Double surname part by part, a Hungarian name, another person.
    for body, who, others in [("<p>Kováčová</p><p>Nováková-Kováčová Jana</p>", "Jana Nováková-Kováčová", []),
                              ("<p>Szőke Péter</p><p>Szoke</p>", "Péter Szőke", []),
                              ("<p>Vyučujúci: doc. Peter Učiteľ, PhD.</p>", name, ["Peter Učiteľ"])]:
        cleaned, _ = clean(body, who, "", others)
        assert leftovers(cleaned, who, "", others) == [], (body, cleaned)
    # What cannot be cleaned is reported, never called done.
    rest = leftovers(clean("<script>location='x.mais;jsessionid='+'Q1W2E3R4T5Y6'</script>\n<p>ok</p>", name, login)[0], name, login)
    assert rest and rest[0][0] == 1 and rest[0][1] == "jsessionid" and "Q1W2" not in rest[0][2], rest
    # Kept: page content, CSS with "cookie", dates, short numbers.
    page = "<style>.cookie:hover{color:red}</style><table><tr><td>Algebra</td><td>A</td><td>15.01.2027</td><td>6</td></tr></table>"
    assert clean(page, name, login)[0] == page
    # Files: UTF-16, UTF-8 with BOM, cp1250; originals unchanged; .clean.html refused.
    with tempfile.TemporaryDirectory() as folder:
        base = pathlib.Path(folder)
        text = "<p>Prihlásený: Jana Vzorová</p><td>Algebra – výborne</td>"
        for encoding in ["utf-8", "utf-8-sig", "cp1250", "utf-16"]:
            (base / f"p-{encoding}.html").write_bytes(text.encode(encoding))
        before = {p.name: p.read_bytes() for p in base.iterdir()}
        (base / "x.clean.html").write_text("Jana Vzorová", encoding="utf-8")
        files = sorted(str(p) for p in base.iterdir())
        assert run(files, [name, login, "", ""]) == 2  # 2: the .clean.html input was refused
        for p in base.glob("p-*.html"):
            if ".clean." in p.name:
                continue
            assert p.read_bytes() == before[p.name], p
            copy = p.with_name(p.stem + ".clean.html").read_bytes().decode("utf-8")
            assert "Algebra – výborne" in copy and "Vzorov" not in copy, (p, copy)
        assert (base / "x.clean.html").read_text(encoding="utf-8") == "Jana Vzorová"
    print("self-test OK")
    return 0


if __name__ == "__main__":
    sys.stdout.reconfigure(errors="replace")  # a console without UTF-8 must not stop the script
    args = sys.argv[1:]
    if args == ["--self-test"]:
        sys.exit(self_test())
    files = args or sorted(str(p) for p in pathlib.Path(".").glob("*.html") if ".clean." not in p.name)
    if not files:
        print("Nenašiel som žiadne .html súbory.")
        sys.exit(2)
    sys.exit(run(files))
