"""Medicines: the list, dose check, today's doses, reminders, dose proof and missed doses.

Flow: a prescription is scanned (scan.py) or typed in -> parents review the cards, fix
anything flagged and approve -> at each dose time the caregiver's phone shows the medicine,
the amount and a measuring picture (and reads it aloud) -> the caregiver taps Given (with a
photo if they like); the room camera's adult-present signal backs it up -> no answer within
30 minutes and parents get a missed-dose alert.
"""

from __future__ import annotations

import uuid
from datetime import date, datetime, time, timedelta, timezone

from fastapi import APIRouter, Depends, HTTPException, status
from pydantic import BaseModel, Field
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from noema_contract.models import AlertEnvelope, AlertReason, AlertUpdate, AlertUpdateEnvelope, CareLogEnvelope, Severity, Source

from . import dosecheck
from . import models as m
from .baseline import tz
from .deps import Access, baby_access, get_fanout, get_session
from .health import age_months, latest_weight, make_alert, once
from .ingest import Fanout, ingest, to_utc
from .notify import PushMessage
from .roles import Perm
from .timing import scaled

router = APIRouter(prefix="/v1", tags=["medicines"])

MISSED_AFTER = timedelta(minutes=30)
UNITS = ("ml", "drops", "mg", "IU", "tablet", "sachet", "puff", "apply")


class DoseIn(BaseModel):
    time_of_day: str = Field(pattern=r"^\d{2}:\d{2}$")
    amount: float = Field(gt=0, le=1000)
    unit: str = Field(min_length=1, max_length=20)


class MedicineIn(BaseModel):
    name: str = Field(min_length=1, max_length=200)
    ingredient: str | None = Field(default=None, max_length=100)
    strength: str | None = Field(default=None, max_length=100)
    form: str | None = Field(default=None, max_length=50)
    measure: str | None = Field(default=None, max_length=20)
    instructions: str | None = Field(default=None, max_length=500)
    as_needed: bool = False
    as_needed_amount: float | None = Field(default=None, gt=0)
    as_needed_unit: str | None = None
    min_hours_between: float | None = Field(default=None, gt=0, le=48)
    max_per_day: int | None = Field(default=None, ge=1, le=12)
    doses: list[DoseIn] = Field(default_factory=list)
    course_days: int | None = Field(default=None, ge=1, le=365)
    start_date: date | None = None


# ------------------------------------------------------------------ measuring help (7.7)


def measure_guide(amount: float, unit: str, form: str | None, measure: str | None) -> dict:
    """Which tool to use and how full: the family app draws it."""
    u = unit.lower()
    if u in ("drop", "drops"):
        tool, text = "dropper", f"Count {amount:g} drop{'s' if amount != 1 else ''} from the dropper that came with the medicine."
    elif u == "ml":
        tool = measure or ("syringe" if amount <= 10 else "cup")
        size = 1 if amount <= 1 else 5 if amount <= 5 else 10 if amount <= 10 else 30
        if tool == "syringe":
            text = (f"Fill a {size} ml oral syringe to the {amount:g} ml line. Squirt slowly into the side of the cheek. "
                    "Don't use a kitchen spoon.")
        elif tool == "spoon":
            text = f"Use the medicine spoon: {amount:g} ml is {amount / 5:g} of the 5 ml spoon. Don't use a kitchen spoon."
        else:
            text = f"Pour to the {amount:g} ml line of the measuring cup, at eye level."
        return {"tool": tool, "amount": amount, "unit": "ml", "capacity_ml": size, "text": text}
    elif u in ("tablet", "tablets"):
        part = {0.25: "a quarter", 0.5: "half", 1: "one whole"}.get(amount, f"{amount:g}")
        tool, text = "tablet", f"Give {part} tablet. Crush and mix with a little milk or water if your doctor said so."
    elif u in ("sachet", "sachets"):
        tool, text = "sachet", f"Mix {amount:g} sachet as the label says."
    else:
        tool, text = measure or "other", f"Give {amount:g} {unit}."
    return {"tool": tool, "amount": amount, "unit": unit, "capacity_ml": None, "text": text}


