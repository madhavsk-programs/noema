"""The AI tab: Gemini answers and ElevenLabs speech, checked against saved responses (no keys or network needed)."""
from __future__ import annotations

import json

import httpx
import pytest

from noema_backend.config import get_settings

GEMINI_REPLY = {"candidates": [{"content": {"role": "model", "parts": [{"text": "Aarav's feeds look normal for him today."}]}}]}
MP3 = b"ID3\x04fake-mp3-bytes"
WAV = b"RIFF\x00\x00\x00\x00WAVEfmt " + b"\x00" * 20 + b"data\xff\xff\xff\xff" + b"\x10\x00" * 4800  # 0.2 s


@pytest.fixture
def services(monkeypatch, tmp_path):
    """Gemini and ElevenLabs switched on, with every outside call answered by a saved response."""
    monkeypatch.setenv("NOEMA_GEMINI_API_KEY", "test-gemini-key")
    monkeypatch.setenv("NOEMA_ELEVENLABS_API_KEY", "test-eleven-key")
    get_settings.cache_clear()
    monkeypatch.setattr("noema_backend.voice.voice_dir", lambda: tmp_path / "voice")
    calls: list[httpx.Request] = []
    replies = {"gemini": GEMINI_REPLY}

    def handler(request: httpx.Request) -> httpx.Response:
        calls.append(request)
        if request.url.host == "generativelanguage.googleapis.com":
            return httpx.Response(200, json=replies["gemini"])
        if request.url.host == "api.elevenlabs.io":
            return httpx.Response(200, content=MP3, headers={"content-type": "audio/mpeg"})
        return httpx.Response(404)

    real = httpx.AsyncClient

    class Recorded(real):
        def __init__(self, *a, **kw):
            kw["transport"] = httpx.MockTransport(handler)
            super().__init__(*a, **kw)

    monkeypatch.setattr(httpx, "AsyncClient", Recorded)
    yield calls, replies
    get_settings.cache_clear()


def test_status_says_which_services_are_on(client, family, services):
    st = client.get("/v1/voice/status", headers=family["parent"]["h"]).json()
    assert st["gemini"] and st["elevenlabs"] and st["gemini_model"]


def test_ai_tab_question_is_answered_by_gemini_from_the_records(client, family, services):
    calls, _ = services
    r = client.post(f"/v1/babies/{family['baby_id']}/ask", headers=family["parent"]["h"],
                    json={"question": "How are his feeds today?", "lang": "en", "assistant": True}).json()
    assert r["source"] == "gemini" and r["answer"] == "Aarav's feeds look normal for him today."
    sent = calls[-1]
    assert sent.headers["x-goog-api-key"] == "test-gemini-key"
    body = json.loads(sent.content)
    assert "Aarav" in json.dumps(body)  # the baby's facts go with the question


def test_gemini_text_that_invents_numbers_is_replaced_by_the_template(client, family, services):
    _, replies = services
    replies["gemini"] = {"candidates": [{"content": {"parts": [{"text": "Aarav drank 940 ml and slept 19 hours."}]}}]}
    r = client.post(f"/v1/babies/{family['baby_id']}/ask", headers=family["parent"]["h"],
                    json={"question": "How are his feeds today?", "lang": "en", "assistant": True}).json()
    assert r["source"] == "template" and "940" not in r["answer"]


def test_without_the_ai_tab_known_questions_stay_on_templates(client, family, services):
    calls, _ = services
    r = client.post(f"/v1/babies/{family['baby_id']}/ask", headers=family["parent"]["h"],
                    json={"question": "When was the last feed?", "lang": "en"}).json()
    assert r["source"] == "template" and not calls


def test_elevenlabs_reads_answers_aloud_and_caches_them(client, family, services):
    calls, _ = services
    h = family["parent"]["h"]
    r = client.post("/v1/voice/speak", headers=h, json={"text": "Aarav's feeds look normal for him today."})
    assert r.status_code == 200 and r.content == MP3 and r.headers["content-type"] == "audio/mpeg"
    assert calls[-1].headers["xi-api-key"] == "test-eleven-key"
    again = client.post("/v1/voice/speak", headers=h, json={"text": "Aarav's feeds look normal for him today."})
    assert again.content == MP3 and len(calls) == 1  # second time from the cache


