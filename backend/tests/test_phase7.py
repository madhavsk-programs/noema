"""Phase 7: NOEMA-Reasoner (alert wording, daily story, Ask NOEMA), languages, voice."""
from __future__ import annotations

import asyncio
import uuid
from datetime import date, datetime, timedelta, timezone
from zoneinfo import ZoneInfo

import pytest
from conftest import detection, now, register

from noema_backend import baseline, medicines, reasoning, voice
from noema_backend.db import get_database
from noema_backend.ingest import Fanout, store
from noema_demo.generator import DemoConfig, People, generate_week
from noema_reasoner.client import Writer, WriterConfig

IST = ZoneInfo("Asia/Kolkata")
TODAY = datetime.now(IST).date()


@pytest.fixture
def history(client, family):
    people = People(uuid.UUID(family["baby_id"]), uuid.UUID(family["device_id"]),
                    uuid.UUID(family["parent"]["id"]), uuid.uuid4(), uuid.uuid4())
    week = generate_week(people, DemoConfig(end_date=TODAY - timedelta(days=1), until_now=False, seed=5,
                                            date_of_birth=date(2026, 5, 10)))

    async def load():
        async with get_database().sessionmaker() as s:
            for e in week.readings + week.care_logs:
                await store(s, e)
            await s.commit()
    asyncio.run(load())
    baseline.invalidate()
    getattr(reasoning.writer, "cache_clear", lambda: None)()
    yield family
    getattr(reasoning.writer, "cache_clear", lambda: None)()


def member(client, f, name, role, lang, token):
    u = register(client, name)
    client.post(f"/v1/babies/{f['baby_id']}/members", headers=f["parent"]["h"], json={"email": u["email"], "role": role})
    assert client.patch("/v1/me", headers=u["h"], json={"language": lang}).json()["language"] == lang
    client.post("/v1/me/push-tokens", headers=u["h"], json={"token": token})
    return u


def care(client, f, who, payload, when=None):
    env = {"type": "care_log", "id": str(uuid.uuid4()), "baby_id": f["baby_id"], "source": "family", "ts": now(),
           "payload": {"occurred_at": (when or datetime.now(timezone.utc)).isoformat(), **payload}}
    assert client.post(f"/v1/babies/{f['baby_id']}/envelopes", headers=who["h"], json=env).status_code == 200


def fake_writer(monkeypatch, reply):
    w = Writer(WriterConfig(reasoner_url="http://reasoner.test/v1"))

    async def call(msgs, timeout):
        return reply(msgs)
    monkeypatch.setattr(w, "_reasoner", call)
    monkeypatch.setattr(reasoning, "writer", lambda: w)
    return w


# ------------------------------------------------------------------ story and Ask NOEMA


def test_daily_story_from_the_records(client, history):
    b, h = history["baby_id"], history["parent"]["h"]
    y = (TODAY - timedelta(days=1)).isoformat()
    s = client.get(f"/v1/babies/{b}/story", headers=h, params={"day": y}).json()
    f = s["facts"]
    assert s["source"] == "template" and f["sleep_hours"] > 9 and f["feeds"] >= 4 and f["wet_diapers"] >= 4
    assert f"{f['sleep_hours']:.1f}".rstrip("0").rstrip(".") in s["text"] and "Aarav" in s["text"]
    assert "usual_cry_minutes" in f  # a week of history gives a "usual"
    hi = client.get(f"/v1/babies/{b}/story", headers=h, params={"day": y, "lang": "hi"}).json()
    assert "घंटे" in hi["text"]
    assert client.get(f"/v1/babies/{b}/story", headers=h, params={"day": str(TODAY + timedelta(days=1))}).status_code == 422


