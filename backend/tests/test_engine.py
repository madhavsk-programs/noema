from __future__ import annotations

from datetime import datetime, timedelta, timezone

from conftest import detection, reading


def _alerts(client, f):
    return client.get(f"/v1/babies/{f['baby_id']}/alerts", headers=f["parent"]["h"]).json()


def _send(client, f, envs):
    r = client.post("/v1/device/envelopes", headers=f["dh"], json=envs)
    assert r.status_code == 200, r.text


def test_cry_start_raises_one_watch_alert_with_cooldown(client, family):
    _send(client, family, [detection(family, {"kind": "cry", "phase": "start", "confidence": 0.92,
                                              "reason_hint": {"label": "tired", "confidence": 0.6}})])
    _send(client, family, [detection(family, {"kind": "cry", "phase": "start", "confidence": 0.92})])
    alerts = _alerts(client, family)
    assert len(alerts) == 1
    a = alerts[0]
    assert a["severity"] == "watch" and a["title"] == "Aarav started crying"
    assert a["confidence"]["level"] == "high"
    assert any(r["signal"] == "sound of the cry" and r["observed"].startswith("tired") for r in a["reasons"])


def test_persistent_unattended_crying_is_urgent(client, family):
    base = (datetime.now(timezone.utc) - timedelta(minutes=6)).replace(second=0, microsecond=0)
    envs = [reading(family, (base + timedelta(minutes=i)).isoformat(), cry_seconds=40, adult_present=0.0)
            for i in range(4)]
    _send(client, family, envs)
    urgent = [a for a in _alerts(client, family) if a["severity"] == "urgent"]
    assert len(urgent) == 1
    assert urgent[0]["title"] == "Aarav keeps crying"
    assert "no one seems to be in the room" in urgent[0]["message"]
    # one more crying minute does not repeat the alert (cool-down)
    _send(client, family, [reading(family, (base + timedelta(minutes=4)).isoformat(), cry_seconds=50)])
    assert len([a for a in _alerts(client, family) if a["severity"] == "urgent"]) == 1


def test_danger_zone_and_low_confidence_downgrade(client, family):
    _send(client, family, [detection(family, {"kind": "zone", "zone_id": "z1", "zone_name": "Bed edge",
                                              "zone_kind": "danger", "transition": "enter", "confidence": 0.9})])
    _send(client, family, [detection(family, {"kind": "hazard_object", "label": "knife", "confidence": 0.45})])
    by_title = {a["title"]: a for a in _alerts(client, family)}
    assert by_title["Aarav is in the Bed edge zone"]["severity"] == "urgent"
    knife = by_title["Dangerous object near Aarav"]
    assert knife["severity"] == "watch" and "isn't sure" in knife["message"]


def test_camera_blocked_alert_and_smoke_alarm_emergency(client, family):
    _send(client, family, [
        detection(family, {"kind": "device_health", "what": "camera_blocked", "confidence": 0.99}),
        detection(family, {"kind": "dangerous_sound", "label": "smoke_alarm", "confidence": 0.9}),
        detection(family, {"kind": "zone", "zone_id": "c", "zone_name": "Cot", "zone_kind": "cot",
                           "transition": "enter", "confidence": 0.9}),
    ])
    sev = {a["title"]: a["severity"] for a in _alerts(client, family)}
    assert sev == {"Room camera is blocked": "urgent", "Smoke alarm in Aarav's room": "emergency"}


def _care(client, f, kind, minutes_ago, **payload):
    from uuid import uuid4
    t = (datetime.now(timezone.utc) - timedelta(minutes=minutes_ago)).isoformat()
    env = {"type": "care_log", "id": str(uuid4()), "baby_id": f["baby_id"], "source": "family",
           "ts": datetime.now(timezone.utc).isoformat(), "payload": {"kind": kind, "occurred_at": t, **payload}}
    r = client.post(f"/v1/babies/{f['baby_id']}/envelopes", headers=f["parent"]["h"], json=env)
    assert r.status_code == 200, r.text


def test_cry_alert_explains_likely_reason_from_care_log(client, family):
    _care(client, family, "feed", 245, method="bottle", amount_ml=150)   # 4 h ago: past the usual gap
    _care(client, family, "diaper", 30, wet=True, dirty=False)            # recent: not a reason
    _send(client, family, [detection(family, {"kind": "cry", "phase": "start", "confidence": 0.9})])
    a = _alerts(client, family)[0]
    assert "Maybe hungry: last feed 4 h 5 min ago." in a["message"]
    hungry = next(r for r in a["reasons"] if r["signal"] == "maybe hungry")
    assert hungry["usual"].startswith("feeds about every")
    assert not any(r["signal"] == "maybe discomfort" for r in a["reasons"])


def test_pain_like_signs_alert_has_breakdown(client, family):
    _send(client, family, [detection(family, {"kind": "body", "what": "pain_signs", "pain_score": 7.5,
                                              "signs": {"face": 2, "cry": 2, "activity": 1}, "confidence": 0.8})])
    a = _alerts(client, family)[0]
    assert a["title"] == "Pain-like signs in Aarav" and a["severity"] == "urgent"
    assert "not" not in a["title"].lower() and "diagnos" not in a["message"].lower()
    signals = [r["signal"] for r in a["reasons"]]
    assert signals[:3] == ["pain-like signs", "face", "cry"]
    # a low score is not alerted
    _send(client, family, [detection(family, {"kind": "body", "what": "pain_signs", "pain_score": 3,
                                              "signs": {"face": 1}, "confidence": 0.8})])
    assert len(_alerts(client, family)) == 1


def test_alert_resolves_itself_when_situation_ends(client, family):
    _send(client, family, [detection(family, {"kind": "presence", "what": "out_of_view", "confidence": 0.9})])
    assert _alerts(client, family)[0]["status"] == "open"
    _send(client, family, [detection(family, {"kind": "presence", "what": "back_in_view", "confidence": 0.9})])
    a = _alerts(client, family)
    assert len(a) == 1 and a[0]["status"] == "resolved"
