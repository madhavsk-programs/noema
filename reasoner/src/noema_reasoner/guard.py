"""Checks a model's text against the facts it was given, before anyone sees it.

A small model can invent a number ("cried for 40 minutes") or sound certain when NOEMA isn't.
If a check fails, the backend uses the template text instead.
"""

from __future__ import annotations

import json
import re

_NUM = re.compile(r"\d+(?:[.,:]\d+)?")
# Digits in other scripts -> ASCII (Hindi uses Devanagari digits sometimes; Tamil rarely).
_DIGITS = str.maketrans("०१२३४५६७८९௦௧௨௩௪௫௬௭௮௯", "01234567890123456789")
HEDGES = {
    "en": ("not sure", "may ", "might", "seems", "looks like", "possibly", "can't tell", "unclear", "unsure", "could be"),
    "hi": ("शायद", "लगता", "पक्का नहीं", "साफ़ नहीं", "हो सकता", "निश्चित नहीं"),
    "ta": ("இருக்கலாம்", "தெரிகிறது", "உறுதியாக", "தெளிவாக இல்லை", "போல"),
}


def numbers(text: str) -> set[str]:
    out = set()
    for n in _NUM.findall(text.translate(_DIGITS)):
        n = n.replace(",", ".")
        out.add(n)
        if ":" in n:  # 14:05 -> also 2:05 (12-hour form)
            h, mi = n.split(":")[:2]
            out.add(f"{int(h) % 12 or 12}:{mi}")
            out.add(str(int(h)))
            out.add(str(int(h) % 12 or 12))
        elif "." in n:
            a, b = n.split(".", 1)
            out.add(a)
            out.add(str(round(float(n))))
            out.add(f"{float(n):g}")
        else:
            out.add(str(int(n)))
    return out


def check(text: str, facts: dict, lang: str = "en", confidence: str | None = None) -> list[str]:
    """Problems found ([] = fine)."""
    problems = []
    t = text.strip()
    if not t:
        return ["empty"]
    if len(t) > 1200:
        problems.append("too long")
    allowed = numbers(json.dumps(facts, ensure_ascii=False))
    allowed |= {"1", "2", "3", "0", "112", "24", "12"}  # one / two / three, emergency number, hours in a day
    invented = sorted(n for n in numbers(t) if n not in allowed)
    if invented:
        problems.append("numbers not in the facts: " + ", ".join(invented))
    if confidence == "low" and not any(h in t.lower() for h in HEDGES.get(lang, HEDGES["en"])):
        problems.append("sounds certain, but confidence is low")
    if lang in ("hi", "ta") and not re.search(r"[ऀ-ॿ஀-௿]", t):
        problems.append("not in the requested language")
    return problems