def test_story_uses_the_reasoner_only_when_it_sticks_to_the_facts(client, history, monkeypatch):
    b, h = history["baby_id"], history["parent"]["h"]
    day = (TODAY - timedelta(days=2)).isoformat()
    fake_writer(monkeypatch, lambda msgs: "Aarav had a lovely day and slept 99 hours.")
    s = client.get(f"/v1/babies/{b}/story", headers=h, params={"day": day, "lang": "en"}).json()
    assert s["source"] == "template"  # 99 hours isn't in the facts
    day3 = (TODAY - timedelta(days=3)).isoformat()
    fake_writer(monkeypatch, lambda msgs: "Aarav had a calm, happy day with plenty of sleep.")
    s = client.get(f"/v1/babies/{b}/story", headers=h, params={"day": day3, "lang": "en"}).json()
    assert s["source"] == "reasoner" and s["text"].startswith("Aarav had a calm")
    again = client.get(f"/v1/babies/{b}/story", headers=h, params={"day": day3, "lang": "en"}).json()
    assert again["text"] == s["text"]  # past days are kept


def test_ask_noema(client, history):
    b, h = history["baby_id"], history["parent"]["h"]
    fed = datetime.now(timezone.utc) - timedelta(minutes=75)
    care(client, history, history["parent"], {"kind": "feed", "method": "bottle", "amount_ml": 150}, fed)
    a = client.post(f"/v1/babies/{b}/ask", headers=h, json={"question": "When did Aarav last eat?"}).json()
    assert a["intent"] == "last_feed" and "150 ml" in a["answer"] and "1 h 15 min ago" in a["answer"]
    a = client.post(f"/v1/babies/{b}/ask", headers=h, json={"question": "आज कितने डायपर बदले?", "lang": "hi"}).json()
    assert a["intent"] == "diapers" and "डायपर" in a["answer"]
    a = client.post(f"/v1/babies/{b}/ask", headers=h, json={"question": "How did he sleep last night?"}).json()
    assert a["intent"] == "last_night" and "last night" in a["answer"]
    a = client.post(f"/v1/babies/{b}/ask", headers=h, json={"question": "Will it rain tomorrow?"}).json()
    assert a["intent"] == "unknown" and "not sure" in a["answer"]
    assert reasoning.detect_intent("Calpol diya?") == "medicine"
    assert reasoning.detect_intent("அடுத்த குட்டித் தூக்கம் எப்போது?") == "next_nap"


# ------------------------------------------------------------------ languages


def test_alerts_and_prompts_in_each_persons_language(client, family):
    b = family["baby_id"]
    client.post("/v1/me/push-tokens", headers=family["parent"]["h"], json={"token": "tok-priya-00001"})
    member(client, family, "Sunita", "caregiver", "hi", "tok-sunita-0001")
    member(client, family, "Kavya", "grandparent", "ta", "tok-kavya-00001")
    sent = client.app.state.notifier.sent
    r = client.post("/v1/device/envelopes", headers=family["dh"], json=[detection(
        family, {"kind": "presence", "what": "baby_alone", "confidence": 0.9, "alone_seconds": 300})])
    assert r.status_code == 200
    pushes = {m.tokens[0]: m for m in sent if m.data.get("kind") == "alert"}
    assert pushes["tok-priya-00001"].title == "Aarav is alone"
    assert "अकेला" in pushes["tok-sunita-0001"].title
    assert "தனியாக" in pushes["tok-kavya-00001"].title
    alert_id = pushes["tok-priya-00001"].data["alert_id"]
    t = client.get(f"/v1/babies/{b}/alerts/{alert_id}/text", headers=family["parent"]["h"], params={"lang": "hi"}).json()
    assert t["source"] == "template" and "अकेला" in t["title"]

    # The dose reminder reaches the Hindi-speaking nanny in Hindi.
    due = (datetime.now(IST) - timedelta(minutes=5))
    if due.date() != TODAY:
        pytest.skip("too close to midnight")
    client.post(f"/v1/babies/{b}/medicines", headers=family["parent"]["h"], json={
        "name": "Calpol", "strength": "120 mg/5 ml", "doses": [{"time_of_day": due.strftime("%H:%M"), "amount": 4, "unit": "ml"}]})
    st = client.app.state

    async def tick():
        async with get_database().sessionmaker() as s:
            await medicines.tick(s, Fanout(st.hub, st.notifier), datetime.now(timezone.utc))
    asyncio.run(tick())
    dose = [m for m in sent if m.data.get("kind") == "dose"]
    assert len(dose) == 1 and dose[0].tokens == ["tok-sunita-0001"] and dose[0].title == "दवा का समय: Calpol"


