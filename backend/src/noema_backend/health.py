"""Health record: photos, the health profile and emergency card, and rules for
temperatures, symptoms and growth logged by the family.

Fever rules follow common paediatric guidance (NICE NG143 "traffic light", IAP):
  * any fever (38 °C or more) under 3 months: see a doctor now
  * 39 °C or more at 3-6 months: see a doctor today
  * 40 °C or more at any age, or fever for 3 days or more: see a doctor
NOEMA never diagnoses; it says what was logged and when to call the doctor.
"""

from __future__ import annotations

import uuid
from datetime import date, datetime, timedelta, timezone
from pathlib import Path

from fastapi import APIRouter, Depends, File, Form, HTTPException, UploadFile, status
from fastapi.responses import FileResponse
from pydantic import BaseModel, Field
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from noema_contract.models import (
    Alert,
    AlertEnvelope,
    AlertReason,
    CareLogEnvelope,
    Confidence,
    ConfidenceLevel,
    Severity,
    Source,
)

from . import models as m
from .baseline import tz
from .config import get_settings
from .deps import Access, baby_access, get_session
from .ingest import to_utc
from .roles import Perm

router = APIRouter(prefix="/v1", tags=["health"])

FEVER_C = 38.0
PHOTO_TYPES = {"image/jpeg": ".jpg", "image/png": ".png", "image/webp": ".webp"}
PHOTO_KINDS = ("dose", "symptom", "prescription", "vaccine", "milestone", "other")


# ------------------------------------------------------------------ shared helpers


def age_months(dob: date, on: date) -> float:
    return (on - dob).days / 30.4375


def age_text(dob: date, on: date) -> str:
    days = (on - dob).days
    if days < 14:
        return f"{days} days"
    if days < 92:
        return f"{days // 7} weeks"
    mo = int(age_months(dob, on))
    return f"{mo} months" if mo < 24 else f"{mo // 12} years {mo % 12} months"


async def latest_weight(session: AsyncSession, baby_id: uuid.UUID) -> float | None:
    rows = (await session.execute(
        select(m.CareLog.payload).where(m.CareLog.baby_id == baby_id, m.CareLog.kind == "growth")
        .order_by(m.CareLog.ts.desc()).limit(10)
    )).scalars().all()
    return next((p.get("weight_kg") for p in rows if p and p.get("weight_kg")), None)


async def once(session: AsyncSession, baby_id: uuid.UUID, key: str) -> bool:
    """True the first time this key is seen for this baby (then remembers it)."""
    if await session.get(m.Reminder, (baby_id, key)) is not None:
        return False
    session.add(m.Reminder(baby_id=baby_id, key=key))
    await session.flush()
    return True


async def recent_alert(session: AsyncSession, baby_id: uuid.UUID, category: str, since: datetime,
                       severities: tuple[str, ...] | None = None, unresolved: bool = False) -> bool:
    q = select(m.Alert.id).where(m.Alert.baby_id == baby_id, m.Alert.category == category, m.Alert.ts >= to_utc(since))
    if unresolved:
        q = q.where(m.Alert.status != "resolved")
    if severities:
        q = q.where(m.Alert.severity.in_(severities))
    return (await session.execute(q.limit(1))).first() is not None


def make_alert(baby_id: uuid.UUID, ts: datetime, severity: Severity, category: str, title: str, message: str,
               reasons: list[AlertReason], action: str | None, score: float = 0.7,
               source_ids: list[uuid.UUID] | None = None) -> AlertEnvelope:
    level = ConfidenceLevel.high if score >= 0.8 else ConfidenceLevel.medium if score >= 0.5 else ConfidenceLevel.low
    return AlertEnvelope(baby_id=baby_id, source=Source.engine, ts=ts, payload=Alert(
        severity=severity, category=category, title=title, message=message, reasons=reasons,
        confidence=Confidence(level=level, score=score), recommended_action=action,
        source_event_ids=source_ids or []))


# ------------------------------------------------------------------ photos


def photos_dir() -> Path:
    return Path(get_settings().data_dir) / "photos"


@router.post("/babies/{baby_id}/photos", status_code=201)
async def upload_photo(kind: str = Form("other"), file: UploadFile = File(...), access: Access = Depends(baby_access),
                       session: AsyncSession = Depends(get_session)):
    access.require(Perm.write_care_logs)
    photo = await save_photo(session, access, kind, file)
    await session.commit()
    return {"photo_id": str(photo.id)}


