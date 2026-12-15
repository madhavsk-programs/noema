"""Stage tools for live demos (only with NOEMA_DEMO_MODE=true).

* `/v1/demo/status`: is everything ready? Room phones (last heartbeat), services (push,
  Gemini, ElevenLabs, Reasoner), who has a push token, the addresses phones can use.
* `/v1/demo/scene/{name}`: the fallback when a phone or camera misbehaves on stage. Sends the
  same events the room phone would send (as the nursery phone), so the rest of the story -
  alerts, escalation, pushes, the apps, the doctor's view - runs exactly as it would.
* `/v1/demo/reset`: closes open alerts and stops sounds, so the next run starts clean.
"""

from __future__ import annotations

import socket
import uuid
from datetime import datetime, timedelta, timezone

from fastapi import APIRouter, Depends, HTTPException, Request, status
from sqlalchemy import func, select
from sqlalchemy.ext.asyncio import AsyncSession

from noema_contract.models import (
    AlertUpdate,
    AlertUpdateEnvelope,
    CareLogEnvelope,
    CommandEnvelope,
    DetectionEnvelope,
    ReadingEnvelope,
    Source,
    StopSound,
    TemperatureLog,
)

from . import models as m
from .baseline import tz
from .config import get_settings
from .deps import Access, baby_access, get_fanout, get_session
from .ingest import Fanout, forward_command, ingest, to_utc
from .roles import Perm
from .timing import demo

router = APIRouter(prefix="/v1/demo", tags=["demo stage"])


def _require_demo() -> None:
    if not demo():
        raise HTTPException(status.HTTP_404_NOT_FOUND, "demo mode is off (set NOEMA_DEMO_MODE=true)")


def lan_addresses() -> list[str]:
    ips = set()
    try:
        with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as s:
            s.connect(("10.255.255.255", 1))  # no packet is sent; picks the main network
            ips.add(s.getsockname()[0])
    except OSError:
        pass
    try:
        for info in socket.getaddrinfo(socket.gethostname(), None, socket.AF_INET):
            ips.add(info[4][0])
    except OSError:
        pass
    return sorted(ip for ip in ips if not ip.startswith("127."))


# ------------------------------------------------------------------ status


@router.get("/status")
async def stage_status(request: Request, access: Access = Depends(baby_access),
                       session: AsyncSession = Depends(get_session)):
    _require_demo()
    s = get_settings()
    now = datetime.now(timezone.utc)
    devices = []
    online = set(request.app.state.hub.online_devices(access.baby_id))
    for d in (await session.execute(select(m.Device).where(m.Device.baby_id == access.baby_id))).scalars():
        last = (await session.execute(select(func.max(m.Reading.ts)).where(m.Reading.device_id == d.id))).scalar_one()
        seen = max([to_utc(x) for x in (last, d.last_seen_at) if x], default=None)
        hb = d.last_heartbeat or {}
        devices.append({"name": d.name, "room": d.room, "connected": d.id in online,
                        "last_seen": seen.isoformat() if seen else None,
                        "seconds_ago": int((now - seen).total_seconds()) if seen else None,
                        "battery_pct": hb.get("battery_pct"), "camera_ok": hb.get("camera_ok"), "mic_ok": hb.get("mic_ok"),
                        "video_source": hb.get("video_source")})
    people = (await session.execute(select(m.User.name, m.Membership.role, func.count(m.PushToken.token)).join(
        m.Membership, m.Membership.user_id == m.User.id).outerjoin(m.PushToken, m.PushToken.user_id == m.User.id).where(
        m.Membership.baby_id == access.baby_id).group_by(m.User.id, m.User.name, m.Membership.role))).all()
    open_alerts = (await session.execute(select(func.count()).select_from(m.Alert).where(
        m.Alert.baby_id == access.baby_id, m.Alert.status.in_(("open", "escalated"))))).scalar_one()
    baby = await session.get(m.Baby, access.baby_id)
    return {
        "demo_mode": True, "baby": baby.name, "settings": baby.settings or {},
        "server_addresses": [f"http://{ip}:8000" for ip in lan_addresses()],
        "devices": devices,
        "services": {"push": bool(s.fcm_credentials), "gemini": bool(s.gemini_api_key),
                     "elevenlabs": bool(s.elevenlabs_api_key), "reasoner": bool(s.reasoner_url)},
        "people": [{"name": n, "role": r, "push_tokens": c} for n, r, c in people],
        "open_alerts": open_alerts, "time": now.astimezone(tz()).isoformat(),
    }


# ------------------------------------------------------------------ scenes

