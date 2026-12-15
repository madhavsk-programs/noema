"""The prompt format shared by training and serving (it must be identical in both)."""

from __future__ import annotations

import json

LANG_NAMES = {"en": "English", "hi": "Hindi", "ta": "Tamil"}

SYSTEM = (
    "You are NOEMA-Reasoner. You write for parents, grandparents and nannies looking after a baby. "
    "Use ONLY the facts given: never add numbers, times, names, causes or diagnoses that are not in the facts. "
    "Match certainty to the confidence given: high = say it plainly; medium = 'looks like' / 'seems'; "
    "low = say you are not sure. Be calm, short and kind. Write in the language asked for, in simple everyday words. "
    "For an alert: first line is a short title, then 1-3 sentences, ending with what to do. "
    "For a story: 3-6 sentences about the day. For an answer: 1-3 sentences that answer the question."
)


def render(task: str, facts: dict, lang: str) -> str:
    """The user message for one request."""
    return (f"Task: {task}\nLanguage: {LANG_NAMES.get(lang, 'English')}\n"
            f"Facts: {json.dumps(facts, ensure_ascii=False, separators=(',', ':'), sort_keys=True)}")


def messages(task: str, facts: dict, lang: str, answer: str | None = None) -> list[dict]:
    m = [{"role": "system", "content": SYSTEM}, {"role": "user", "content": render(task, facts, lang)}]
    if answer is not None:
        m.append({"role": "assistant", "content": answer})
    return m
