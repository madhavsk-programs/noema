"""Phase 4: personal baseline, pattern alerts, confidence, feedback, auto-soothe."""
from __future__ import annotations

import asyncio
import uuid
from datetime import date, datetime, time, timedelta
from zoneinfo import ZoneInfo

import pytest
from conftest import detection, now, reading

from noema_backend import baseline
from noema_backend.db import get_database
from noema_backend.ingest import store
from noema_demo.generator import DemoConfig, People, generate_week

IST = ZoneInfo("Asia/Kolkata")
TODAY = datetime.now(IST).date()


@pytest.fixture
def history(client, family):
    """A generated week (ending yesterday) for the test family's baby and room phone."""
    people = People(uuid.UUID(family["baby_id"]), uuid.UUID(family["device_id"]),
                    uuid.UUID(family["parent"]["id"]), uuid.uuid4(), uuid.uuid4())
    week = generate_week(people, DemoConfig(end_date=TODAY - timedelta(days=1), until_now=False, seed=3,
                                            date_of_birth=date(2026, 5, 10)))

    async def load():
        async with get_database().sessionmaker() as s:
            for e in week.readings + week.detections:
                await store(s, e)
            await s.commit()

    asyncio.run(load())
    baseline.invalidate()
    yield family
    baseline.invalidate()


def at(hh: int, mm: int = 0) -> datetime:
    return datetime.combine(TODAY, time(hh, mm), IST)


def minutes(f, start: datetime, n: int, **over):
    return [reading(f, (start + timedelta(minutes=i)).isoformat(), **over) for i in range(n)]


def send(client, f, envs):
    r = client.post("/v1/device/envelopes", headers=f["dh"], json=envs)
    assert r.status_code == 200, r.text


def alerts(client, f):
    return client.get(f"/v1/babies/{f['baby_id']}/alerts", headers=f["parent"]["h"],
                      params={"start": (datetime.now(IST) - timedelta(days=2)).isoformat(),
                              "end": (datetime.now(IST) + timedelta(days=2)).isoformat()}).json()


def test_baseline_and_insights(client, history):
    r = client.get(f"/v1/babies/{history['baby_id']}/insights", headers=history["parent"]["h"]).json()
    assert r["baseline_ready"] and r["days_of_history"] == 7
    assert len(r["usual_nap_times"]) == 3
    evening = next(x for x in r["crying_by_hour"] if x["hour"] == 17)
    morning = next(x for x in r["crying_by_hour"] if x["hour"] == 7)
    assert evening["usual"] > morning["usual"]  # learned the evening fussy period


def test_usual_evening_fussing_is_not_an_alarm(client, history):
    # a quarter hour with a few minutes of fussing and a parent present at 6 pm: usual for this baby
    send(client, history, minutes(history, at(18, 0), 10, cry_seconds=0, adult_present=0.9)
         + minutes(history, at(18, 10), 5, cry_seconds=12, adult_present=0.9))
    a = alerts(client, history)
    assert not [x for x in a if x["severity"] in ("urgent", "emergency")]
    assert any(x["title"].endswith("fussy, as usual at this time") and x["severity"] == "info" for x in a)


def test_unusual_crying_gives_one_explained_alert(client, history):
    send(client, history, minutes(history, at(10, 30), 5, cry_seconds=45, adult_present=0.9, movement=0.8))
    pattern = [x for x in alerts(client, history) if x["category"] == "pattern:unusual"]
    assert len(pattern) == 1
    a = pattern[0]
    assert a["title"] == "Unusual for Aarav" and a["message"].startswith("Unusual for Aarav: crying")
    crying = next(r for r in a["reasons"] if r["signal"] == "crying")
    assert "min/hour at this time" in crying["usual"]
    assert a["confidence"]["level"] in ("medium", "high")


