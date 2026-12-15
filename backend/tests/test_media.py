from __future__ import annotations

import asyncio
import json
from datetime import datetime, timedelta, timezone
from uuid import uuid4

from conftest import detection, now, register

JPEG = b"\xff\xd8\xff\xe0" + b"0" * 2000 + b"\xff\xd9"
MP4 = b"\x00\x00\x00\x18ftypmp42" + b"1" * 50_000


def upload(client, f, kind, data, ctype, **meta):
    m = {"clip_id": str(uuid4()), "kind": kind, "start": now(), "duration_s": 60 if ctype == "video/mp4" else 0, **meta}
    r = client.post("/v1/device/clips", headers=f["dh"], data={"meta": json.dumps(m)},
                    files={"file": ("x", data, ctype)})
    return m["clip_id"], r


def test_snapshot_is_stored_linked_to_alert_and_served(client, family, tmp_path, monkeypatch):
    monkeypatch.setattr("noema_backend.routers.media.clips_dir", lambda: tmp_path / "clips")
    b, h = family["baby_id"], family["parent"]["h"]
    zone = detection(family, {"kind": "zone", "zone_id": "z", "zone_name": "Bed edge", "zone_kind": "danger",
                              "transition": "enter", "confidence": 0.9})
    client.post("/v1/device/envelopes", headers=family["dh"], json=[zone])

    clip_id, r = upload(client, family, "snapshot", JPEG, "image/jpeg", event_id=zone["id"])
    assert r.status_code == 201, r.text
    alert = client.get(f"/v1/babies/{b}/alerts", headers=h).json()[0]
    assert alert["snapshot_id"] == clip_id

    clips = client.get(f"/v1/babies/{b}/clips", headers=h).json()
    assert clips[0]["kind"] == "snapshot"
    got = client.get(clips[0]["url"], headers=h)
    assert got.status_code == 200 and got.content == JPEG and got.headers["content-type"] == "image/jpeg"

    stranger = register(client, "Nosy")
    assert client.get(clips[0]["url"], headers=stranger["h"]).status_code == 404


def test_privacy_settings_gate_uploads(client, family, tmp_path, monkeypatch):
    monkeypatch.setattr("noema_backend.routers.media.clips_dir", lambda: tmp_path / "clips")
    b, h = family["baby_id"], family["parent"]["h"]
    s = client.get(f"/v1/babies/{b}/settings", headers=h).json()
    assert (s["snapshots"], s["event_clips"], s["rewind_hours"], s["alone_minutes"]) == (True, False, 4, 5)
    _, r = upload(client, family, "event", MP4, "video/mp4")
    assert r.status_code == 403  # event clips are off by default

    with client.websocket_connect(f"/ws/device?token={family['device_token']}") as dev:
        r = client.put(f"/v1/babies/{b}/settings", headers=h, json={"snapshots": False, "event_clips": True, "rewind_hours": 3})
        assert r.json()["delivered_to_devices"] == 1
        sent = dev.receive_json()["payload"]
        assert sent["action"] == "set_settings" and sent["settings"]["rewind_hours"] == 3 and not sent["settings"]["snapshots"]
    assert client.get("/v1/device/me", headers=family["dh"]).json()["settings"]["rewind_hours"] == 3
    assert upload(client, family, "event", MP4, "video/mp4")[1].status_code == 201
    assert upload(client, family, "snapshot", JPEG, "image/jpeg")[1].status_code == 403
    assert upload(client, family, "rewind", b"text", "text/plain")[1].status_code == 415

    nanny = register(client, "Sunita")
    client.post(f"/v1/babies/{b}/members", headers=h, json={"email": nanny["email"], "role": "caregiver"})
    assert client.put(f"/v1/babies/{b}/settings", headers=nanny["h"], json={"snapshots": True}).status_code == 403


