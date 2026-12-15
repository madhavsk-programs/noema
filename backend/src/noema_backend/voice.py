"""Voice: natural speech, the parent's own voice for soothing, and translated voice notes.

* `/voice/speak`: text -> speech (ElevenLabs, multilingual). The app falls back to the phone's
  own text-to-speech when this isn't set up (503).
* The parent's voice: a parent records a short soothing clip in the app. The room phone can
  play that recording as it is (no service needed). With ElevenLabs, the recording also
  creates a cloned voice, so NOEMA can say new soothing words in that voice, in any language.
* Voice notes between parents and caregivers: recorded in one language, transcribed and
  translated (Gemini) and spoken (ElevenLabs) in the listener's language. Without those
  services the note still arrives as the original recording.
"""

from __future__ import annotations

import base64
import hashlib
import json
import logging
import uuid
from datetime import datetime, timedelta, timezone
from pathlib import Path

import httpx
from fastapi import APIRouter, Depends, File, Form, HTTPException, UploadFile, status
from fastapi.responses import FileResponse, Response
from pydantic import BaseModel, Field
from sqlalchemy import or_, select
from sqlalchemy.ext.asyncio import AsyncSession

from . import models as m
from .config import get_settings
from .deps import Access, baby_access, current_device, current_user, get_fanout, get_session
from .ingest import Fanout, to_utc
from .reasoning import lang_of, notify_people, writer
from .roles import Perm

router = APIRouter(prefix="/v1", tags=["voice"])
log = logging.getLogger(__name__)

AUDIO_TYPES = {"audio/mp4": ".m4a", "audio/m4a": ".m4a", "audio/x-m4a": ".m4a", "audio/aac": ".aac", "audio/mpeg": ".mp3",
               "audio/ogg": ".ogg", "audio/wav": ".wav", "audio/x-wav": ".wav", "audio/webm": ".webm", "audio/3gpp": ".3gp"}
ELEVEN = "https://api.elevenlabs.io/v1"

# Our own soothing words (no song lyrics), spoken in the parent's cloned voice.
SOOTHE_TEXT = {
    "en": "Shh, shh, it's okay, my love. I'm right here. Close your eyes, little one. You're safe and warm. "
          "Shh, shh. Sleep now, sleep now.",
    "hi": "श्श्श, श्श्श, सब ठीक है, मेरे बच्चे। मैं यहीं हूँ। आँखें बंद करो, मेरे लाल। तुम सुरक्षित हो। श्श्श, अब सो जाओ, सो जाओ।",
    "ta": "ஷ்ஷ், ஷ்ஷ், எல்லாம் சரி கண்ணே. நான் இங்கேயே இருக்கிறேன். கண்ணை மூடு செல்லமே. நீ பாதுகாப்பாக இருக்கிறாய். தூங்கு, தூங்கு.",
}


def voice_dir() -> Path:
    return Path(get_settings().data_dir) / "voice"


def _save(baby_id: uuid.UUID, data: bytes, content_type: str, **kw) -> m.VoiceAsset:
    ext = AUDIO_TYPES.get(content_type, ".bin")
    a = m.VoiceAsset(id=uuid.uuid4(), baby_id=baby_id, content_type=content_type, size_bytes=len(data), path="", **kw)
    folder = voice_dir() / str(baby_id)
    folder.mkdir(parents=True, exist_ok=True)
    p = folder / f"{a.id}{ext}"
    p.write_bytes(data)
    a.path = str(p)
    return a


async def _read_audio(file: UploadFile) -> tuple[bytes, str]:
    ct = (file.content_type or "").split(";")[0].strip()
    if ct not in AUDIO_TYPES:
        raise HTTPException(status.HTTP_415_UNSUPPORTED_MEDIA_TYPE, f"audio type {ct or '?'} not supported")
    data = await file.read()
    if len(data) > 20 * 1024 * 1024:
        raise HTTPException(status.HTTP_413_REQUEST_ENTITY_TOO_LARGE, "recording is over 20 MB")
    return data, ct


