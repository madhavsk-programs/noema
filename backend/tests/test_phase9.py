"""Phase 9: demo mode (stage timers), stage status, scenes, reset, scan fallback."""
from __future__ import annotations

import asyncio
from datetime import datetime, timedelta, timezone

import pytest
from conftest import detection, register

from noema_backend import medicines
from noema_backend.config import get_settings
from noema_backend.db import get_database
from noema_backend.ingest import Fanout
from noema_backend.timing import scaled


@pytest.fixture
def demo_on(monkeypatch):
    monkeypatch.setenv("NOEMA_DEMO_MODE", "true")
    get_settings.cache_clear()
    yield
    monkeypatch.delenv("NOEMA_DEMO_MODE")
    get_settings.cache_clear()


def alerts(client, f):
    end = (datetime.now(timezone.utc) + timedelta(hours=1)).isoformat()  # include alerts stamped by a simulated later tick
    return client.get(f"/v1/babies/{f['baby_id']}/alerts", headers=f["parent"]["h"], params={"end": end}).json()


def test_demo_tools_are_off_by_default(client, family):
    q = {"baby_id": family["baby_id"]}
    assert client.get("/v1/demo/scenes").status_code == 404
    assert client.post("/v1/demo/scene/zone", headers=family["parent"]["h"], params=q).status_code == 404
    assert scaled(timedelta(minutes=30)) == timedelta(minutes=30)


def test_stage_timers(demo_on):
    assert scaled(timedelta(minutes=30)) == timedelta(minutes=2)
    assert scaled(timedelta(minutes=1)) == timedelta(seconds=10)  # never below 10 s


def test_scenes_status_and_reset(client, family, demo_on):
    h, q = family["parent"]["h"], {"baby_id": family["baby_id"]}
    st = client.get("/v1/demo/status", headers=h, params=q).json()
    assert st["demo_mode"] and st["devices"][0]["room"] == "Nursery" and "services" in st
    assert {s["name"] for s in client.get("/v1/demo/scenes").json()} >= {"cry", "zone", "face_covered", "dose", "all_clear"}
    r = client.post("/v1/demo/scene/zone", headers=h, params=q)
    assert r.status_code == 200 and r.json()["sent"] == 1
    z = [a for a in alerts(client, family) if a["category"] == "safety:zone_enter"]
    assert z and z[0]["status"] == "open"
    client.post("/v1/demo/scene/all_clear", headers=h, params=q)
    assert [a for a in alerts(client, family) if a["alert_id"] == z[0]["alert_id"]][0]["status"] == "resolved"
    client.post("/v1/demo/scene/face_covered", headers=h, params=q)
    assert [a for a in alerts(client, family) if a["category"] == "safety:face_covered"][0]["severity"] == "emergency"
    reset = client.post("/v1/demo/reset", headers=h, params=q).json()
    assert reset["resolved"] >= 1 and client.get("/v1/demo/status", headers=h, params=q).json()["open_alerts"] == 0
    nanny = register(client, "Sunita")
    client.post(f"/v1/babies/{family['baby_id']}/members", headers=h, json={"email": nanny["email"], "role": "caregiver"})
    assert client.post("/v1/demo/scene/zone", headers=nanny["h"], params=q).status_code == 403


def test_cooldown_is_short_on_stage(client, family, demo_on):
    zone = {"kind": "zone", "zone_id": "z1", "zone_name": "Bed edge", "zone_kind": "danger", "transition": "enter", "confidence": 0.9}
    earlier = (datetime.now(timezone.utc) - timedelta(seconds=15)).isoformat()
    client.post("/v1/device/envelopes", headers=family["dh"], json=[detection(family, zone, ts=earlier)])
    client.post("/v1/device/envelopes", headers=family["dh"], json=[detection(family, zone)])
    assert len([a for a in alerts(client, family) if a["category"] == "safety:zone_enter"]) == 2


def test_dose_scene_reminds_then_missed_after_two_minutes(client, family, demo_on):
    h, q = family["parent"]["h"], {"baby_id": family["baby_id"]}
    nanny = register(client, "Sunita")
    client.post(f"/v1/babies/{family['baby_id']}/members", headers=h, json={"email": nanny["email"], "role": "caregiver"})
    client.post("/v1/me/push-tokens", headers=nanny["h"], json={"token": "tok-sunita-0001"})
    due = datetime.now() - timedelta(minutes=1)
    if due.date() != datetime.now().date():
        pytest.skip("too close to midnight")
    r = client.post("/v1/demo/scene/dose", headers=h, params=q).json()
    assert r["reminders_sent"] >= 1
    sent = [m for m in client.app.state.notifier.sent if m.data.get("kind") == "dose"]
    assert sent[-1].tokens == ["tok-sunita-0001"] and "Zinc syrup" in sent[-1].title
    st = client.app.state

    async def tick(at):
        async with get_database().sessionmaker() as s:
            await medicines.tick(s, Fanout(st.hub, st.notifier), at)
    asyncio.run(tick(datetime.now(timezone.utc) + timedelta(minutes=2)))
    assert [a for a in alerts(client, family) if a["category"] == "medicine:missed"]


def test_scan_uses_the_saved_sample_on_stage(client, family, demo_on):
    r = client.post(f"/v1/babies/{family['baby_id']}/prescriptions/scan", headers=family["parent"]["h"],
                    files={"file": ("rx.jpg", b"\xff\xd8\xff rx", "image/jpeg")})
    assert r.status_code == 201, r.text
    out = r.json()
    assert len(out["medicines"]) == 3 and "saved reading" in out["notes"][0]


def test_home_summary(client, family):
    h = family["parent"]["h"]
    r = client.get(f"/v1/babies/{family['baby_id']}/home", headers=h)
    assert r.status_code == 200, r.text
    j = r.json()
    assert j["name"] == "Aarav" and {x["key"] for x in j["rings"]} == {"sleep", "feeds", "diapers", "meds"}
    assert j["state"]["state"] == "unknown" and "learning" in j["headline"]
    hi = client.get(f"/v1/babies/{family['baby_id']}/home", headers=h, params={"lang": "hi"}).json()
    assert "NOEMA" in hi["headline"] and "सीख" in hi["headline"]
