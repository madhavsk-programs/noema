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


# ------------------------------------------------------------------ voice engines: ElevenLabs and Kyutai Pocket TTS
#
# Speech (answers, stories, soothing, lullabies in a stock voice): ElevenLabs when a key is set (multilingual),
# else the open-source Kyutai Pocket TTS server (English only). Copying a family member's voice from a 30-second
# recording: ElevenLabs if the plan allows instant voice cloning (the free plan does not), else Pocket TTS.
# Generated audio is cached on disk, so the same words never cost ElevenLabs credits twice.

POCKET_ENGLISH_ONLY = "the open-source voice speaks English only"


def voice_engine() -> str | None:
    """The engine for ordinary speech."""
    s = get_settings()
    return "elevenlabs" if s.elevenlabs_api_key else "pocket_tts" if s.tts_url else None


def _pocket_headers() -> dict:
    k = get_settings().tts_api_key
    return {"Authorization": f"Bearer {k}"} if k else {}


def _non_latin(text: str) -> bool:
    return any("\u0900" <= ch <= "\u0d7f" for ch in text)  # Devanagari to Malayalam: Hindi, Tamil, ...


_cache: dict[str, tuple[float, dict]] = {}


async def _cached_get(key: str, url: str, headers: dict, ttl: float) -> dict:
    now = datetime.now(timezone.utc).timestamp()
    hit = _cache.get(key)
    if hit and now - hit[0] < ttl:
        return hit[1]
    try:
        async with httpx.AsyncClient(timeout=8) as c:
            r = await c.get(url, headers=headers)
        d = r.json() if r.status_code == 200 else {}
    except Exception as e:
        log.info("%s: %s", key, e)
        d = {}
    _cache[key] = (now, d)
    return d


async def pocket_health() -> dict:
    """The Pocket TTS server's /health (cached for a minute): voice_cloning_enabled, model_language, ..."""
    s = get_settings()
    return await _cached_get("pocket", s.tts_url.rstrip("/") + "/health", _pocket_headers(), 60) if s.tts_url else {}


async def eleven_plan() -> dict:
    """The ElevenLabs subscription (cached for 5 minutes): tier, characters used and allowed, cloning allowed."""
    s = get_settings()
    if not s.elevenlabs_api_key:
        return {}
    return await _cached_get("eleven", f"{ELEVEN}/user/subscription", {"xi-api-key": s.elevenlabs_api_key}, 300)


async def clone_engine() -> str | None:
    s = get_settings()
    if s.elevenlabs_api_key and (await eleven_plan()).get("can_use_instant_voice_cloning"):
        return "elevenlabs"
    if s.tts_url:
        return "pocket_tts"
    return None


async def _pocket_tts(text: str, voice: str) -> httpx.Response:
    s = get_settings()
    async with httpx.AsyncClient(timeout=60) as c:
        return await c.post(s.tts_url.rstrip("/") + "/tts", headers=_pocket_headers(),
                            json={"text": text, "voice": voice, "format": "mp3"})


async def tts(text: str, voice_id: str | None = None, engine: str | None = None) -> bytes:
    """Speech for `text` (mp3), cached on disk. `engine` comes with a recorded voice (whoever made it); without
    one, ordinary speech uses ElevenLabs, or Pocket TTS. 503 when no engine can say it (the app then uses the
    phone's own voice), e.g. Hindi on the English-only open-source voice."""
    s = get_settings()
    engine = engine or voice_engine()
    if engine is None:
        raise HTTPException(status.HTTP_503_SERVICE_UNAVAILABLE, "natural voice isn't set up (no voice engine)")
    if engine == "pocket_tts" and _non_latin(text):
        raise HTTPException(status.HTTP_503_SERVICE_UNAVAILABLE, POCKET_ENGLISH_ONLY)
    vid = voice_id or (s.elevenlabs_voice_id if engine == "elevenlabs" else s.tts_voice)
    model = s.elevenlabs_model if engine == "elevenlabs" else "pocket-tts"
    key = hashlib.sha256(f"{engine}|{vid}|{model}|{text}".encode()).hexdigest()[:32]
    cache = voice_dir() / "cache" / f"{key}.mp3"
    if cache.exists():
        return cache.read_bytes()
    if engine == "elevenlabs":
        async with httpx.AsyncClient(timeout=60) as c:
            r = await c.post(f"{ELEVEN}/text-to-speech/{vid}", params={"output_format": "mp3_44100_128"},
                             headers={"xi-api-key": s.elevenlabs_api_key},
                             json={"text": text, "model_id": s.elevenlabs_model,
                                   "voice_settings": {"stability": 0.6, "similarity_boost": 0.8}})
        if r.status_code != 200 and voice_id is None and s.tts_url and not _non_latin(text):
            log.warning("elevenlabs tts %s (credits used up?): using the open-source voice", r.status_code)
            r = await _pocket_tts(text, s.tts_voice)
    else:
        r = await _pocket_tts(text, vid)
    if r.status_code != 200:
        log.warning("%s tts %s: %s", engine, r.status_code, r.text[:300])
        raise HTTPException(status.HTTP_502_BAD_GATEWAY, f"voice service failed ({r.status_code})")
    cache.parent.mkdir(parents=True, exist_ok=True)
    cache.write_bytes(r.content)
    return r.content