# ------------------------------------------------------------------ ElevenLabs


async def tts(text: str, voice_id: str | None = None) -> bytes:
    """Speech for `text` (mp3), cached on disk. Raises 503 when ElevenLabs isn't set up."""
    s = get_settings()
    if not s.elevenlabs_api_key:
        raise HTTPException(status.HTTP_503_SERVICE_UNAVAILABLE, "natural voice isn't set up (no ElevenLabs key)")
    vid = voice_id or s.elevenlabs_voice_id
    key = hashlib.sha256(f"{vid}|{s.elevenlabs_model}|{text}".encode()).hexdigest()[:32]
    cache = voice_dir() / "cache" / f"{key}.mp3"
    if cache.exists():
        return cache.read_bytes()
    async with httpx.AsyncClient(timeout=30) as c:
        r = await c.post(f"{ELEVEN}/text-to-speech/{vid}", params={"output_format": "mp3_44100_128"},
                         headers={"xi-api-key": s.elevenlabs_api_key},
                         json={"text": text, "model_id": s.elevenlabs_model,
                               "voice_settings": {"stability": 0.6, "similarity_boost": 0.8}})
    if r.status_code != 200:
        log.warning("elevenlabs tts %s: %s", r.status_code, r.text[:300])
        raise HTTPException(status.HTTP_502_BAD_GATEWAY, f"voice service failed ({r.status_code})")
    cache.parent.mkdir(parents=True, exist_ok=True)
    cache.write_bytes(r.content)
    return r.content


async def clone_voice(name: str, samples: list[tuple[bytes, str]]) -> str | None:
    s = get_settings()
    if not s.elevenlabs_api_key:
        return None
    files = [("files", (f"sample{i}{AUDIO_TYPES.get(ct, '.m4a')}", data, ct)) for i, (data, ct) in enumerate(samples)]
    async with httpx.AsyncClient(timeout=60) as c:
        r = await c.post(f"{ELEVEN}/voices/add", headers={"xi-api-key": s.elevenlabs_api_key},
                         data={"name": name, "description": "NOEMA parent voice for soothing"}, files=files)
    if r.status_code != 200:
        log.warning("elevenlabs clone %s: %s", r.status_code, r.text[:300])
        return None
    return r.json().get("voice_id")


class SpeakIn(BaseModel):
    text: str = Field(min_length=1, max_length=2000)
    baby_id: uuid.UUID | None = None
    parent_voice: bool = False


@router.post("/voice/speak")
async def speak(body: SpeakIn, user: m.User = Depends(current_user), session: AsyncSession = Depends(get_session)):
    vid = None
    if body.parent_voice and body.baby_id:
        vid = await _parent_voice_id(session, body.baby_id)
    return Response(await tts(body.text, vid), media_type="audio/mpeg")


@router.get("/voice/status")
async def voice_status(user: m.User = Depends(current_user)):
    s = get_settings()
    return {"natural_voice": bool(s.elevenlabs_api_key), "translation": bool(s.gemini_api_key),
            "reasoner": bool(s.reasoner_url),
            # For the app's AI tab: which outside services are switched on.
            "gemini": bool(s.gemini_api_key), "gemini_model": s.gemini_model if s.gemini_api_key else None,
            "elevenlabs": bool(s.elevenlabs_api_key)}


async def _parent_voice_id(session: AsyncSession, baby_id: uuid.UUID, prefer: uuid.UUID | None = None) -> str | None:
    rows = (await session.execute(select(m.Membership.user_id, m.Membership.prefs).where(
        m.Membership.baby_id == baby_id, m.Membership.role == "parent"))).all()
    rows.sort(key=lambda r: r[0] != prefer)
    return next(((p or {}).get("voice_id") for _, p in rows if (p or {}).get("voice_id")), None)


# ------------------------------------------------------------------ the parent's voice