# ------------------------------------------------------------------ voice


def test_parent_voice_for_soothing(client, family, monkeypatch):
    b, h = family["baby_id"], family["parent"]["h"]
    assert client.post("/v1/voice/speak", headers=h, json={"text": "hello"}).status_code == 503
    assert client.post(f"/v1/babies/{b}/voice/soothe", headers=h, json={}).status_code == 409

    async def fake_clone(name, samples):
        return "voice-priya-1", None
    calls = []

    async def fake_tts(text, voice_id=None, engine=None):
        calls.append((text, voice_id))
        return b"ID3 fake mp3"
    monkeypatch.setattr(voice, "clone_voice", fake_clone)
    monkeypatch.setattr(voice, "tts", fake_tts)
    rec = client.post(f"/v1/babies/{b}/voice/recordings", headers=h, data={"title": "Shh from Mummy", "consent": "true"},
                      files={"file": ("me.m4a", b"\x00\x00\x00 ftypM4A fake", "audio/mp4")}).json()
    assert rec["kind"] == "recording" and rec["voice_cloned"] is True
    got = client.get("/v1/device/voice/latest", headers=family["dh"])
    assert got.status_code == 200 and got.content.startswith(b"\x00\x00\x00 ftyp")
    so = client.post(f"/v1/babies/{b}/voice/soothe", headers=h, json={"lang": "hi"}).json()
    assert so["kind"] == "soothe" and calls[-1][1] == "voice-priya-1" and "सो जाओ" in calls[-1][0]
    assert client.get(f"/v1/device/voice/{so['id']}", headers=family["dh"]).content == b"ID3 fake mp3"
    assert [a["kind"] for a in client.get(f"/v1/babies/{b}/voice/assets", headers=h).json()] == ["soothe", "recording"]


def test_translated_voice_note(client, family, monkeypatch):
    b, h = family["baby_id"], family["parent"]["h"]
    nanny = member(client, family, "Sunita", "caregiver", "hi", "tok-sunita-0001")

    async def fake_transcribe(audio, mime):
        return {"transcript": "Please give him the 2 pm bottle.", "language": "en"}

    async def fake_translate(text, lang, timeout_s=None):
        return "कृपया उसे दोपहर 2 बजे की बोतल दें।" if lang == "hi" else None

    async def fake_tts(text, voice_id=None, engine=None):
        return b"ID3 hindi speech"
    monkeypatch.setattr(voice, "transcribe", fake_transcribe)
    monkeypatch.setattr(reasoning.writer(), "translate", fake_translate)
    monkeypatch.setattr(voice, "tts", fake_tts)
    r = client.post(f"/v1/babies/{b}/voice-notes", headers=h, data={"to": "caregivers"},
                    files={"file": ("n.m4a", b"\x00\x00\x00 ftyp note", "audio/mp4")})
    assert r.status_code == 201, r.text
    sent = [m for m in client.app.state.notifier.sent if m.data.get("kind") == "voice_note"]
    assert sent[-1].tokens == ["tok-sunita-0001"] and "दोपहर" in sent[-1].body
    notes = client.get(f"/v1/babies/{b}/voice-notes", headers=nanny["h"]).json()
    assert notes[0]["text"].startswith("कृपया") and notes[0]["translated_audio_id"] and notes[0]["transcript"].startswith("Please")
    audio = client.get(f"/v1/babies/{b}/voice/assets/{notes[0]['translated_audio_id']}/file", headers=nanny["h"])
    assert audio.content == b"ID3 hindi speech"
    mine = client.get(f"/v1/babies/{b}/voice-notes", headers=h).json()
    assert mine[0]["mine"] and mine[0]["text"].startswith("Please")