def test_rewind_request_and_clip_announcement(client, family, tmp_path, monkeypatch):
    monkeypatch.setattr("noema_backend.routers.media.clips_dir", lambda: tmp_path / "clips")
    b = family["baby_id"]
    dadi = register(client, "Dadi")
    client.post(f"/v1/babies/{b}/members", headers=family["parent"]["h"], json={"email": dadi["email"], "role": "grandparent"})
    start = datetime.now(timezone.utc) - timedelta(minutes=30)
    req = {"type": "command", "id": str(uuid4()), "baby_id": b, "source": "family", "ts": now(),
           "payload": {"action": "rewind_request", "request_id": "rw-1", "start": start.isoformat(),
                       "end": (start + timedelta(minutes=2)).isoformat()}}
    with client.websocket_connect(f"/ws/device?token={family['device_token']}") as dev, \
         client.websocket_connect(f"/ws/app?token={dadi['token']}&baby_id={b}") as app:
        app.receive_json()  # hello
        app.send_json(req)  # grandparents may rewind (it's viewing), though they can't send other commands
        assert dev.receive_json()["payload"]["request_id"] == "rw-1"
        assert app.receive_json()["ok"] == {"delivered_to_devices": 1}

        clip_id, r = upload(client, family, "rewind", MP4, "video/mp4", request_id="rw-1", start=start.isoformat())
        assert r.status_code == 201
        ann = app.receive_json()
        assert ann["type"] == "clip" and ann["payload"]["clip_id"] == clip_id and ann["payload"]["request_id"] == "rw-1"

    clips = client.get(f"/v1/babies/{b}/clips", headers=dadi["h"], params={"request_id": "rw-1"}).json()
    assert len(clips) == 1 and client.get(clips[0]["url"], headers=dadi["h"]).content == MP4

    privacy = client.get(f"/v1/babies/{b}/privacy", headers=family["parent"]["h"]).json()
    assert privacy["uploads"]["rewind"]["count"] == 1


def test_retention_deletes_old_uploads(client, family, tmp_path, monkeypatch):
    monkeypatch.setattr("noema_backend.routers.media.clips_dir", lambda: tmp_path / "clips")
    from noema_backend.routers.media import delete_expired

    clip_id, _ = upload(client, family, "rewind", MP4, "video/mp4")
    files = list((tmp_path / "clips").rglob("*.mp4"))
    assert len(files) == 1
    removed = asyncio.run(delete_expired(now=datetime.now(timezone.utc) + timedelta(hours=25)))
    assert removed == 1 and not files[0].exists()
    assert client.get(f"/v1/babies/{family['baby_id']}/clips", headers=family["parent"]["h"]).json() == []


def test_room_condition_alert(client, family):
    client.post("/v1/device/envelopes", headers=family["dh"], json=[detection(family, {
        "kind": "room_condition", "what": "too_noisy", "value": 63, "unit": "dB", "confidence": 0.9})])
    a = client.get(f"/v1/babies/{family['baby_id']}/alerts", headers=family["parent"]["h"]).json()[0]
    assert a["title"] == "Aarav's room is noisy" and "63 dB" in a["message"] and a["severity"] == "watch"


def test_nanny_sees_live_and_soothes_but_not_history(client, family, tmp_path, monkeypatch):
    """The home tablet is the nanny's baby control panel: live picture and Talk / Soothe, but no Rewind or memories."""
    monkeypatch.setattr("noema_backend.routers.media.clips_dir", lambda: tmp_path / "clips")
    b = family["baby_id"]
    nanny = register(client, "Sunita")
    client.post(f"/v1/babies/{b}/members", headers=family["parent"]["h"], json={"email": nanny["email"], "role": "caregiver"})
    def cmd(payload):
        return {"type": "command", "id": str(uuid4()), "baby_id": b, "source": "family", "ts": now(), "payload": payload}
    start = datetime.now(timezone.utc) - timedelta(minutes=30)
    with client.websocket_connect(f"/ws/device?token={family['device_token']}") as dev, \
         client.websocket_connect(f"/ws/app?token={nanny['token']}&baby_id={b}") as app:
        app.receive_json()  # hello
        app.send_json(cmd({"action": "snapshot"}))
        assert dev.receive_json()["payload"]["action"] == "snapshot"
        assert app.receive_json()["ok"] == {"delivered_to_devices": 1}
        app.send_json(cmd({"action": "rewind_request", "request_id": "rw-n", "start": start.isoformat(),
                           "end": (start + timedelta(minutes=2)).isoformat()}))
        assert "error" in app.receive_json()
        snap_id, _ = upload(client, family, "snapshot", b"\xff\xd8jpeg", "image/jpeg")
        assert app.receive_json()["payload"]["clip_id"] == snap_id  # the live hero refreshes
    rewind_id, _ = upload(client, family, "rewind", MP4, "video/mp4", request_id="rw-p", start=start.isoformat())
    kinds = {c["kind"] for c in client.get(f"/v1/babies/{b}/clips", headers=nanny["h"]).json()}
    assert "snapshot" in kinds and "rewind" not in kinds
    assert client.get(f"/v1/babies/{b}/clips/{rewind_id}/file", headers=nanny["h"]).status_code == 404
    assert client.get(f"/v1/babies/{b}/devices", headers=nanny["h"]).status_code == 200
