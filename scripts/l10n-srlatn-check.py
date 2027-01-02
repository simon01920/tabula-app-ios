#!/usr/bin/env python3
"""sr-Latn must be the 1:1 transliteration of sr. Lists keys where it is not; --fix rewrites sr-Latn (state needs_review).
Uses scripts/lib/l10n_common.sr_to_latin. Exit 1 when differences exist (validate.sh treats that as WARN)."""
import pathlib
import sys

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent / "lib"))
import l10n_common as L  # noqa: E402

ROOT = pathlib.Path(__file__).resolve().parent.parent
FILES = ["Resources/Localizable.xcstrings", "Resources/InfoPlist.xcstrings"]


def units(loc, path=()):
    """Yield (path, stringUnit) for a plain value or every plural/device variation."""
    if "stringUnit" in loc:
        yield path, loc["stringUnit"]
    for kind, forms in loc.get("variations", {}).items():
        for name, sub in forms.items():
            yield from units(sub, path + (kind, name))


def main(fix):
    diffs = 0
    for rel in FILES:
        p = ROOT / rel
        if not p.exists():
            continue
        cat = L.load_catalog(p)
        for key, entry in cat["strings"].items():
            locs = entry.get("localizations", {})
            if "sr" not in locs or "sr-Latn" not in locs:
                continue
            lat = dict(units(locs["sr-Latn"]))
            for path, u in units(locs["sr"]):
                want = L.sr_to_latin(u["value"])
                tgt = lat.get(path)
                if tgt is None or tgt["value"] == want:
                    continue
                diffs += 1
                print(f"{rel} {key} {'/'.join(path)}\n  sr     : {u['value']}\n  sr-Latn: {tgt['value']}\n  derived: {want}")
                if fix:
                    tgt["value"], tgt["state"] = want, "needs_review"
        if fix:
            p.write_text(L.dump(cat), encoding="utf-8")
    print(f"{diffs} sr-Latn value(s) differ from the transliteration of sr")
    return 1 if diffs and not fix else 0


if __name__ == "__main__":
    sys.exit(main("--fix" in sys.argv))
