from __future__ import annotations

from datetime import date, datetime, timezone
from uuid import uuid4

import pytest
from fastapi.testclient import TestClient

from noema_backend.config import Settings
from noema_backend.db import Database, set_database
from noema_backend.main import create_app
from noema_backend.notify import LogNotifier


@pytest.fixture(autouse=True)
def _no_real_services(monkeypatch):
    """Tests never call ElevenLabs, Gemini, Pocket TTS or a Reasoner, whatever .env holds (tests that need one
    set a fake key and answer with saved responses)."""
    from noema_backend.config import get_settings

    for k in ("NOEMA_ELEVENLABS_API_KEY", "NOEMA_GEMINI_API_KEY", "NOEMA_TTS_URL", "NOEMA_REASONER_URL"):
        monkeypatch.setenv(k, "")
    monkeypatch.setattr("noema_backend.voice._cache", {})
    get_settings.cache_clear()
    yield
    get_settings.cache_clear()


@pytest.fixture(autouse=True)
def _photos_in_tmp(tmp_path, monkeypatch):
    """Family photos and audio from tests go to the test's temp folder, not data/."""
    monkeypatch.setattr("noema_backend.health.photos_dir", lambda: tmp_path / "photos")
    monkeypatch.setattr("noema_backend.voice.voice_dir", lambda: tmp_path / "voice")


@pytest.fixture
def client(tmp_path):
    set_database(Database(Settings(database_url=f"sqlite+aiosqlite:///{(tmp_path / 't.db').as_posix()}")))
    app = create_app()
    app.state.notifier = LogNotifier()  # never send real pushes from tests, even if .env has FCM set
    with TestClient(app) as c:
        yield c
    set_database(None)


def register(client, name: str) -> dict:
    r = client.post("/v1/auth/register", json={"name": name, "email": f"{name.lower()}@test.local",
                                              "password": "test-password-1"})
    assert r.status_code == 201, r.text
    body = r.json()
    return {"token": body["token"], "id": body["user_id"], "email": f"{name.lower()}@test.local",
            "h": {"Authorization": f"Bearer {body['token']}"}}


@pytest.fixture
def family(client):
    """A parent with a baby and one paired room phone."""
    parent = register(client, "Priya")
    baby = client.post("/v1/babies", headers=parent["h"],
                       json={"name": "Aarav", "date_of_birth": str(date(2026, 5, 10))}).json()
    code = client.post(f"/v1/babies/{baby['id']}/pairing-codes", headers=parent["h"]).json()["code"]
    dev = client.post("/v1/devices/pair", json={"code": code, "name": "Old Redmi", "room": "Nursery"}).json()
    return {"parent": parent, "baby_id": baby["id"], "device_id": dev["device_id"],
            "device_token": dev["device_token"], "dh": {"Authorization": f"Bearer {dev['device_token']}"}}


def now() -> str:
    return datetime.now(timezone.utc).isoformat()


def detection(f, payload: dict, **kw) -> dict:
    return {"type": "detection", "id": str(kw.get("id", uuid4())), "baby_id": f["baby_id"],
            "device_id": f["device_id"], "source": "room", "ts": kw.get("ts", now()), "payload": payload}


def reading(f, window_start: str, **over) -> dict:
    p = {"window_start": window_start, "cry_seconds": 10, "movement": 0.4, "sleep_state": "awake",
         "baby_in_view": 1.0, "adult_present": 0.5, "quality": {"video": 0.9, "audio": 0.9}}
    p.update(over)
    return {"type": "reading", "id": str(uuid4()), "baby_id": f["baby_id"], "device_id": f["device_id"],
            "source": "room", "ts": now(), "payload": p}
