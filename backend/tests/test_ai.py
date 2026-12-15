"""The AI tab: Gemini answers and ElevenLabs speech, checked against saved responses (no keys or network needed)."""
from __future__ import annotations

import json

import httpx
import pytest

from noema_backend.config import get_settings

GEMINI_REPLY = {"candidates": [{"content": {"role": "model", "parts": [{"text": "Aarav's feeds look normal for him today."}]}}]}
MP3 = b"ID3\x04fake-mp3-bytes"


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