async def clone_voice(name: str, samples: list[tuple[bytes, str]]) -> tuple[str | None, str | None]:
    """A voice made from the recording: (voice id, None), or (None, why not). The engine is clone_engine()."""
    s = get_settings()
    engine = await clone_engine()
    if engine is None:
        return None, "no_engine"
    if engine == "elevenlabs":
        files = [("files", (f"sample{i}{AUDIO_TYPES.get(ct, '.m4a')}", data, ct)) for i, (data, ct) in enumerate(samples)]
        async with httpx.AsyncClient(timeout=60) as c:
            r = await c.post(f"{ELEVEN}/voices/add", headers={"xi-api-key": s.elevenlabs_api_key},
                             data={"name": name, "description": "NOEMA parent voice for soothing"}, files=files)
        if r.status_code != 200:
            log.warning("elevenlabs clone %s: %s", r.status_code, r.text[:300])
            return None, "failed"
        return r.json().get("voice_id"), None
    data, ct = samples[0]
    vid = "noema_" + hashlib.sha256(name.encode()).hexdigest()[:10]
    async with httpx.AsyncClient(timeout=120) as c:
        r = await c.post(s.tts_url.rstrip("/") + "/voices", headers=_pocket_headers(),
                         data={"name": vid, "description": f"NOEMA: {name}", "overwrite": "true"},
                         files={"file": (f"sample{AUDIO_TYPES.get(ct, '.m4a')}", data, ct)})
    if r.status_code == 503:
        return None, "cloning_off"  # the server needs Kyutai's voice-cloning weights (HF_TOKEN)
    if r.status_code not in (200, 201):
        log.warning("pocket clone %s: %s", r.status_code, r.text[:300])
        return None, "failed"
    return (r.json() or {}).get("name", vid), None


class SpeakIn(BaseModel):
    text: str = Field(min_length=1, max_length=2000)
    baby_id: uuid.UUID | None = None
    parent_voice: bool = False


@router.post("/voice/speak")
async def speak(body: SpeakIn, user: m.User = Depends(current_user), session: AsyncSession = Depends(get_session)):
    v = await _parent_voice(session, body.baby_id) if body.parent_voice and body.baby_id else None
    return Response(await (tts(body.text, v[1], v[0]) if v else tts(body.text)), media_type="audio/mpeg")


@router.get("/voice/status")
async def voice_status(user: m.User = Depends(current_user)):
    s = get_settings()
    plan = await eleven_plan()
    ce = await clone_engine()
    cloning = ce == "elevenlabs" or (ce == "pocket_tts" and bool((await pocket_health()).get("voice_cloning_enabled")))
    left = (plan.get("character_limit", 0) - plan.get("character_count", 0)) if plan else None
    return {"natural_voice": voice_engine() is not None, "translation": bool(s.gemini_api_key),
            "reasoner": bool(s.reasoner_url),
            # For the app's AI tab: which outside services are switched on.
            "gemini": bool(s.gemini_api_key), "gemini_model": s.gemini_model if s.gemini_api_key else None,
            "elevenlabs": bool(s.elevenlabs_api_key), "elevenlabs_tier": plan.get("tier"), "elevenlabs_chars_left": left,
            "pocket_tts": bool(s.tts_url), "voice_engine": voice_engine(), "clone_engine": ce, "voice_cloning": cloning}


VOICE_KEYS = {"elevenlabs": "voice_id", "pocket_tts": "pocket_voice"}


async def _parent_voice(session: AsyncSession, baby_id: uuid.UUID, prefer: uuid.UUID | None = None) -> tuple[str, str] | None:
    """The family's recorded voice: (engine, voice id), the asker's own first, then a parent's, then anyone's."""
    rows = (await session.execute(select(m.Membership.user_id, m.Membership.prefs, m.Membership.role).where(
        m.Membership.baby_id == baby_id))).all()
    rows.sort(key=lambda r: (r[0] != prefer, r[2] != "parent"))
    usable = [e for e in ("elevenlabs", "pocket_tts") if (e == "elevenlabs" and get_settings().elevenlabs_api_key)
              or (e == "pocket_tts" and get_settings().tts_url)] or list(VOICE_KEYS)
    for _, p, _ in rows:
        for e in usable:
            if (p or {}).get(VOICE_KEYS[e]):
                return e, p[VOICE_KEYS[e]]
    return None


