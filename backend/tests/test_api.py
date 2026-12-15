from __future__ import annotations

from datetime import datetime, timedelta, timezone
from uuid import uuid4

from conftest import detection, now, reading, register

from noema_backend import engine
from noema_contract.models import (
    Alert,
    AlertEnvelope,
    Confidence,
    ConfidenceLevel,
    Severity,
    Source,
)


def test_health(client):
    r = client.get("/healthz")
    assert r.json()["ok"] is True and r.json()["contract"] == "1.0"


def test_login_and_me(client):
    register(client, "Rohan")
    bad = client.post("/v1/auth/login", json={"email": "rohan@test.local", "password": "nope-nope-nope"})
    assert bad.status_code == 401
    tok = client.post("/v1/auth/login", json={"email": "rohan@test.local", "password": "test-password-1"}).json()["token"]
    assert client.get("/v1/me", headers={"Authorization": f"Bearer {tok}"}).json()["name"] == "Rohan"


def test_pairing_code_is_single_use(client, family):
    p = family["parent"]
    code = client.post(f"/v1/babies/{family['baby_id']}/pairing-codes", headers=p["h"]).json()["code"]
    assert client.post("/v1/devices/pair", json={"code": code}).status_code == 201
    assert client.post("/v1/devices/pair", json={"code": code}).status_code == 400


def test_device_sends_and_parent_reads(client, family):
    ws = (datetime.now(timezone.utc) - timedelta(minutes=2)).replace(second=0, microsecond=0).isoformat()
    cry = detection(family, {"kind": "cry", "phase": "start", "confidence": 0.9, "intensity": 0.7})
    hb = {"type": "heartbeat", "id": str(uuid4()), "baby_id": family["baby_id"], "device_id": family["device_id"],
          "source": "room", "ts": now(), "payload": {"battery_pct": 81, "charging": True}}
    batch = [reading(family, ws, cry_seconds=30), cry, hb]

    r = client.post("/v1/device/envelopes", headers=family["dh"], json=batch)
    assert r.json() == {"accepted": 3, "duplicates": 0}
    # resending (offline buffer flush) is safe
    r = client.post("/v1/device/envelopes", headers=family["dh"], json=batch[:2])
    assert r.json() == {"accepted": 0, "duplicates": 2}

    h, b = family["parent"]["h"], family["baby_id"]
    assert len(client.get(f"/v1/babies/{b}/readings", headers=h).json()) == 1
    tl = client.get(f"/v1/babies/{b}/timeline", headers=h).json()
    assert [i["kind"] for i in tl if i["type"] == "detection"] == ["cry"]
    assert [i["kind"] for i in tl if i["type"] == "alert"] == ["crying:cry_started"]
    devs = client.get(f"/v1/babies/{b}/devices", headers=h).json()
    assert devs[0]["last_heartbeat"]["battery_pct"] == 81


def test_device_cannot_send_for_another_baby(client, family):
    other = detection(family, {"kind": "cough", "confidence": 0.8})
    other["baby_id"] = str(uuid4())
    assert client.post("/v1/device/envelopes", headers=family["dh"], json=[other]).status_code == 403


def test_roles(client, family):
    p, b = family["parent"], family["baby_id"]
    nanny = register(client, "Sunita")
    r = client.post(f"/v1/babies/{b}/members", headers=p["h"], json={"email": nanny["email"], "role": "caregiver"})
    assert r.status_code == 201

    log = {"type": "care_log", "id": str(uuid4()), "baby_id": b, "source": "family", "ts": now(),
           "payload": {"kind": "feed", "occurred_at": now(), "method": "bottle", "amount_ml": 150}}
    assert client.post(f"/v1/babies/{b}/envelopes", headers=nanny["h"], json=log).json()["accepted"] == 1
    logs = client.get(f"/v1/babies/{b}/care-logs", headers=nanny["h"]).json()
    assert logs[0]["payload"]["logged_by"] == nanny["id"]  # set by the server, not the client

    assert client.get(f"/v1/babies/{b}/readings", headers=nanny["h"]).status_code == 403
    cmd = {"type": "command", "id": str(uuid4()), "baby_id": b, "source": "family", "ts": now(),
           "payload": {"action": "night_light", "on": True}}
    # the nanny may Talk / Soothe and see live (the home tablet); history stays with the family (test_media)
    assert client.post(f"/v1/babies/{b}/envelopes", headers=nanny["h"], json=cmd).status_code == 200
    assert client.post(f"/v1/babies/{b}/envelopes", headers=p["h"], json=cmd).json() == {"delivered_to_devices": 0}

    stranger = register(client, "Stranger")
    assert client.get(f"/v1/babies/{b}", headers=stranger["h"]).status_code == 404