def _asset_out(a: m.VoiceAsset, names: dict) -> dict:
    return {"id": str(a.id), "kind": a.kind, "title": a.title, "text": a.text, "lang": a.lang, "size_bytes": a.size_bytes,
            "by": names.get(a.created_by), "created_at": to_utc(a.created_at).isoformat()}


@router.post("/babies/{baby_id}/voice/recordings", status_code=201)
async def add_recording(title: str = Form("Soothing"), clone: bool = Form(True), file: UploadFile = File(...),
                        access: Access = Depends(baby_access), session: AsyncSession = Depends(get_session)):
    """A parent's own soothing recording. Played as is by the room phone; also used to clone the voice."""
    access.require(Perm.send_commands)
    data, ct = await _read_audio(file)
    a = _save(access.baby_id, data, ct, kind="recording", title=title[:200], created_by=access.user.id)
    session.add(a)
    cloned = False
    if clone and access.role == "parent":
        vid = await clone_voice(f"NOEMA {access.user.name}", [(data, ct)])
        if vid:
            mem = (await session.execute(select(m.Membership).where(
                m.Membership.user_id == access.user.id, m.Membership.baby_id == access.baby_id))).scalar_one()
            mem.prefs = {**(mem.prefs or {}), "voice_id": vid}
            cloned = True
    await session.commit()
    return {**_asset_out(a, {access.user.id: access.user.name}), "voice_cloned": cloned}


class SootheIn(BaseModel):
    text: str | None = Field(default=None, max_length=600)
    lang: str | None = None


@router.post("/babies/{baby_id}/voice/soothe", status_code=201)
async def make_soothe(body: SootheIn, access: Access = Depends(baby_access), session: AsyncSession = Depends(get_session)):
    """Soothing words in the parent's cloned voice (ElevenLabs)."""
    access.require(Perm.send_commands)
    vid = await _parent_voice_id(session, access.baby_id, access.user.id)
    if vid is None:
        raise HTTPException(status.HTTP_409_CONFLICT, "record your voice first (and ElevenLabs must be set up)")
    lang = lang_of(body.lang or access.user.language)
    text = (body.text or SOOTHE_TEXT[lang]).strip()
    audio = await tts(text, vid)
    a = _save(access.baby_id, audio, "audio/mpeg", kind="soothe", title=text[:60], text=text, lang=lang, created_by=access.user.id)
    session.add(a)
    await session.commit()
    return _asset_out(a, {access.user.id: access.user.name})


@router.get("/babies/{baby_id}/voice/assets")
async def list_assets(access: Access = Depends(baby_access), session: AsyncSession = Depends(get_session)):
    access.require(Perm.send_commands)
    rows = (await session.execute(select(m.VoiceAsset).where(
        m.VoiceAsset.baby_id == access.baby_id, m.VoiceAsset.kind.in_(("recording", "soothe")))
        .order_by(m.VoiceAsset.created_at.desc()))).scalars().all()
    names = {u.id: u.name for u in (await session.execute(select(m.User))).scalars()}
    return [_asset_out(a, names) for a in rows]


async def _asset(session: AsyncSession, baby_id: uuid.UUID, asset_id: uuid.UUID) -> m.VoiceAsset:
    a = await session.get(m.VoiceAsset, asset_id)
    if a is None or a.baby_id != baby_id or not Path(a.path).exists():
        raise HTTPException(status.HTTP_404_NOT_FOUND, "audio not found")
    return a


@router.get("/babies/{baby_id}/voice/assets/{asset_id}/file")
async def asset_file(asset_id: uuid.UUID, access: Access = Depends(baby_access), session: AsyncSession = Depends(get_session)):
    a = await _asset(session, access.baby_id, asset_id)
    if a.kind.startswith("note"):
        note = (await session.execute(select(m.VoiceNote).where(m.VoiceNote.baby_id == access.baby_id))).scalars().all()
        if not any(_can_hear(access, n) and (n.audio_id == a.id or a.id in _translated_ids(n)) for n in note):
            raise HTTPException(status.HTTP_404_NOT_FOUND, "audio not found")
    return FileResponse(a.path, media_type=a.content_type)