async def _parent_voice_id(session: AsyncSession, baby_id: uuid.UUID, prefer: uuid.UUID | None = None) -> str | None:
    v = await _parent_voice(session, baby_id, prefer)
    return v[1] if v else None


# ------------------------------------------------------------------ the parent's voice


def _asset_out(a: m.VoiceAsset, names: dict) -> dict:
    return {"id": str(a.id), "kind": a.kind, "title": a.title, "text": a.text, "lang": a.lang, "size_bytes": a.size_bytes,
            "by": names.get(a.created_by), "created_at": to_utc(a.created_at).isoformat()}


@router.post("/babies/{baby_id}/voice/recordings", status_code=201)
async def add_recording(title: str = Form("Soothing"), clone: bool = Form(True), consent: bool = Form(False),
                        speaker: str | None = Form(None), file: UploadFile = File(...),
                        access: Access = Depends(baby_access), session: AsyncSession = Depends(get_session)):
    """A family member's own soothing recording (about 30 s, read from a script). The room phone can play it as is;
    with the speaker's consent it also becomes a voice NOEMA can speak new words in (lullabies, soothing)."""
    access.require(Perm.send_commands)
    if clone and not consent:
        raise HTTPException(status.HTTP_400_BAD_REQUEST, "the speaker must agree before their voice is copied")
    data, ct = await _read_audio(file)
    who = (speaker or access.user.name).strip()[:80]
    a = _save(access.baby_id, data, ct, kind="recording", title=(title or who)[:200], created_by=access.user.id)
    session.add(a)
    cloned, why = False, None
    if clone:
        vid, why = await clone_voice(f"NOEMA {who} {access.baby_id}", [(data, ct)])
        if vid:
            mem = (await session.execute(select(m.Membership).where(
                m.Membership.user_id == access.user.id, m.Membership.baby_id == access.baby_id))).scalar_one()
            mem.prefs = {**(mem.prefs or {}), VOICE_KEYS.get(await clone_engine(), "voice_id"): vid, "voice_speaker": who}
            cloned = True
    await session.commit()
    return {**_asset_out(a, {access.user.id: access.user.name}), "voice_cloned": cloned, "why_not": why,
            "engine": await clone_engine(), "speaker": who}


class SootheIn(BaseModel):
    text: str | None = Field(default=None, max_length=600)
    lang: str | None = None


@router.post("/babies/{baby_id}/voice/soothe", status_code=201)
async def make_soothe(body: SootheIn, access: Access = Depends(baby_access), session: AsyncSession = Depends(get_session)):
    """Soothing words in the family's recorded voice (ElevenLabs, or the open-source Pocket TTS)."""
    access.require(Perm.send_commands)
    v = await _parent_voice(session, access.baby_id, access.user.id)
    if v is None:
        raise HTTPException(status.HTTP_409_CONFLICT, "record your voice first (and a voice engine must be set up)")
    lang = "en" if v[0] == "pocket_tts" else lang_of(body.lang or access.user.language)  # open-source voice: English
    text = (body.text or SOOTHE_TEXT[lang]).strip()
    audio = await tts(text, v[1], v[0])
    a = _save(access.baby_id, audio, "audio/mpeg", kind="soothe", title=text[:60], text=text, lang=lang, created_by=access.user.id)
    session.add(a)
    await session.commit()
    return _asset_out(a, {access.user.id: access.user.name})


# Traditional, public-domain lullabies (Jane Taylor's "The Star", 1806; "Hush, Little Baby"; "Rock-a-bye Baby"),
# and our own goodnight words. The open-source voice reads them softly; it cannot sing.
LULLABIES = {
    "twinkle": ("Twinkle, Twinkle, Little Star",
                "Twinkle, twinkle, little star, how I wonder what you are. Up above the world so high, like a diamond in the sky. "
                "Twinkle, twinkle, little star, how I wonder what you are."),
    "hush": ("Hush, Little Baby",
             "Hush, little baby, don't say a word, Mama's going to buy you a mockingbird. And if that mockingbird won't sing, "
             "Mama's going to buy you a diamond ring."),
    "rockabye": ("Rock-a-bye Baby",
                 "Rock-a-bye, baby, on the treetop. When the wind blows, the cradle will rock. Shh, shh, sleep now, little one."),
    "goodnight": ("Goodnight, {name}",
                  "Goodnight, {name}. The day is done and the stars are out. I love you so much. "
                  "Close your eyes, take a deep breath, and sleep tight. I'll see you in the morning."),
}