# ------------------------------------------------------------------ helpers


async def _schedules(session: AsyncSession, med_ids: list[uuid.UUID]) -> dict[uuid.UUID, list[m.DoseSchedule]]:
    out: dict[uuid.UUID, list[m.DoseSchedule]] = {i: [] for i in med_ids}
    if med_ids:
        for s in (await session.execute(select(m.DoseSchedule).where(m.DoseSchedule.medicine_id.in_(med_ids))
                                        .order_by(m.DoseSchedule.time_of_day))).scalars():
            out[s.medicine_id].append(s)
    return out


def _dose_text(med: m.Medicine, scheds: list[m.DoseSchedule]) -> str:
    if med.as_needed:
        amt = f"{med.as_needed_amount:g} {med.as_needed_unit}" if med.as_needed_amount else "as prescribed"
        extra = (f", at least {med.min_hours_between:g} h apart" if med.min_hours_between else "") + (
            f", up to {med.max_per_day} a day" if med.max_per_day else "")
        return f"{amt} when needed{extra}"
    if not scheds:
        return "no times set"
    amounts = {(s.amount, s.unit) for s in scheds}
    times = ", ".join(s.time_of_day for s in scheds)
    if len(amounts) == 1:
        a, u = amounts.pop()
        return f"{a:g} {u} at {times}"
    return "; ".join(f"{s.amount:g} {s.unit} at {s.time_of_day}" for s in scheds)


async def dose_text(session: AsyncSession, med: m.Medicine) -> str:
    return _dose_text(med, current((await _schedules(session, [med.id]))[med.id]))


def _active_on(s: m.DoseSchedule, day: date) -> bool:
    return s.start_date <= day and (s.end_date is None or day <= s.end_date)


def current(scheds: list[m.DoseSchedule], today: date | None = None) -> list[m.DoseSchedule]:
    """Dose times in use today or later (earlier ones are kept for history)."""
    today = today or datetime.now(timezone.utc).astimezone(tz()).date()
    return [s for s in scheds if s.end_date is None or s.end_date >= today]


def med_out(med: m.Medicine, scheds: list[m.DoseSchedule]) -> dict:
    today = datetime.now(timezone.utc).astimezone(tz()).date()
    scheds = current(scheds, today)
    ends = [s.end_date for s in scheds if s.end_date]
    return {
        "id": str(med.id), "name": med.name, "ingredient": med.ingredient, "strength": med.strength, "form": med.form,
        "measure": med.measure, "instructions": med.instructions, "as_needed": med.as_needed,
        "as_needed_amount": med.as_needed_amount, "as_needed_unit": med.as_needed_unit,
        "min_hours_between": med.min_hours_between, "max_per_day": med.max_per_day,
        "status": med.status, "source": med.source, "prescription_id": str(med.prescription_id) if med.prescription_id else None,
        "unclear": med.unclear or [], "check": med.check or [], "dose_text": _dose_text(med, scheds),
        "doses": [{"id": str(s.id), "time_of_day": s.time_of_day, "amount": s.amount, "unit": s.unit,
                   "start_date": s.start_date.isoformat(), "end_date": s.end_date.isoformat() if s.end_date else None,
                   "active_today": _active_on(s, today)} for s in scheds],
        "ends_on": max(ends).isoformat() if ends and len(ends) == len(scheds) else None,
    }


async def run_check(session: AsyncSession, baby: m.Baby, med: m.Medicine, scheds: list[m.DoseSchedule]) -> None:
    others = (await session.execute(
        select(m.Medicine.name, m.Medicine.ingredient).where(
            m.Medicine.baby_id == baby.id, m.Medicine.id != med.id, m.Medicine.status.in_(("approved", "pending_review")))
    )).all()
    today = datetime.now(timezone.utc).astimezone(tz()).date()
    res = dosecheck.check(
        dosecheck.DoseInput(med.name, med.ingredient, med.strength, [(s.amount, s.unit) for s in scheds],
                            med.as_needed, med.as_needed_amount, med.as_needed_unit, med.max_per_day, med.min_hours_between),
        age_months(baby.date_of_birth, today), await latest_weight(session, baby.id), baby.allergies or [],
        [(n, i) for n, i in others])
    med.check = res.as_list()
    if not med.ingredient and res.ingredient:
        med.ingredient = res.ingredient
    if med.as_needed and not med.min_hours_between:
        ref = dosecheck.find_ref(med.name, med.ingredient)
        if ref and ref.min_hours:
            med.min_hours_between = ref.min_hours