async def save_photo(session: AsyncSession, access: Access, kind: str, file: UploadFile) -> m.Photo:
    if kind not in PHOTO_KINDS:
        raise HTTPException(status.HTTP_422_UNPROCESSABLE_ENTITY, f"kind must be one of {PHOTO_KINDS}")
    ext = PHOTO_TYPES.get(file.content_type or "")
    if ext is None:
        raise HTTPException(status.HTTP_415_UNSUPPORTED_MEDIA_TYPE, "only JPEG, PNG or WebP photos")
    data = await file.read()
    if len(data) > 15 * 1024 * 1024:
        raise HTTPException(status.HTTP_413_REQUEST_ENTITY_TOO_LARGE, "photo is over 15 MB")
    photo = m.Photo(id=uuid.uuid4(), baby_id=access.baby_id, kind=kind, content_type=file.content_type,
                    size_bytes=len(data), path="", created_by=access.user.id)
    folder = photos_dir() / str(access.baby_id)
    folder.mkdir(parents=True, exist_ok=True)
    path = folder / f"{photo.id}{ext}"
    path.write_bytes(data)
    photo.path = str(path)
    session.add(photo)
    return photo


@router.get("/babies/{baby_id}/photos/{photo_id}")
async def photo_file(photo_id: uuid.UUID, access: Access = Depends(baby_access), session: AsyncSession = Depends(get_session)):
    access.require(Perm.view_care_logs)
    p = await session.get(m.Photo, photo_id)
    if p is None or p.baby_id != access.baby_id or not Path(p.path).exists():
        raise HTTPException(status.HTTP_404_NOT_FOUND, "photo not found")
    return FileResponse(p.path, media_type=p.content_type)


# ------------------------------------------------------------------ health profile and emergency card


class Contact(BaseModel):
    name: str = Field(min_length=1, max_length=80)
    phone: str = Field(min_length=3, max_length=30)


class HealthProfile(BaseModel):
    blood_group: str | None = Field(default=None, max_length=5)
    allergies: list[str] = Field(default_factory=list)
    conditions: list[str] = Field(default_factory=list)
    doctor_name: str | None = Field(default=None, max_length=120)
    doctor_phone: str | None = Field(default=None, max_length=30)
    hospital: str | None = Field(default=None, max_length=200)
    contacts: list[Contact] = Field(default_factory=list)


def _profile(baby: m.Baby) -> dict:
    h = baby.health or {}
    return HealthProfile(blood_group=baby.blood_group, allergies=baby.allergies or [], conditions=h.get("conditions", []),
                         doctor_name=h.get("doctor_name"), doctor_phone=h.get("doctor_phone"),
                         hospital=h.get("hospital"), contacts=h.get("contacts", [])).model_dump()


@router.get("/babies/{baby_id}/health-profile")
async def get_profile(access: Access = Depends(baby_access), session: AsyncSession = Depends(get_session)):
    access.require(Perm.view_care_logs)
    return _profile(await session.get(m.Baby, access.baby_id))


@router.put("/babies/{baby_id}/health-profile")
async def put_profile(body: HealthProfile, access: Access = Depends(baby_access), session: AsyncSession = Depends(get_session)):
    access.require(Perm.manage_medicines)
    baby = await session.get(m.Baby, access.baby_id)
    baby.blood_group = body.blood_group
    baby.allergies = [a.strip() for a in body.allergies if a.strip()]
    baby.health = body.model_dump(mode="json", exclude={"blood_group", "allergies"})
    await session.commit()
    return _profile(baby)


@router.get("/babies/{baby_id}/emergency-card")
async def emergency_card(access: Access = Depends(baby_access), session: AsyncSession = Depends(get_session)):
    """Everything a stranger or a hospital needs in an emergency. Caregivers can see it too."""
    access.require(Perm.view_care_logs)
    from .medicines import dose_text

    baby = await session.get(m.Baby, access.baby_id)
    today = datetime.now(timezone.utc).astimezone(tz()).date()
    meds = (await session.execute(
        select(m.Medicine).where(m.Medicine.baby_id == baby.id, m.Medicine.status == "approved").order_by(m.Medicine.name)
    )).scalars().all()
    med_out = [{"name": md.name, "dose": await dose_text(session, md)} for md in meds]
    parents = (await session.execute(
        select(m.User.name, m.Membership.role).join(m.Membership, m.Membership.user_id == m.User.id)
        .where(m.Membership.baby_id == baby.id, m.Membership.role == "parent").order_by(m.Membership.escalation_order)
    )).all()
    p = _profile(baby)
    return {
        "name": baby.name, "date_of_birth": baby.date_of_birth.isoformat(), "age": age_text(baby.date_of_birth, today),
        "sex": baby.sex, "blood_group": baby.blood_group, "allergies": p["allergies"], "conditions": p["conditions"],
        "weight_kg": await latest_weight(session, baby.id), "medicines": med_out,
        "doctor_name": p["doctor_name"], "doctor_phone": p["doctor_phone"], "hospital": p["hospital"],
        "contacts": p["contacts"], "parents": [n for n, _ in parents], "emergency_number": "112",
    }