async def sing(text: str, song: str, voice: tuple[str, str] | None) -> bytes:
    """A lullaby as a WAV: sung softly by ElevenLabs v3 (singing directions), or read in the family's copied voice by
    Pocket TTS (it cannot sing), over a music-box tune. Cached, so the same lullaby never costs credits twice."""
    from .lullaby import mix_wav, pcm16_from_wav

    s = get_settings()
    engine, vid = voice if voice else (voice_engine(), None)
    if engine is None:
        raise HTTPException(status.HTTP_503_SERVICE_UNAVAILABLE, "natural voice isn't set up (no voice engine)")
    key = hashlib.sha256(f"sing|{engine}|{vid}|{song}|{text}".encode()).hexdigest()[:32]
    cache = voice_dir() / "cache" / f"{key}.wav"
    if cache.exists():
        return cache.read_bytes()
    async with httpx.AsyncClient(timeout=120) as c:
        if engine == "elevenlabs":
            sung = "[sings softly] " + text.replace(". ", ". [sings softly] ") + " [humming]"
            r = await c.post(f"{ELEVEN}/text-to-speech/{vid or s.elevenlabs_voice_id}", params={"output_format": "pcm_24000"},
                             headers={"xi-api-key": s.elevenlabs_api_key}, json={"text": sung, "model_id": "eleven_v3"})
            pcm = r.content
        else:
            r = await c.post(s.tts_url.rstrip("/") + "/tts", headers=_pocket_headers(),
                             json={"text": text, "voice": vid or s.tts_voice, "format": "wav"})
            pcm = pcm16_from_wav(r.content)
    if r.status_code != 200:
        log.warning("%s sing %s: %s", engine, r.status_code, r.text[:300])
        raise HTTPException(status.HTTP_502_BAD_GATEWAY, f"voice service failed ({r.status_code})")
    wav = mix_wav(pcm, song)
    cache.parent.mkdir(parents=True, exist_ok=True)
    cache.write_bytes(wav)
    return wav


class LullabyIn(BaseModel):
    song: str = Field(pattern="^(twinkle|hush|rockabye|goodnight)$")
    voice: str = Field(default="family", pattern="^(family|noema)$")  # the recorded family voice, or NOEMA's own voice


@router.get("/babies/{baby_id}/voice/family")
async def family_voice(access: Access = Depends(baby_access), session: AsyncSession = Depends(get_session)):
    """Whose copied voice lullabies would use (the asker's own first), or null: the app labels the button with it."""
    access.require(Perm.send_commands)
    rows = (await session.execute(select(m.Membership.user_id, m.Membership.prefs, m.Membership.role, m.User.name)
                                  .join(m.User, m.User.id == m.Membership.user_id).where(m.Membership.baby_id == access.baby_id))).all()
    rows.sort(key=lambda r: (r[0] != access.user.id, r[2] != "parent"))
    v = await _parent_voice(session, access.baby_id, access.user.id)
    if v is None:
        return {"voice": None}
    who = next(((p or {}).get("voice_speaker") or name.split(" (")[0] for _, p, _, name in rows
                if (p or {}).get(VOICE_KEYS[v[0]]) == v[1]), None)
    return {"voice": {"engine": v[0], "speaker": who}}


@router.get("/voice/lullabies")
async def lullabies(user: m.User = Depends(current_user)):
    return [{"id": k, "title": t} for k, (t, _) in LULLABIES.items()]


@router.post("/babies/{baby_id}/voice/lullaby", status_code=201)
async def make_lullaby(body: LullabyIn, access: Access = Depends(baby_access), session: AsyncSession = Depends(get_session)):
    """A lullaby read softly in the family's recorded voice (or NOEMA's own ElevenLabs voice); the room phone can
    play it ("Play in nursery")."""
    access.require(Perm.send_commands)
    v = await _parent_voice(session, access.baby_id, access.user.id) if body.voice == "family" else None
    if body.voice == "family" and v is None:
        raise HTTPException(status.HTTP_409_CONFLICT, "record a voice first (30 seconds, in Voice studio)")
    baby = await session.get(m.Baby, access.baby_id)
    title, text = (x.format(name=baby.name) for x in LULLABIES[body.song])
    if v is None:
        title += " · NOEMA voice"
    # The same lullaby in the same voice is made once: tapping again plays the one already saved.
    same = (await session.execute(select(m.VoiceAsset).where(
        m.VoiceAsset.baby_id == access.baby_id, m.VoiceAsset.kind == "soothe", m.VoiceAsset.title == title,
        m.VoiceAsset.content_type == "audio/wav"))).scalars().first()
    if same is not None and Path(same.path).exists():
        names = {u.id: u.name for u in (await session.execute(select(m.User))).scalars()}
        return _asset_out(same, names)
    audio = await sing(text, body.song, v)
    a = _save(access.baby_id, audio, "audio/wav", kind="soothe", title=title, text=text, lang="en", created_by=access.user.id)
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