async def save_medicine(session: AsyncSession, baby: m.Baby, med: m.Medicine, body: MedicineIn) -> list[m.DoseSchedule]:
    for k in ("name", "ingredient", "strength", "form", "measure", "instructions", "as_needed", "as_needed_amount",
              "as_needed_unit", "min_hours_between", "max_per_day"):
        setattr(med, k, getattr(body, k))
    today = datetime.now(timezone.utc).astimezone(tz()).date()
    # A change applies from today: earlier days keep their old times (so dose history stays true).
    for old in (await session.execute(select(m.DoseSchedule).where(m.DoseSchedule.medicine_id == med.id))).scalars():
        if old.start_date < today:
            if old.end_date is None or old.end_date >= today:
                old.end_date = today - timedelta(days=1)
        else:
            await session.delete(old)
    start = body.start_date or today
    end = start + timedelta(days=body.course_days - 1) if body.course_days else None
    scheds = [m.DoseSchedule(id=uuid.uuid4(), medicine_id=med.id, time_of_day=d.time_of_day, amount=d.amount, unit=d.unit,
                             start_date=start, end_date=end) for d in (body.doses if not body.as_needed else [])]
    session.add_all(scheds)
    await session.flush()
    await run_check(session, baby, med, scheds)
    return scheds


async def _med(session: AsyncSession, access: Access, med_id: uuid.UUID) -> m.Medicine:
    med = await session.get(m.Medicine, med_id)
    if med is None or med.baby_id != access.baby_id:
        raise HTTPException(status.HTTP_404_NOT_FOUND, "medicine not found")
    return med


async def announce(session: AsyncSession, fan: Fanout, access: Access, med: m.Medicine, change: str) -> None:
    """A medicine changed: open family apps refresh at once, and caregivers get a push in their language."""
    scheds = current((await _schedules(session, [med.id]))[med.id])
    who = access.user.name.split(" (")[0]
    text = _dose_text(med, scheds) if change != "stopped" else ""
    await fan.hub.broadcast(access.baby_id, {"type": "notice", "kind": "medicines_changed", "baby_id": str(access.baby_id),
                                             "medicine": med.name, "change": change, "by": who}, Perm.view_care_logs)
    if med.status != "approved" and change != "stopped":
        return  # not given to anyone until approved
    from .reasoning import notify_people

    carers = [uid for uid, role in (await session.execute(select(m.Membership.user_id, m.Membership.role).where(
        m.Membership.baby_id == access.baby_id))).all() if role == "caregiver" and uid != access.user.id]
    if carers:
        await notify_people(session, fan.notifier, access.baby_id, carers, "medicine_update",
                            {"kind": "medicine_update", "medicine_id": str(med.id), "baby_id": str(access.baby_id)},
                            name=med.name, who=who, change=change, dose=text)


# ------------------------------------------------------------------ API


@router.get("/babies/{baby_id}/medicines")
async def list_medicines(include_stopped: bool = False, access: Access = Depends(baby_access),
                         session: AsyncSession = Depends(get_session)):
    access.require(Perm.view_care_logs)
    q = select(m.Medicine).where(m.Medicine.baby_id == access.baby_id)
    if not include_stopped:
        q = q.where(m.Medicine.status != "stopped")
    meds = (await session.execute(q.order_by(m.Medicine.created_at))).scalars().all()
    scheds = await _schedules(session, [x.id for x in meds])
    people = {uid: (name, role) for uid, name, role in (await session.execute(
        select(m.User.id, m.User.name, m.Membership.role).join(m.Membership, m.Membership.user_id == m.User.id)
        .where(m.Membership.baby_id == access.baby_id))).all()}
    out = []
    for x in meds:
        o = med_out(x, scheds[x.id])
        if x.approved_by in people:
            o["approved_by"], o["approved_by_role"] = people[x.approved_by]
        out.append(o)
    return out


