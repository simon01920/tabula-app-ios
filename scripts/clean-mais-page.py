#!/usr/bin/env python3
"""Clean saved MAIS pages before they are shared (docs/checklists/MAIS_OWNER_TEST.md).

Runs only on the owner's own computer, needs only Python 3 (standard library), sends nothing anywhere.
It asks for your name and login, writes a cleaned copy next to every file ("index.html" -> "index.clean.html")
and then lists what still looks personal. The original files are not changed. Share only the .clean.html files,
never put any of them into the public repository as they are.

Replaced: your name (both orders, with or without diacritics, each part), your login, e-mail addresses,
phone numbers, birth numbers, IBANs, numbers of 7 or more digits, long numbers or codes in value="...",
the code after jsessionid=, lines with Cookie: or Set-Cookie:.

Usage:  python3 clean-mais-page.py index.html terminy.html     (or no files: every .html in this folder)
        python3 clean-mais-page.py --self-test
"""
import html
import pathlib
import re
import sys
import unicodedata

LETTERS = {"a": "aáä", "c": "cč", "d": "dď", "e": "eéě", "i": "ií", "l": "lĺľ", "n": "nň", "o": "oóô", "r": "rŕř",
           "s": "sš", "t": "tť", "u": "uúů", "y": "yý", "z": "zž"}


def fold(text):
    return "".join(c for c in unicodedata.normalize("NFD", text.lower()) if not unicodedata.combining(c))


def loose(word):
    """A pattern for `word` that ignores case and Slovak diacritics."""
    return "".join(f"[{LETTERS[c]}]" if c in LETTERS else re.escape(c) for c in fold(word))


def clean(text, name, login):
    counts = {}

    def sub(kind, pattern, replacement, flags=re.IGNORECASE):
        nonlocal text
        text, n = re.subn(pattern, replacement, text, flags=flags)
        if n:
            counts[kind] = counts.get(kind, 0) + n

    sub("cookie lines", r"^.*\b(set-)?cookie\s*:.*$\n?", "", re.IGNORECASE | re.MULTILINE)
    sub("jsessionid", r"(jsessionid=)[^\s\"'&?;<>]+", r"\1X")
    parts = [p for p in re.split(r"\s+", name.strip()) if len(p) >= 2]
    if len(parts) >= 2:
        sub("name", r"\b" + r"\s+".join(loose(p) for p in parts) + r"\b", "Meno Priezvisko")
        sub("name", r"\b" + r"\s+".join(loose(p) for p in reversed(parts)) + r"\b", "Priezvisko Meno")
    for part in parts:
        if len(part) >= 3:
            sub("name", r"\b" + loose(part) + r"\b", "Xxx")
    if login.strip():
        sub("login", re.escape(login.strip()), "login")
    sub("e-mail", r"[\w.+-]+@[\w-]+(\.[\w-]+)+", "x@x.sk")
    sub("IBAN", r"\b[A-Z]{2}\d{2}(?:\s?\d{4}){4,7}\b", "SK0000000000000000000000", 0)
    sub("birth number", r"\b\d{6}\s?/\s?\d{3,4}\b", "000000/0000")
    sub("phone", r"(\+421|00421)\s?\d{3}\s?\d{3}\s?\d{3}\b|\b09\d{2}\s?\d{3}\s?\d{3}\b", "0900000000")
    sub("long value", r"(value\s*=\s*[\"'])(\d{5,}|[A-Za-z0-9+/=_-]{20,})([\"'])", r"\g<1>0\3")
    sub("long number", r"(?<!\d)(?<!\d[.,])\d{7,}(?!\d|[.,]\d)", lambda m: "0" * len(m.group(0)))
    return text, counts