SCENES = {
    "cry": "Crying with no one in the room (3 minutes) - alert, auto-soothe",
    "alone": "Baby awake and alone",
    "zone": "Baby enters the bed-edge danger zone",
    "out_of_cot": "Baby leaves the cot",
    "knife": "A knife near the baby",
    "face_covered": "Face covered while asleep (emergency, escalation)",
    "pain": "Pain-like signs (score 8.3: face, cry, movement)",
    "smoke": "Smoke alarm",
    "stranger": "Unknown adult in the room",
    "camera_blocked": "Camera blocked",
    "fever": "Nanny logs 38.6 °C",
    "dose": "A dose is due now (reminder to the nanny; missed-dose alert if not given)",
    "smile": "Baby smiles (a memory)",
    "all_clear": "Adult back, baby back in the cot and in view, face visible, camera fine",
}


async def _nursery(session: AsyncSession, baby_id: uuid.UUID) -> m.Device:
    devs = (await session.execute(select(m.Device).where(m.Device.baby_id == baby_id))).scalars().all()
    if not devs:
        raise HTTPException(status.HTTP_409_CONFLICT, "pair a room phone first")
    return next((d for d in devs if (d.room or "").lower() == "nursery"), devs[0])


def _det(baby_id, device_id, payload: dict) -> DetectionEnvelope:
    return DetectionEnvelope.model_validate({"baby_id": baby_id, "device_id": device_id, "source": "room",
                                             "ts": datetime.now(timezone.utc), "payload": payload})


def _reading(baby_id, device_id, start: datetime, crying: bool, adult: float) -> ReadingEnvelope:
    return ReadingEnvelope.model_validate({"baby_id": baby_id, "device_id": device_id, "source": "room",
                                           "ts": datetime.now(timezone.utc), "payload": {
        "window_start": start, "cry_seconds": 48.0 if crying else 0.0, "cry_intensity": 0.75 if crying else None,
        "movement": 0.7 if crying else 0.3, "sleep_state": "awake", "baby_in_view": 0.95, "baby_in_cot": 0.9,
        "adult_present": adult, "noise_db": 72.0 if crying else 44.0, "light_lux": 160.0,
        "quality": {"video": 0.9, "audio": 0.95}}})


@router.get("/scenes")
async def scenes():
    _require_demo()
    return [{"name": k, "what": v} for k, v in SCENES.items()]


@router.post("/scene/{name}")
async def run_scene(name: str, access: Access = Depends(baby_access), session: AsyncSession = Depends(get_session),
                    fan: Fanout = Depends(get_fanout)):
    _require_demo()
    access.require(Perm.manage_devices)  # stage tools are for the team (parents), not the nanny
    if name not in SCENES:
        raise HTTPException(status.HTTP_404_NOT_FOUND, f"unknown scene; try one of {', '.join(SCENES)}")
    b = access.baby_id
    dev = await _nursery(session, b)
    d = dev.id
    envs = []
    dets = {
        "alone": {"kind": "presence", "what": "baby_alone", "alone_seconds": 45, "confidence": 0.9},
        "zone": {"kind": "zone", "zone_id": "z-bed-edge", "zone_name": "Bed edge", "zone_kind": "danger",
                 "transition": "enter", "confidence": 0.9},
        "out_of_cot": {"kind": "presence", "what": "out_of_cot", "confidence": 0.88},
        "knife": {"kind": "hazard_object", "label": "knife", "distance": 0.15, "confidence": 0.86},
        "face_covered": {"kind": "body", "what": "face_covered", "confidence": 0.7},
        "pain": {"kind": "body", "what": "pain_signs", "pain_score": 8.3, "signs": {"face": 2, "cry": 2, "activity": 1},
                 "confidence": 0.7},
        "smoke": {"kind": "dangerous_sound", "label": "smoke_alarm", "loudness_db": 88, "confidence": 0.94},
        "stranger": {"kind": "unknown_adult", "best_match_score": 0.31, "confidence": 0.7},
        "camera_blocked": {"kind": "device_health", "what": "camera_blocked", "confidence": 0.99},
        "smile": {"kind": "body", "what": "smile", "confidence": 0.8},
    }
    if name in dets:
        envs.append(_det(b, d, dets[name]))
    elif name == "cry":
        envs.append(_det(b, d, {"kind": "cry", "phase": "start", "confidence": 0.93, "intensity": 0.75}))
        now = datetime.now(timezone.utc).replace(second=0, microsecond=0)
        envs += [_reading(b, d, now - timedelta(minutes=i), True, 0.0) for i in (3, 2, 1)]
    elif name == "all_clear":
        for what in ("adult_returned", "in_cot", "back_in_view"):
            envs.append(_det(b, d, {"kind": "presence", "what": what, "confidence": 0.9}))
        envs.append(_det(b, d, {"kind": "body", "what": "face_visible", "confidence": 0.9}))
        envs.append(_det(b, d, {"kind": "device_health", "what": "camera_ok", "confidence": 0.99}))
        envs.append(_det(b, d, {"kind": "zone", "zone_id": "z-bed-edge", "zone_name": "Bed edge", "zone_kind": "danger",
                                "transition": "exit", "confidence": 0.9}))
        envs.append(_det(b, d, {"kind": "cry", "phase": "end", "confidence": 0.9}))
    elif name == "fever":
        carer = (await session.execute(select(m.Membership.user_id).where(
            m.Membership.baby_id == b, m.Membership.role == "caregiver").limit(1))).scalar_one_or_none()
        t = datetime.now(timezone.utc)
        envs.append(CareLogEnvelope(baby_id=b, source=Source.family, ts=t, payload=TemperatureLog(
            occurred_at=t, logged_by=carer or access.user.id, celsius=38.6, method="armpit")))
    elif name == "dose":
        return await _dose_scene(session, fan, access)
    for e in envs:
        await ingest(session, e, fan)
    return {"scene": name, "sent": len(envs), "pushed_alerts": len(fan.pushed)}