# ------------------------------------------------------------------ rules for logged temperatures, symptoms and growth


async def care_log_alerts(session: AsyncSession, env: CareLogEnvelope) -> list[AlertEnvelope]:
    p = env.payload
    if p.kind not in ("temperature", "symptom", "growth"):
        return []
    baby = await session.get(m.Baby, env.baby_id)
    if baby is None:
        return []
    when = to_utc(p.occurred_at)
    age = age_months(baby.date_of_birth, when.astimezone(tz()).date())
    if p.kind == "temperature":
        return await _temperature(session, env, baby, age, when)
    if p.kind == "symptom":
        return await _symptom(session, env, baby, age, when)
    from .growth import growth_alerts

    return await growth_alerts(session, env, baby)


async def _fever_since(session: AsyncSession, baby_id: uuid.UUID, now: datetime) -> datetime | None:
    """Start of the current fever episode: fever readings no more than 24 h apart."""
    rows = (await session.execute(
        select(m.CareLog.ts, m.CareLog.payload).where(m.CareLog.baby_id == baby_id, m.CareLog.kind.in_(("temperature", "symptom")),
                                                      m.CareLog.ts >= now - timedelta(days=10), m.CareLog.ts <= now)
        .order_by(m.CareLog.ts.desc())
    )).all()
    start = None
    for ts, pl in rows:
        ts = to_utc(ts)
        feverish = (pl.get("celsius") or 0) >= FEVER_C or pl.get("symptom") == "fever"
        if not feverish:
            continue
        if start is not None and start - ts > timedelta(hours=24):
            break
        start = ts
    return start


async def _recent_fever(session: AsyncSession, baby_id: uuid.UUID, now: datetime, within: timedelta) -> bool:
    rows = (await session.execute(
        select(m.CareLog.payload).where(m.CareLog.baby_id == baby_id, m.CareLog.kind.in_(("temperature", "symptom")),
                                        m.CareLog.ts >= now - within, m.CareLog.ts <= now + timedelta(seconds=1))
    )).scalars().all()
    return any((p.get("celsius") or 0) >= FEVER_C or p.get("symptom") == "fever" for p in rows)


async def _last_vaccine(session: AsyncSession, baby_id: uuid.UUID, on: date) -> date | None:
    return (await session.execute(
        select(m.VaccineRecord.given_on).where(m.VaccineRecord.baby_id == baby_id, m.VaccineRecord.given_on <= on)
        .order_by(m.VaccineRecord.given_on.desc()).limit(1)
    )).scalar_one_or_none()


async def _temperature(session, env, baby, age, when) -> list[AlertEnvelope]:
    t = env.payload.celsius
    name = baby.name
    reasons = [AlertReason(signal="temperature", observed=f"{t:.1f} °C ({env.payload.method})", usual="36.5-37.5 °C")]
    if t < 36.0 and age < 3:
        return [make_alert(baby.id, env.ts, Severity.urgent, "health:temperature", f"Low temperature for {name}",
                           f"{t:.1f} °C is low for a baby under 3 months. Warm {name} skin-to-skin and with a blanket, "
                           "re-check in 15 minutes and call your doctor if it stays low.", reasons,
                           "Warm the baby and call your doctor.", 0.8, [env.id])]
    if t < FEVER_C:
        return []
    since = await _fever_since(session, baby.id, when) or when
    days = (when - since).total_seconds() / 86400
    vacc = await _last_vaccine(session, baby.id, when.astimezone(tz()).date())
    after_jab = vacc is not None and (when.astimezone(tz()).date() - vacc).days <= 2
    if days >= 0.5:
        reasons.append(AlertReason(signal="fever for", observed=f"{days:.1f} days" if days >= 1 else f"{days * 24:.0f} hours"))
    if age < 3:
        sev, title = Severity.urgent, f"Fever in {name} (under 3 months)"
        msg = (f"{t:.1f} °C. Any fever in a baby under 3 months needs a doctor now, even if {name} seems well. "
               "Call your doctor or go to the hospital.")
        action = "Call your doctor now or go to the hospital."
    elif age < 6 and t >= 39.0:
        sev, title = Severity.urgent, f"High fever for {name}"
        msg = f"{t:.1f} °C at {age:.0f} months. Babies of 3-6 months with 39 °C or more should see a doctor today."
        action = "Call your doctor today."
    elif t >= 40.0:
        sev, title = Severity.urgent, f"Very high fever for {name}"
        msg = f"{t:.1f} °C. Call your doctor today. Keep {name} lightly dressed and offer feeds."
        action = "Call your doctor today."
    elif days >= 3:
        sev, title = Severity.urgent, f"Fever for {days:.0f} days"
        msg = f"{name} has had a fever since {since.astimezone(tz()):%a %H:%M}. A fever lasting 3 days or more needs a doctor."
        action = "Book a doctor visit today."
    else:
        sev, title = Severity.watch, f"Fever: {t:.1f} °C"
        msg = (f"{name} has a temperature of {t:.1f} °C. Offer feeds, keep {name} lightly dressed and check again "
               "in 1-2 hours.")
        action = ("Re-check in 1-2 hours. Call your doctor if the baby is very sleepy, has trouble breathing, a rash "
                  "that doesn't fade when pressed, or won't feed.")
    if after_jab and sev == Severity.watch:
        msg += f" A mild fever is common in the 2 days after vaccines (given {vacc:%d %b})."
        reasons.append(AlertReason(signal="vaccine", observed=f"given {vacc:%d %b}"))
    # Don't repeat while an earlier fever alert (same level or higher) is still open or being handled.
    if await recent_alert(session, baby.id, "health:fever", when - timedelta(hours=4),
                          (sev.value,) + (("urgent",) if sev == Severity.watch else ()), unresolved=True):
        return []
    return [make_alert(baby.id, env.ts, sev, "health:fever", title, msg, reasons, action, 0.8, [env.id])]