@router.delete("/babies/{baby_id}/voice/assets/{asset_id}", status_code=204)
async def delete_asset(asset_id: uuid.UUID, access: Access = Depends(baby_access), session: AsyncSession = Depends(get_session)):
    access.require(Perm.send_commands)
    a = await _asset(session, access.baby_id, asset_id)
    if a.created_by != access.user.id and access.role != "parent":  # a nanny can't delete a parent's recording
        raise HTTPException(status.HTTP_403_FORBIDDEN, "only parents can delete someone else's recording")
    Path(a.path).unlink(missing_ok=True)
    await session.delete(a)
    await session.commit()


@router.get("/device/voice/{which}")
async def device_voice(which: str, device: m.Device = Depends(current_device), session: AsyncSession = Depends(get_session)):
    """The room phone fetches the parent's voice: an asset id, or `latest`."""
    if which == "latest":
        a = (await session.execute(select(m.VoiceAsset).where(
            m.VoiceAsset.baby_id == device.baby_id, m.VoiceAsset.kind.in_(("soothe", "recording")))
            .order_by(m.VoiceAsset.created_at.desc()).limit(1))).scalar_one_or_none()
        if a is None or not Path(a.path).exists():
            raise HTTPException(status.HTTP_404_NOT_FOUND, "no parent voice yet")
    else:
        try:
            a = await _asset(session, device.baby_id, uuid.UUID(which))
        except ValueError as e:
            raise HTTPException(status.HTTP_404_NOT_FOUND, "audio not found") from e
        if a.kind not in ("soothe", "recording"):
            raise HTTPException(status.HTTP_404_NOT_FOUND, "audio not found")
    return FileResponse(a.path, media_type=a.content_type)


# ------------------------------------------------------------------ voice notes


async def transcribe(audio: bytes, mime: str) -> dict | None:
    """{transcript, language} with Gemini (audio understanding). None when not set up or it fails."""
    s = get_settings()
    if not s.gemini_api_key:
        return None
    body = {"contents": [{"parts": [
        {"text": "Transcribe this short voice message between family members looking after a baby. It may be in English, "
                 "Hindi, Tamil or a mix. Return JSON: {\"transcript\": the words as spoken (in their own script), "
                 "\"language\": one of en, hi, ta, other}."},
        {"inline_data": {"mime_type": mime if mime != "audio/m4a" else "audio/mp4", "data": base64.b64encode(audio).decode()}}]}],
        "generationConfig": {"temperature": 0, "responseMimeType": "application/json"}}
    try:
        async with httpx.AsyncClient(timeout=45) as c:
            r = await c.post(f"https://generativelanguage.googleapis.com/v1beta/models/{s.gemini_model}:generateContent",
                             headers={"x-goog-api-key": s.gemini_api_key}, json=body)
        r.raise_for_status()
        out = json.loads(r.json()["candidates"][0]["content"]["parts"][0]["text"])
        return {"transcript": str(out.get("transcript", "")).strip(), "language": lang_of(out.get("language"))}
    except Exception as e:
        log.info("transcription failed: %s", e)
        return None


def _recipients_role(to: str) -> tuple[str, ...]:
    return {"caregivers": ("caregiver",), "parents": ("parent",)}.get(to, ("parent", "grandparent", "caregiver"))


def _can_hear(access: Access, n: m.VoiceNote) -> bool:
    return n.sender_id == access.user.id or access.role in _recipients_role(n.to)


def _translated_ids(n: m.VoiceNote) -> set[uuid.UUID]:
    return {uuid.UUID(t["audio_id"]) for t in (n.translations or {}).values() if t.get("audio_id")}


async def _note_out(n: m.VoiceNote, lang: str, names: dict, me: uuid.UUID) -> dict:
    t = (n.translations or {}).get(lang) or {}
    return {"id": str(n.id), "from": names.get(n.sender_id), "mine": n.sender_id == me, "to": n.to,
            "created_at": to_utc(n.created_at).isoformat(), "spoken_lang": n.spoken_lang, "transcript": n.transcript,
            "text": t.get("text") or n.transcript, "audio_id": str(n.audio_id),
            "translated_audio_id": t.get("audio_id"), "lang": lang if t else n.spoken_lang}