def leftovers(text, name, login):
    """What still looks personal, searched in the decoded text (entities like &aacute; included)."""
    plain = fold(html.unescape(text))
    found = []
    for part in re.split(r"\s+", name.strip()):
        if len(part) >= 3 and re.search(r"\b" + re.escape(fold(part)) + r"\b", plain):
            found.append(f"name part '{part}'")
    if login.strip() and fold(login.strip()) in plain:
        found.append("login")
    if any(mail != "x@x.sk" for mail in re.findall(r"[\w.+-]+@[\w-]+(?:\.[\w-]+)+", plain)):
        found.append("an e-mail address")
    if re.search(r"jsessionid=(?!x\b)", plain):
        found.append("a jsessionid code")
    for number in re.findall(r"(?<!\d)(?<!\d[.,])\d{7,}(?!\d|[.,]\d)", plain):
        if set(number) != {"0"}:
            found.append(f"number {number[:3]}…")
    return found


def run(files):
    name = input("Vaše meno a priezvisko (ako ich ukazuje MAIS): ").strip()
    login = input("Váš login do MAIS: ").strip()
    if len(name.split()) < 2:
        print("Zadajte meno aj priezvisko.")
        return 2
    status = 0
    for path in files:
        source = pathlib.Path(path)
        text = source.read_text(encoding="utf-8", errors="replace")
        cleaned, counts = clean(text, name, login)
        target = source.with_name(source.stem + ".clean" + source.suffix)
        target.write_text(cleaned, encoding="utf-8")
        print(f"\n{source.name} -> {target.name}: " + (", ".join(f"{k} {v}x" for k, v in counts.items()) or "nothing replaced"))
        rest = leftovers(cleaned, name, login)
        if rest:
            status = 1
            print("  STILL IN THE FILE, check by hand: " + "; ".join(rest))
        else:
            print("  Nothing personal found any more. Still open the file once and look.")
    return status


def self_test():
    page = """<html><head><title>MAIS - Študent</title></head><body>
<div class="user">Prihlásený: Jana Vzorová (jvzorova)</div><p>Vzorová Jana, J&aacute;na</p>
<a href="home.mais;jsessionid=1A2B3C4D5E6F7A8B9C0D?x=1">Domov</a>
<input type="hidden" name="studentId" value="1234567890"><input name="t" value="aGVsbG8gd29ybGQgdGhpcyBpcyBsb25n">
<p>Študentské číslo: 5512345678, rodné číslo 015512/1234, IBAN SK31 1200 0000 1987 4263 7541, tel. 0905 123 456</p>
<p>E-mail: jana.vzorova@student.example.sk</p>
<table><tr><td>Algebra</td><td>A</td><td>15.01.2027</td><td>6</td></tr></table>
Set-Cookie: JSESSIONID=ABCDEF; Path=/student
</body></html>"""
    cleaned, counts = clean(page, "Jana Vzorová", "jvzorova")
    for secret in ["Vzorov", "jvzorova", "1A2B3C4D", "1234567890", "5512345678", "015512/1234", "1987 4263", "0905 123",
                   "student.example", "ABCDEF", "aGVsbG8"]:
        assert secret.lower() not in cleaned.lower(), secret
    for kept in ["Algebra", "15.01.2027", "<td>6</td>", 'name="studentId"', "home.mais;jsessionid=X"]:
        assert kept in cleaned, kept
    # Only an entity-written name part is left: it is reported, not missed.
    assert leftovers(cleaned, "Jana Vzorová", "jvzorova") == ["name part 'Jana'"], leftovers(cleaned, "Jana Vzorová", "jvzorova")
    assert leftovers("<p>nothing here 15.01.2027</p>", "Jana Vzorová", "jvzorova") == []
    print("self-test OK:", ", ".join(f"{k} {v}x" for k, v in sorted(counts.items())))
    return 0


if __name__ == "__main__":
    args = sys.argv[1:]
    if args == ["--self-test"]:
        sys.exit(self_test())
    files = args or sorted(str(p) for p in pathlib.Path(".").glob("*.html") if not p.stem.endswith(".clean"))
    if not files:
        print("Nenašiel som žiadne .html súbory.")
        sys.exit(2)
    sys.exit(run(files))