async def _symptom(session, env, baby, age, when) -> list[AlertEnvelope]:
    s = env.payload.symptom
    name = baby.name
    photo = " A photo was added." if env.payload.photo_id else ""
    if s == "breathing":
        return [make_alert(baby.id, env.ts, Severity.emergency, "health:breathing", f"Breathing trouble: {name}",
                           f"Breathing difficulty was logged for {name}.{photo} If {name} is struggling to breathe, "
                           "looks blue or grey, or pauses breathing, call 112 now.",
                           [AlertReason(signal="symptom", observed="breathing difficulty")],
                           "Call 112 if breathing is hard. Otherwise call your doctor now.", 0.9, [env.id])]

    async def count(symptom: str, hours: int) -> int:
        rows = (await session.execute(
            select(m.CareLog.payload).where(m.CareLog.baby_id == baby.id, m.CareLog.kind == "symptom",
                                            m.CareLog.ts >= when - timedelta(hours=hours), m.CareLog.ts <= when)
        )).scalars().all()
        return sum(1 for p in rows if p.get("symptom") == symptom)

    out: list[AlertEnvelope] = []
    if s == "vomit":
        n = await count("vomit", 6)
        if n >= 3 or age < 3:
            if not await recent_alert(session, baby.id, "health:vomiting", when - timedelta(hours=6)):
                out.append(make_alert(
                    baby.id, env.ts, Severity.urgent if age < 3 else Severity.watch, "health:vomiting",
                    f"Vomiting: {name}", (f"{n} vomits in 6 hours." if n >= 3 else "Vomiting in a baby under 3 months.")
                    + f"{photo} Offer small, frequent feeds and watch wet diapers. If the vomit is green, call your doctor now.",
                    [AlertReason(signal="vomiting", observed=f"{n} in 6 h")], "Call your doctor if it continues.", 0.7, [env.id]))
    elif s == "loose_motion":
        n = await count("loose_motion", 24)
        if n >= 6 and not await recent_alert(session, baby.id, "health:diarrhoea", when - timedelta(hours=12)):
            out.append(make_alert(
                baby.id, env.ts, Severity.watch, "health:diarrhoea", f"Many loose motions: {name}",
                f"{n} loose motions in 24 hours.{photo} Keep up feeds and give ORS if your doctor advised it; "
                "watch for fewer wet diapers or a dry mouth.",
                [AlertReason(signal="loose motions", observed=f"{n} in 24 h", usual="fewer than 6")],
                "Call your doctor if there is blood, fewer wet diapers, or it lasts more than a day.", 0.7, [env.id]))
    elif s == "rash":
        if await _recent_fever(session, baby.id, when, timedelta(hours=48)):
            out.append(make_alert(
                baby.id, env.ts, Severity.urgent, "health:rash", f"Rash with fever: {name}",
                f"A rash was logged while {name} has a fever.{photo} Press a clear glass on the rash: if the spots "
                "don't fade, go to the hospital now.",
                [AlertReason(signal="rash", observed="with fever")], "Do the glass test; call your doctor now.", 0.75, [env.id]))
    elif s == "not_feeding":
        out.append(make_alert(
            baby.id, env.ts, Severity.watch, "health:feeding", f"Not feeding well: {name}",
            f"{name} is not feeding well.{photo} Keep offering small feeds and count wet diapers.",
            [AlertReason(signal="feeding", observed="refusing feeds")],
            "Call your doctor if it lasts more than a few hours or there are fewer wet diapers.", 0.6, [env.id]))
    return out
