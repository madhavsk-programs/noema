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
    assert any(r["signal"] == "likely reason" and r["observed"].startswith("tired") for r in a["reasons"])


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