def test_live_websockets(client, family):
    b = family["baby_id"]
    with client.websocket_connect(f"/ws/device?token={family['device_token']}") as dev, \
         client.websocket_connect(f"/ws/app?token={family['parent']['token']}&baby_id={b}") as app:
        hello = app.receive_json()["hello"]
        assert hello["role"] == "parent" and hello["devices_online"] == [family["device_id"]]

        # room phone -> parent, live
        cry = detection(family, {"kind": "cry", "phase": "start", "confidence": 0.9})
        dev.send_json(cry)
        assert dev.receive_json() == {"ack": [cry["id"]], "duplicates": []}
        got = app.receive_json()
        assert got["type"] == "detection" and got["payload"]["kind"] == "cry"
        alert = app.receive_json()  # the engine's "started crying" alert follows
        assert alert["type"] == "alert" and alert["payload"]["title"] == "Aarav started crying"

        # parent -> room phone: draw a danger zone
        cmd = {"type": "command", "id": str(uuid4()), "baby_id": b, "source": "family", "ts": now(),
               "payload": {"action": "set_zones", "zones": [{"zone_id": "z1", "name": "Bed edge", "kind": "danger",
                           "polygon": [{"x": 0.1, "y": 0.1}, {"x": 0.5, "y": 0.1}, {"x": 0.5, "y": 0.5}]}]}}
        app.send_json(cmd)
        assert dev.receive_json()["payload"]["action"] == "set_zones"
        assert app.receive_json()["ok"] == {"delivered_to_devices": 1}

        # bad message gets an error, connection stays open
        dev.send_text('{"type": "nope"}')
        assert "error" in dev.receive_json()

    devs = client.get(f"/v1/babies/{b}/devices", headers=family["parent"]["h"]).json()
    assert devs[0]["zones"][0]["name"] == "Bed edge"


def test_bad_device_token_is_refused(client):
    import pytest
    from starlette.websockets import WebSocketDisconnect

    with pytest.raises(WebSocketDisconnect):
        with client.websocket_connect("/ws/device?token=dev_wrong") as ws:
            ws.receive_json()


def test_engine_alert_is_stored_pushed_and_acknowledged(client, family, monkeypatch):
    """Uses a stand-in engine so this test only checks storage, push and acknowledgement."""
    async def fake_engine(session, env):
        if env.type == "detection" and env.payload.kind == "cry":
            return [AlertEnvelope(baby_id=env.baby_id, source=Source.engine, ts=env.ts, payload=Alert(
                severity=Severity.urgent, category="crying", title="Aarav is crying",
                message="Crying for 3 minutes.", confidence=Confidence(level=ConfidenceLevel.high, score=0.9),
                source_event_ids=[env.id]))]
        return []

    monkeypatch.setattr(engine, "on_envelope", fake_engine)
    p, b = family["parent"], family["baby_id"]
    client.post("/v1/me/push-tokens", headers=p["h"], json={"token": "fcm-test-token-123"})
    client.post("/v1/device/envelopes", headers=family["dh"],
                json=[detection(family, {"kind": "cry", "phase": "start", "confidence": 0.95})])

    alerts = client.get(f"/v1/babies/{b}/alerts", headers=p["h"]).json()
    assert len(alerts) == 1 and alerts[0]["status"] == "open"
    pushed = client.app.state.notifier.sent
    assert pushed[-1].tokens == ["fcm-test-token-123"] and pushed[-1].urgent

    ack = {"type": "alert_update", "id": str(uuid4()), "baby_id": b, "source": "family", "ts": now(),
           "payload": {"alert_id": alerts[0]["alert_id"], "action": "with_baby"}}
    assert client.post(f"/v1/babies/{b}/envelopes", headers=p["h"], json=ack).json()["accepted"] == 1
    assert client.get(f"/v1/babies/{b}/alerts", headers=p["h"]).json()[0]["status"] == "acknowledged"


def test_live_video_signaling_is_relayed(client, family):
    b, d = family["baby_id"], family["device_id"]
    assert client.get("/v1/rtc-config", headers=family["parent"]["h"]).json()["ice_servers"][0]["urls"]
    with client.websocket_connect(f"/ws/device?token={family['device_token']}") as dev, \
         client.websocket_connect(f"/ws/app?token={family['parent']['token']}&baby_id={b}") as app:
        app.receive_json()  # hello
        offer = {"type": "signal", "id": str(uuid4()), "baby_id": b, "device_id": d, "source": "family",
                 "ts": now(), "payload": {"session_id": "live-1", "kind": "offer", "sdp": "v=0..."}}
        app.send_json(offer)
        assert dev.receive_json()["payload"]["kind"] == "offer"
        assert app.receive_json()["ok"] == {"delivered_to_devices": 1}

        answer = {"type": "signal", "id": str(uuid4()), "baby_id": b, "device_id": d, "source": "room",
                  "ts": now(), "payload": {"session_id": "live-1", "kind": "answer", "sdp": "v=0..."}}
        dev.send_json(answer)
        assert dev.receive_json()["ack"] == [answer["id"]]
        got = app.receive_json()
        assert got["type"] == "signal" and got["payload"]["kind"] == "answer"

    # signals are relayed, never stored
    assert client.get(f"/v1/babies/{b}/timeline", headers=family["parent"]["h"]).json() == []