async def _dose_scene(session: AsyncSession, fan: Fanout, access: Access) -> dict:
    """A dose of the demo's zinc syrup, due a minute ago: the nanny is reminded now."""
    from .medicines import MedicineIn, DoseIn, save_medicine, tick

    baby = await session.get(m.Baby, access.baby_id)
    local = datetime.now(timezone.utc).astimezone(tz()) - timedelta(minutes=1)
    await _clear_demo_doses(session, baby.id)  # each run starts with a fresh dose
    med = None
    if med is None:
        med = m.Medicine(id=uuid.uuid4(), baby_id=baby.id, name="Zinc syrup", status="approved", source="demo",
                         approved_by=access.user.id)
        session.add(med)
    med.status = "approved"
    await save_medicine(session, baby, med, MedicineIn(
        name="Zinc syrup", strength="20 mg/5 ml", form="syrup", instructions="After a feed, for 10 days",
        doses=[DoseIn(time_of_day=local.strftime("%H:%M"), amount=5, unit="ml")]))
    await session.commit()
    sent = await tick(session, fan, datetime.now(timezone.utc))
    return {"scene": "dose", "due": local.strftime("%H:%M"), "reminders_sent": sent}


async def _clear_demo_doses(session: AsyncSession, baby_id: uuid.UUID) -> int:
    """Remove the dose scene's medicine and its logs (only medicines the scene created)."""
    meds = (await session.execute(select(m.Medicine).where(m.Medicine.baby_id == baby_id, m.Medicine.source == "demo"))).scalars().all()
    for med in meds:
        logs = (await session.execute(select(m.CareLog).where(m.CareLog.baby_id == baby_id, m.CareLog.kind == "medicine"))).scalars().all()
        for lg in logs:
            p = lg.payload or {}
            if p.get("medicine_id") == str(med.id) or p.get("medicine_name") == med.name:
                await session.delete(lg)
        await session.delete(med)
    await session.commit()
    return len(meds)


@router.post("/reset")
async def reset(access: Access = Depends(baby_access), session: AsyncSession = Depends(get_session),
                fan: Fanout = Depends(get_fanout)):
    """Close every open alert and stop sounds: a clean stage for the next run."""
    _require_demo()
    access.require(Perm.manage_devices)  # stage tools are for the team (parents), not the nanny
    rows = (await session.execute(select(m.Alert).where(
        m.Alert.baby_id == access.baby_id, m.Alert.status.in_(("open", "escalated", "acknowledged"))))).scalars().all()
    for a in rows:
        await ingest(session, AlertUpdateEnvelope(baby_id=access.baby_id, source=Source.engine, ts=datetime.now(timezone.utc),
                                                  payload=AlertUpdate(alert_id=a.id, action="resolved", note="demo reset")), fan)
    await forward_command(session, CommandEnvelope(baby_id=access.baby_id, source=Source.family, ts=datetime.now(timezone.utc),
                                                   payload=StopSound()), fan.hub)
    cleared = await _clear_demo_doses(session, access.baby_id)
    return {"resolved": len(rows), "demo_medicines_removed": cleared}