def test_blocked_camera_turns_it_into_unsure(client, history):
    send(client, history, minutes(history, at(10, 30), 5, cry_seconds=45, adult_present=0.9,
                                  quality={"video": 0.05, "audio": 0.9, "camera_blocked": True}))
    a = next(x for x in alerts(client, history) if x["category"] == "pattern:unusual")
    assert a["title"] == "Unsure what's happening with Aarav"
    assert a["severity"] == "watch" and a["confidence"]["level"] == "low"


def test_feedback_makes_an_alert_kind_quieter(client, history):
    b, h = history["baby_id"], history["parent"]["h"]
    for hh in (9, 11):
        send(client, history, minutes(history, at(hh, 0), 5, cry_seconds=45, adult_present=0.9, movement=0.8))
        a = next(x for x in alerts(client, history) if x["category"] == "pattern:unusual" and x["status"] == "open")
        up = {"type": "alert_update", "id": str(uuid.uuid4()), "baby_id": b, "source": "family", "ts": now(),
              "payload": {"alert_id": a["alert_id"], "action": "feedback_not_useful"}}
        client.post(f"/v1/babies/{b}/envelopes", headers=h, json=up)
        client.post(f"/v1/babies/{b}/envelopes", headers=h, json={**up, "id": str(uuid.uuid4()),
                    "payload": {"alert_id": a["alert_id"], "action": "resolved"}})
    send(client, history, minutes(history, at(13, 30), 5, cry_seconds=45, adult_present=0.9, movement=0.8))
    latest = max((x for x in alerts(client, history) if x["category"] == "pattern:unusual"), key=lambda x: x["ts"])
    assert any(r["signal"] == "your feedback" for r in latest["reasons"])


def test_auto_soothe_plays_and_reports(client, history):
    b, h = history["baby_id"], history["parent"]["h"]
    client.put(f"/v1/babies/{b}/settings", headers=h, json={"auto_soothe": True, "soothe_sound": "lullaby"})
    with client.websocket_connect(f"/ws/device?token={history['device_token']}") as dev:
        dev.send_json(minutes(history, at(14, 0), 2, cry_seconds=40, adult_present=0.0))
        msgs = [dev.receive_json() for _ in range(2)]
        cmd = next(m for m in msgs if m.get("type") == "command")
        assert cmd["payload"]["action"] == "play_sound" and cmd["payload"]["sound"] == "lullaby"
        assert cmd["source"] == "engine"
    send(client, history, minutes(history, at(14, 2), 2, cry_seconds=0, adult_present=0.0))
    titles = [x["title"] for x in alerts(client, history)]
    assert "Played lullaby for Aarav" in titles and "Aarav settled after the lullaby" in titles


# ------------------------------------------------------------------ escalation, quiet hours, follow-up

from noema_backend import alerting  # noqa: E402
from conftest import register  # noqa: E402


def family_chain(client, f):
    """Priya (1) + Rohan (2) + Dadi (3), each with a push token."""
    b, h = f["baby_id"], f["parent"]["h"]
    rohan, dadi = register(client, "Rohan"), register(client, "Dadi")
    client.post(f"/v1/babies/{b}/members", headers=h, json={"email": rohan["email"], "role": "parent", "escalation_order": 2})
    client.post(f"/v1/babies/{b}/members", headers=h, json={"email": dadi["email"], "role": "grandparent", "escalation_order": 3})
    for who, tok in ((f["parent"], "tok-priya-00001"), (rohan, "tok-rohan-00001"), (dadi, "tok-dadi-000001")):
        client.post("/v1/me/push-tokens", headers=who["h"], json={"token": tok})
    return rohan, dadi