@router.post("/babies/{baby_id}/medicines", status_code=201)
async def add_medicine(body: MedicineIn, access: Access = Depends(baby_access), session: AsyncSession = Depends(get_session),
                       fan: Fanout = Depends(get_fanout)):
    """Typed in by a parent or doctor: approved straight away (the dose check findings are shown with it)."""
    access.require(Perm.manage_medicines)
    baby = await session.get(m.Baby, access.baby_id)
    med = m.Medicine(id=uuid.uuid4(), baby_id=baby.id, name=body.name, status="approved", source="manual",
                     approved_by=access.user.id)
    session.add(med)
    scheds = await save_medicine(session, baby, med, body)
    await session.commit()
    await announce(session, fan, access, med, "added")
    return med_out(med, scheds)


@router.put("/babies/{baby_id}/medicines/{med_id}")
async def edit_medicine(med_id: uuid.UUID, body: MedicineIn, access: Access = Depends(baby_access),
                        session: AsyncSession = Depends(get_session), fan: Fanout = Depends(get_fanout)):
    access.require(Perm.manage_medicines)
    med = await _med(session, access, med_id)
    baby = await session.get(m.Baby, access.baby_id)
    await save_medicine(session, baby, med, body)
    scheds = (await _schedules(session, [med.id]))[med.id]
    # Fields the scan flagged are cleared once a person has saved the card.
    med.unclear = []
    await session.commit()
    await announce(session, fan, access, med, "changed")
    return med_out(med, scheds)


@router.post("/babies/{baby_id}/medicines/{med_id}/approve")
async def approve_medicine(med_id: uuid.UUID, access: Access = Depends(baby_access), session: AsyncSession = Depends(get_session),
                           fan: Fanout = Depends(get_fanout)):
    access.require(Perm.manage_medicines)
    med = await _med(session, access, med_id)
    scheds = current((await _schedules(session, [med.id]))[med.id])
    if not med.as_needed and not scheds:
        raise HTTPException(status.HTTP_422_UNPROCESSABLE_ENTITY, "add the dose times first")
    med.status, med.approved_by, med.unclear = "approved", access.user.id, []
    await session.commit()
    await announce(session, fan, access, med, "approved")
    return med_out(med, scheds)


@router.post("/babies/{baby_id}/medicines/{med_id}/stop")
async def stop_medicine(med_id: uuid.UUID, access: Access = Depends(baby_access), session: AsyncSession = Depends(get_session),
                        fan: Fanout = Depends(get_fanout)):
    access.require(Perm.manage_medicines)
    med = await _med(session, access, med_id)
    med.status = "stopped"
    await session.commit()
    await announce(session, fan, access, med, "stopped")
    return med_out(med, (await _schedules(session, [med.id]))[med.id])


@router.delete("/babies/{baby_id}/medicines/{med_id}", status_code=204)
async def delete_medicine(med_id: uuid.UUID, access: Access = Depends(baby_access), session: AsyncSession = Depends(get_session)):
    """Only cards that were never approved (for example a wrongly scanned line)."""
    access.require(Perm.manage_medicines)
    med = await _med(session, access, med_id)
    if med.status != "pending_review":
        raise HTTPException(status.HTTP_409_CONFLICT, "stop an approved medicine instead of deleting it")
    await session.delete(med)
    await session.commit()


# ------------------------------------------------------------------ today's doses


async def _camera_saw_adult(session: AsyncSession, baby_id: uuid.UUID, at: datetime) -> bool | None:
    rows = (await session.execute(
        select(m.Reading.adult_present).where(m.Reading.baby_id == baby_id, m.Reading.ts >= at - timedelta(minutes=6),
                                              m.Reading.ts <= at + timedelta(minutes=5))
    )).scalars().all()
    if not rows:
        return None
    return max(rows) >= 0.5