@pytest.fixture
def pocket(monkeypatch, tmp_path):
    """The open-source Kyutai Pocket TTS server (no ElevenLabs key), answered by saved responses."""
    monkeypatch.setenv("NOEMA_TTS_URL", "https://tts.test")
    get_settings.cache_clear()
    monkeypatch.setattr("noema_backend.voice.voice_dir", lambda: tmp_path / "voice")
    calls: list[httpx.Request] = []
    state = {"cloning": True}

    def handler(request: httpx.Request) -> httpx.Response:
        calls.append(request)
        path = request.url.path
        if path == "/health":
            return httpx.Response(200, json={"status": "healthy", "voice_cloning_enabled": state["cloning"]})
        if path == "/voices":
            if not state["cloning"]:
                return httpx.Response(503, json={"detail": "voice cloning needs HF_TOKEN"})
            return httpx.Response(201, json={"name": "noema_abc", "type": "custom"})
        if path == "/tts":
            if json.loads(request.content).get("format") == "wav":
                return httpx.Response(200, content=WAV, headers={"content-type": "audio/wav"})
            return httpx.Response(200, content=MP3, headers={"content-type": "audio/mpeg"})
        return httpx.Response(404)

    real = httpx.AsyncClient

    class Recorded(real):
        def __init__(self, *a, **kw):
            kw["transport"] = httpx.MockTransport(handler)
            super().__init__(*a, **kw)

    monkeypatch.setattr(httpx, "AsyncClient", Recorded)
    yield calls, state
    get_settings.cache_clear()


def test_pocket_tts_voice_studio_and_lullaby(client, family, pocket):
    calls, _ = pocket
    b, h = family["baby_id"], family["parent"]["h"]
    st = client.get("/v1/voice/status", headers=h).json()
    assert st["voice_engine"] == "pocket_tts" and st["natural_voice"] and st["voice_cloning"] and not st["elevenlabs"]
    rec = {"file": ("me.m4a", b"\x00\x00\x00 ftypM4A 30 seconds", "audio/mp4")}
    assert client.post(f"/v1/babies/{b}/voice/recordings", headers=h, files=rec).status_code == 400  # no consent
    r = client.post(f"/v1/babies/{b}/voice/recordings", headers=h, files=rec,
                    data={"consent": "true", "speaker": "Priya"}).json()
    assert r["voice_cloned"] and r["engine"] == "pocket_tts" and r["speaker"] == "Priya"
    lul = client.post(f"/v1/babies/{b}/voice/lullaby", headers=h, json={"song": "twinkle"}).json()
    assert lul["kind"] == "soothe" and lul["title"].startswith("Twinkle")
    sent = json.loads(calls[-1].content)
    assert calls[-1].url.path == "/tts" and sent["voice"] == "noema_abc" and "little star" in sent["text"] and sent["format"] == "wav"
    song = client.get(f"/v1/device/voice/{lul['id']}", headers=family["dh"]).content  # the nursery can play it
    assert song[:4] == b"RIFF" and len(song) > 24_000 * 2 * 3  # voice over the music box (lead-in and tail)
    # Hindi text: the English-only voice says so, and the app reads it with the phone's voice instead
    assert client.post("/v1/voice/speak", headers=h, json={"text": "सो जाओ"}).status_code == 503


def test_pocket_tts_without_cloning_still_saves_the_recording(client, family, pocket):
    _, state = pocket
    state["cloning"] = False
    b, h = family["baby_id"], family["parent"]["h"]
    r = client.post(f"/v1/babies/{b}/voice/recordings", headers=h, data={"consent": "true"},
                    files={"file": ("me.m4a", b"\x00\x00\x00 ftypM4A", "audio/mp4")}).json()
    assert not r["voice_cloned"] and r["why_not"] == "cloning_off"
    assert client.post(f"/v1/babies/{b}/voice/lullaby", headers=h, json={"song": "hush"}).status_code == 409
    assert client.get("/v1/device/voice/latest", headers=family["dh"]).status_code == 200  # the recording itself plays