@router.post("/babies/{baby_id}/voice-notes", status_code=201)
async def send_voice_note(to: str = Form("family"), file: UploadFile = File(...), access: Access = Depends(baby_access),
                          session: AsyncSession = Depends(get_session), fan: Fanout = Depends(get_fanout)):
    access.require(Perm.write_care_logs)
    if to not in ("caregivers", "parents", "family"):
        raise HTTPException(status.HTTP_422_UNPROCESSABLE_ENTITY, "to must be caregivers, parents or family")
    data, ct = await _read_audio(file)
    original = _save(access.baby_id, data, ct, kind="note", created_by=access.user.id)
    session.add(original)
    note = m.VoiceNote(id=uuid.uuid4(), baby_id=access.baby_id, sender_id=access.user.id, to=to, audio_id=original.id,
                       translations={})
    heard = await transcribe(data, ct)
    if heard:
        note.transcript, note.spoken_lang = heard["transcript"], heard["language"]
        original.text, original.lang = heard["transcript"], heard["language"]
    listeners = (await session.execute(
        select(m.User.id, m.User.language).join(m.Membership, m.Membership.user_id == m.User.id).where(
            m.Membership.baby_id == access.baby_id, m.Membership.role.in_(_recipients_role(to)), m.User.id != access.user.id)
    )).all()
    translations: dict[str, dict] = {}
    for lang in sorted({lang_of(lg) for _, lg in listeners}):
        if not note.transcript or lang == note.spoken_lang:
            continue
        text = await writer().translate(note.transcript, lang)
        if not text:
            continue
        entry = {"text": text}
        try:
            audio = await tts(text)
            a = _save(access.baby_id, audio, "audio/mpeg", kind="note_translated", text=text, lang=lang, created_by=access.user.id)
            session.add(a)
            entry["audio_id"] = str(a.id)
        except HTTPException:
            pass  # no ElevenLabs: the text translation is still shown and read by the phone
        translations[lang] = entry
    note.translations = translations
    session.add(note)
    await session.commit()
    sender = access.user.name.split(" (")[0]
    by_lang: dict[str, list[uuid.UUID]] = {}
    for uid, lg in listeners:
        by_lang.setdefault(lang_of(lg), []).append(uid)
    for lang, uids in by_lang.items():
        text = (translations.get(lang) or {}).get("text") or note.transcript
        await notify_people(session, fan.notifier, access.baby_id, uids, "voice_note",
                            {"kind": "voice_note", "note_id": str(note.id), "baby_id": str(access.baby_id)},
                            sender=sender, text=text)
    names = {access.user.id: access.user.name}
    return await _note_out(note, lang_of(access.user.language), names, access.user.id)


@router.get("/babies/{baby_id}/voice-notes")
async def list_voice_notes(lang: str | None = None, access: Access = Depends(baby_access), session: AsyncSession = Depends(get_session)):
    access.require(Perm.view_care_logs)
    since = datetime.now(timezone.utc) - timedelta(days=7)
    rows = (await session.execute(select(m.VoiceNote).where(
        m.VoiceNote.baby_id == access.baby_id, m.VoiceNote.created_at >= since,
        or_(m.VoiceNote.sender_id == access.user.id, m.VoiceNote.to.in_(_to_for_role(access.role))))
        .order_by(m.VoiceNote.created_at.desc()))).scalars().all()
    names = {u.id: u.name for u in (await session.execute(select(m.User))).scalars()}
    me_lang = lang_of(lang or access.user.language)
    return [await _note_out(n, me_lang, names, access.user.id) for n in rows]


def _to_for_role(role: str) -> tuple[str, ...]:
    return {"caregiver": ("caregivers", "family"), "parent": ("parents", "family")}.get(role, ("family",))
