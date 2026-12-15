"""The templates (fallback + gold) must pass NOEMA's own guard; the dataset must be big and balanced."""
from __future__ import annotations

import asyncio

from noema_reasoner import dataset, guard, templates
from noema_reasoner.client import Writer, WriterConfig


def test_dataset_size_and_gold_pass_the_guard():
    train, held = dataset.build(1200, seed=3)
    rows = train + held
    assert len(rows) >= 1000 and len(held) >= 100
    assert {r["task"] for r in rows} == {"alert", "story", "answer"} and {r["lang"] for r in rows} == {"en", "hi", "ta"}
    bad = []
    for r in rows:
        conf = r["facts"].get("confidence") if r["task"] == "alert" else None
        p = guard.check(r["gold"], r["facts"], r["lang"], conf)
        if p:
            bad.append((r["task"], r["lang"], p, r["gold"][:120]))
    assert not bad, bad[:5]


def test_guard_catches_invented_numbers_and_false_certainty():
    facts = {"name": "Aarav", "cry_minutes": 12, "time": "14:05"}
    assert guard.check("Aarav cried for 12 minutes, from 2:05 pm.", facts) == []
    assert any("numbers" in p for p in guard.check("Aarav cried for 40 minutes.", facts))
    assert guard.check("Aarav may be hungry.", facts, "en", "low") == []
    assert any("certain" in p for p in guard.check("Aarav is hungry.", facts, "en", "low"))
    assert any("language" in p for p in guard.check("Aarav is fine.", facts, "hi"))


def test_hindi_gender_and_tamil():
    f = {"name": "Diya", "sex": "female", "category": "safety:baby_alone", "severity": "urgent", "reasons": [], "confidence": "high"}
    assert "अकेली" in templates.alert(f, "hi")
    assert "अकेला" in templates.alert({**f, "sex": "male", "name": "Aarav"}, "hi")
    assert "தனியாக" in templates.alert(f, "ta")
    a = templates.answer({"intent": "sleep_today", "name": "Diya", "sex": "female", "data": {"sleep_hours": 4.5, "naps": 2}}, "hi")
    assert "सोई" in a


def test_writer_falls_back_to_template_without_a_model():
    w = Writer(WriterConfig())
    f = {"question": "When did he eat?", "intent": "last_feed", "name": "Aarav",
         "data": {"time": "13:10", "method": "bottle", "amount_ml": 150}}
    out = asyncio.run(w.write("answer", f, "en"))
    assert out.source == "template" and "1:10 pm" in out.text and "150 ml" in out.text


def test_writer_rejects_bad_model_text(monkeypatch):
    w = Writer(WriterConfig(reasoner_url="http://reasoner.invalid/v1"))

    async def fake(msgs, timeout):
        return "Aarav drank 400 ml at 9 pm."
    monkeypatch.setattr(w, "_reasoner", fake)
    f = {"question": "Last feed?", "intent": "last_feed", "name": "Aarav", "data": {"time": "13:10", "amount_ml": 150}}
    out = asyncio.run(w.write("answer", f, "en"))
    assert out.source == "template" and any("numbers" in p for p in out.problems)

    async def good(msgs, timeout):
        return "Aarav had a 150 ml bottle at 1:10 pm."
    monkeypatch.setattr(w, "_reasoner", good)
    out = asyncio.run(w.write("answer", f, "en"))
    assert out.source == "reasoner"