def _is_med(log: m.CareLog, med: m.Medicine, sched_ids: set[str] = frozenset()) -> bool:
    """Any log of this medicine (whatever dose it answered)."""
    p = log.payload or {}
    return (p.get("medicine_id") == str(med.id) or p.get("dose_id") in sched_ids
            or (p.get("medicine_name") or "").strip().lower() == med.name.lower())


def _log_matches(log: m.CareLog, med: m.Medicine, sched: m.DoseSchedule | None, due: datetime | None) -> bool:
    p = log.payload or {}
    if sched is not None and p.get("dose_id") == str(sched.id):
        return True
    same = p.get("medicine_id") == str(med.id) or (p.get("medicine_name") or "").strip().lower() == med.name.lower()
    if not same:
        return False  # (a log for an older version of this dose still counts, by time)
    if due is None:
        return True
    return due - timedelta(minutes=60) <= to_utc(log.ts) <= due + timedelta(minutes=150)


async def doses_today(session: AsyncSession, baby_id: uuid.UUID, now: datetime) -> list[dict]:
    now = to_utc(now)
    day = now.astimezone(tz()).date()
    midnight = datetime.combine(day, time(0), tz())
    meds = (await session.execute(
        select(m.Medicine).where(m.Medicine.baby_id == baby_id, m.Medicine.status == "approved").order_by(m.Medicine.name)
    )).scalars().all()
    scheds = await _schedules(session, [x.id for x in meds])
    logs = (await session.execute(
        select(m.CareLog).where(m.CareLog.baby_id == baby_id, m.CareLog.kind == "medicine",
                                m.CareLog.ts >= midnight - timedelta(hours=24)).order_by(m.CareLog.ts)
    )).scalars().all()
    names = {u.id: u.name for u in (await session.execute(select(m.User))).scalars()}
    out, used = [], set()
    for med in meds:
        if med.as_needed:
            given = [lg for lg in logs if (lg.payload or {}).get("status") == "given" and _is_med(lg, med)]
            last = to_utc(given[-1].ts) if given else None
            in_24h = [lg for lg in given if to_utc(lg.ts) >= now - timedelta(hours=24)]
            next_ok = last + timedelta(hours=med.min_hours_between) if last and med.min_hours_between else None
            can, why = True, None
            if next_ok and now < next_ok:
                can, why = False, f"Wait until {next_ok.astimezone(tz()):%H:%M} ({med.min_hours_between:g} h after the last dose)"
            elif med.max_per_day and len(in_24h) >= med.max_per_day:
                can, why = False, f"Already {len(in_24h)} doses in 24 hours (most allowed: {med.max_per_day})"
            amt, unit = med.as_needed_amount or 0, med.as_needed_unit or "ml"
            out.append({"kind": "as_needed", "medicine_id": str(med.id), "name": med.name, "strength": med.strength,
                        "amount": amt, "unit": unit, "instructions": med.instructions,
                        "last_given": last.isoformat() if last else None, "given_24h": len(in_24h),
                        "max_per_day": med.max_per_day, "next_allowed": next_ok.isoformat() if next_ok else None,
                        "can_give": can, "why_not": why, "measure": measure_guide(amt, unit, med.form, med.measure)})
            continue
        for s in scheds[med.id]:
            if not _active_on(s, day):
                continue
            due = datetime.combine(day, time.fromisoformat(s.time_of_day), tz())
            log = next((lg for lg in logs if lg.id not in used and to_utc(lg.ts) >= midnight - timedelta(hours=1)
                        and _log_matches(lg, med, s, due)), None)
            if log:
                used.add(log.id)
                state = (log.payload or {}).get("status", "given")
            elif now < due - timedelta(minutes=15):
                state = "upcoming"
            elif now <= due + scaled(MISSED_AFTER):
                state = "due"
            else:
                state = "missed"
            at = to_utc(log.ts) if log else None
            out.append({
                "kind": "scheduled", "dose_id": str(s.id), "medicine_id": str(med.id), "name": med.name,
                "strength": med.strength, "amount": s.amount, "unit": s.unit, "time_of_day": s.time_of_day,
                "due": due.isoformat(), "status": state, "instructions": med.instructions,
                "at": at.isoformat() if at else None,
                "by": names.get(log.logged_by) if log and log.logged_by else None,
                "photo_id": (log.payload or {}).get("photo_id") if log else None,
                "note": (log.payload or {}).get("note") if log else None,
                "camera_saw_adult": await _camera_saw_adult(session, baby_id, at) if at and state == "given" else None,
                "measure": measure_guide(s.amount, s.unit, med.form, med.measure),
            })
    out.sort(key=lambda d: d.get("due") or "9")
    return out