def test_escalation_chain(client, family):
    family_chain(client, family)
    send(client, family, [detection(family, {"kind": "presence", "what": "baby_alone", "confidence": 0.9, "alone_seconds": 300})])
    a = alerts(client, family)[0]
    sent = client.app.state.notifier.sent
    assert set(sent[-1].tokens) == {"tok-priya-00001", "tok-rohan-00001", "tok-dadi-000001"}  # everyone first
    t0 = datetime.fromisoformat(a["ts"])
    st = client.app.state
    steps = asyncio.run(alerting.tick(st.hub, st.notifier, now=t0 + timedelta(seconds=125)))
    assert steps == 1 and sent[-1].tokens == ["tok-rohan-00001"] and sent[-1].title.startswith("Escalated:")
    asyncio.run(alerting.tick(st.hub, st.notifier, now=t0 + timedelta(seconds=245)))
    assert sent[-1].tokens == ["tok-dadi-000001"]
    asyncio.run(alerting.tick(st.hub, st.notifier, now=t0 + timedelta(seconds=490)))
    kinds = [m.data.get("kind") for m in sent[-2:]]
    assert kinds == ["ring", "hospital"] and sent[-2].data_only
    a = alerts(client, family)[0]
    assert a["status"] == "escalated" and a["escalation_level"] == 4
    # acknowledged alerts stop escalating
    assert asyncio.run(alerting.tick(st.hub, st.notifier, now=t0 + timedelta(seconds=900))) == 0


def test_quiet_hours_hold_back_watch_alerts_but_not_urgent(client, family):
    b, h = family["baby_id"], family["parent"]["h"]
    client.post("/v1/me/push-tokens", headers=h, json={"token": "tok-priya-00001"})
    r = client.put(f"/v1/babies/{b}/me/alerts", headers=h, json={"quiet_start": "00:00", "quiet_end": "23:59"})
    assert r.status_code == 200
    sent = client.app.state.notifier.sent
    send(client, family, [detection(family, {"kind": "room_condition", "what": "too_noisy", "value": 60, "unit": "dB", "confidence": 0.9})])
    assert not sent or sent[-1].tokens == []  # watch: held back
    send(client, family, [detection(family, {"kind": "dangerous_sound", "label": "glass_break", "confidence": 0.9})])
    assert sent[-1].tokens == ["tok-priya-00001"]  # urgent: gets through


def test_not_settling_follow_up(client, history):
    b, h = history["baby_id"], history["parent"]["h"]
    send(client, history, minutes(history, at(10, 30), 5, cry_seconds=45, adult_present=0.9, movement=0.8))
    a = next(x for x in alerts(client, history) if x["category"] == "pattern:unusual")
    ack_time = at(10, 36)
    client.post(f"/v1/babies/{b}/envelopes", headers=h, json={
        "type": "alert_update", "id": str(uuid.uuid4()), "baby_id": b, "source": "family", "ts": ack_time.isoformat(),
        "payload": {"alert_id": a["alert_id"], "action": "with_baby"}})
    send(client, history, minutes(history, at(10, 35), 6, cry_seconds=40, adult_present=0.9))
    st = client.app.state
    asyncio.run(alerting.tick(st.hub, st.notifier, now=ack_time + timedelta(minutes=5, seconds=30)))
    follow = [x for x in alerts(client, history) if x["category"] == "crying:not_settling"]
    assert len(follow) == 1 and "still crying" in follow[0]["message"]


def test_paused_person_gets_no_pushes_until_they_resume(client, family):
    rohan, _ = family_chain(client, family)
    b, h = family["baby_id"], family["parent"]["h"]
    client.put(f"/v1/babies/{b}/me/alerts", headers=h, json={"min_severity": "urgent"})
    r = client.put(f"/v1/babies/{b}/me/alerts/paused", headers=h, json={"paused": True})
    assert r.status_code == 200 and r.json()["paused"] and r.json()["min_severity"] == "urgent"  # other settings kept
    sent = client.app.state.notifier.sent
    send(client, family, [detection(family, {"kind": "presence", "what": "baby_alone", "confidence": 0.9, "alone_seconds": 300})])
    assert "tok-priya-00001" not in sent[-1].tokens and "tok-rohan-00001" in sent[-1].tokens  # even emergencies skip her
    client.put(f"/v1/babies/{b}/me/alerts/paused", headers=h, json={"paused": False})
    send(client, family, [detection(family, {"kind": "dangerous_sound", "label": "glass_break", "confidence": 0.9})])
    assert "tok-priya-00001" in sent[-1].tokens