@router.get("/babies/{baby_id}/doses/today")
async def get_doses_today(access: Access = Depends(baby_access), session: AsyncSession = Depends(get_session)):
    access.require(Perm.view_care_logs)
    return await doses_today(session, access.baby_id, datetime.now(timezone.utc))


# ------------------------------------------------------------------ reacting to logs (dose proof, safety)


async def _find_med(session: AsyncSession, baby_id: uuid.UUID, p) -> tuple[m.Medicine | None, m.DoseSchedule | None]:
    sched = await session.get(m.DoseSchedule, p.dose_id) if p.dose_id else None
    med = await session.get(m.Medicine, sched.medicine_id if sched else p.medicine_id) if (sched or p.medicine_id) else None
    if med is None:
        med = (await session.execute(select(m.Medicine).where(
            m.Medicine.baby_id == baby_id, m.Medicine.status != "stopped").where(
            m.Medicine.name.ilike(p.medicine_name.strip())))).scalars().first()
    if med is not None and med.baby_id != baby_id:
        return None, None
    return med, sched


async def on_care_log(session: AsyncSession, env: CareLogEnvelope) -> list:
    p = env.payload
    if p.kind != "medicine":
        return []
    med, sched = await _find_med(session, env.baby_id, p)
    out: list = []
    when = to_utc(p.occurred_at)
    day = when.astimezone(tz()).date()
    # A dose was answered: close its missed-dose alert.
    open_missed = (await session.execute(
        select(m.Alert).where(m.Alert.baby_id == env.baby_id, m.Alert.category == "medicine:missed",
                              m.Alert.status.in_(("open", "escalated")), m.Alert.ts >= when - timedelta(hours=12))
    )).scalars().all()
    for a in open_missed:
        ids = [str(x) for x in (a.source_event_ids or [])]
        if (sched and str(sched.id) in ids) or (med and str(med.id) in ids and not sched):
            out.append(AlertUpdateEnvelope(baby_id=env.baby_id, source=Source.engine, ts=env.ts,
                                           payload=AlertUpdate(alert_id=a.id, action="resolved", note=f"logged: {p.status}")))
    name = med.name if med else p.medicine_name
    who = (await session.get(m.User, p.logged_by)).name if p.logged_by else "Someone"
    if p.status in ("skipped", "refused"):
        verb = "refused" if p.status == "refused" else "skipped"
        out.append(make_alert(
            env.baby_id, env.ts, Severity.watch, "medicine:not_given", f"{name}: {verb}",
            f"{who} logged the {when.astimezone(tz()):%H:%M} dose of {name} as {verb}." + (f' "{p.note}"' if p.note else ""),
            [AlertReason(signal="medicine", observed=verb)],
            "If a dose is refused or spat out, ask your doctor before giving it again.", 0.9, [env.id]))
        return out
    if med is None:
        return out
    # Too soon / too many (any medicine with a known minimum gap).
    ref = dosecheck.find_ref(med.name, med.ingredient)
    gap = med.min_hours_between or (ref.min_hours if ref else None)
    given = (await session.execute(
        select(m.CareLog).where(m.CareLog.baby_id == env.baby_id, m.CareLog.kind == "medicine", m.CareLog.id != env.id,
                                m.CareLog.ts >= when - timedelta(hours=24), m.CareLog.ts <= when + timedelta(minutes=1))
    )).scalars().all()
    sched_ids = {str(x.id) for x in (await _schedules(session, [med.id]))[med.id]}
    same = [lg for lg in given if (lg.payload or {}).get("status", "given") == "given" and _is_med(lg, med, sched_ids)]
    if sched:
        twice = [lg for lg in same if (lg.payload or {}).get("dose_id") == str(sched.id)
                 and to_utc(lg.ts).astimezone(tz()).date() == day]
        if twice:
            out.append(make_alert(
                env.baby_id, env.ts, Severity.urgent, "medicine:double", f"Possible double dose: {name}",
                f"The {sched.time_of_day} dose of {name} was logged twice ({who} just now). If it was really given twice, "
                "call your doctor or pharmacist for advice.",
                [AlertReason(signal="medicine", observed="same dose logged twice")], "Check who gave it; call your doctor.",
                0.8, [env.id]))
            return out
    if gap and same:
        last = max(to_utc(lg.ts) for lg in same)
        if timedelta(0) <= when - last < timedelta(hours=gap) - timedelta(minutes=15):
            hrs = (when - last).total_seconds() / 3600
            out.append(make_alert(
                env.baby_id, env.ts, Severity.urgent, "medicine:too_soon", f"{name} given too soon",
                f"{name} was given {hrs:.1f} hours after the last dose; it should be at least {gap:g} hours apart. "
                "Don't give more. Call your doctor or pharmacist if you're worried.",
                [AlertReason(signal="gap", observed=f"{hrs:.1f} h", usual=f"at least {gap:g} h")],
                "Don't give another dose; call your doctor or pharmacist.", 0.85, [env.id]))
    if med.as_needed and med.max_per_day and len(same) + 1 > med.max_per_day:
        out.append(make_alert(
            env.baby_id, env.ts, Severity.urgent, "medicine:too_many", f"Too many doses of {name}",
            f"{len(same) + 1} doses of {name} in 24 hours (most allowed: {med.max_per_day}). Call your doctor or pharmacist.",
            [AlertReason(signal="doses in 24 h", observed=str(len(same) + 1), usual=f"up to {med.max_per_day}")],
            "Call your doctor or pharmacist now.", 0.85, [env.id]))
    return out


# ------------------------------------------------------------------ background: reminders and missed doses


async def tick(session: AsyncSession, fan: Fanout, now: datetime) -> int:
    from .alerting import tokens_for

    now = to_utc(now)
    day = now.astimezone(tz()).date()
    actions = 0
    for baby in (await session.execute(select(m.Baby))).scalars().all():
        doses = [d for d in await doses_today(session, baby.id, now) if d["kind"] == "scheduled"]
        members = (await session.execute(
            select(m.Membership.user_id, m.Membership.role).where(m.Membership.baby_id == baby.id))).all()
        carers = [uid for uid, role in members if role == "caregiver"]
        for d in doses:
            due = datetime.fromisoformat(d["due"])
            if d["status"] == "due" and now >= due and await once(session, baby.id, f"dose:prompt:{d['dose_id']}:{day}"):
                from .reasoning import notify_people

                amount = f"{d['amount']:g} {d['unit']}"
                await notify_people(session, fan.notifier, baby.id, carers or None, "dose",
                                    {"kind": "dose", "dose_id": d["dose_id"], "medicine_id": d["medicine_id"],
                                     "baby_id": str(baby.id), "name": d["name"], "amount": f"{d['amount']:g}", "unit": d["unit"]},
                                    name=d["name"], amount=amount, measure=d["measure"]["text"])
                actions += 1
            if d["status"] == "missed" and await once(session, baby.id, f"dose:missed:{d['dose_id']}:{day}"):
                await ingest(session, make_alert(
                    baby.id, now, Severity.watch, "medicine:missed", f"Missed dose: {d['name']}",
                    f"The {d['time_of_day']} dose of {d['name']} ({d['amount']:g} {d['unit']}) for {baby.name} hasn't "
                    "been marked as given.",
                    [AlertReason(signal="medicine", observed="not marked as given", usual=f"due at {d['time_of_day']}")],
                    "Ask the caregiver. If it was missed, check the leaflet or ask your doctor whether to give it late.",
                    0.75, [uuid.UUID(d["dose_id"]), uuid.UUID(d["medicine_id"])]), fan)
                actions += 1
    await session.commit()
    return actions
