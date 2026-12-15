"""The baby's day: the parents' routine, today's checklist, SOS, care summary and
caregiver insights. Background checks (in the alerting loop) prompt the caregiver when a
step is due, tell parents when one was missed, and watch for too few wet diapers.
"""

from __future__ import annotations

import statistics
import uuid
from datetime import date, datetime, time, timedelta, timezone

from fastapi import APIRouter, Depends, HTTPException, status
from pydantic import BaseModel, Field
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from noema_contract.models import (
    Alert,
    AlertEnvelope,
    AlertReason,
    AlertUpdate,
    AlertUpdateEnvelope,
    CareLogEnvelope,
    Confidence,
    ConfidenceLevel,
    Severity,
    Source,
)

from . import models as m
from .baseline import tz
from .deps import Access, baby_access, get_fanout, get_session
from .ingest import Fanout, ingest, to_utc
from .notify import PushMessage
from .roles import Perm
from .timing import scaled

router = APIRouter(prefix="/v1", tags=["daily care"])

KINDS = ("feed", "diaper", "nap", "medicine", "bath", "play", "custom")
# routine kind -> (care log kind, allowed activities)
LOG_FOR = {
    "feed": ("feed", None), "diaper": ("diaper", None), "nap": ("sleep", None), "medicine": ("medicine", None),
    "bath": ("activity", {"bath"}), "play": ("activity", {"play", "outdoor", "tummy_time"}), "custom": (None, None),
}
PROMPT_MISSED_AFTER = timedelta(minutes=45)
WET_DIAPERS_MIN = 4  # fewer wet diapers than this in 24 h can mean dehydration (common paediatric guidance)


class RoutineIn(BaseModel):
    time_of_day: str = Field(pattern=r"^\d{2}:\d{2}$")
    kind: str = Field(pattern="^(" + "|".join(KINDS) + ")$")
    title: str = Field(min_length=1, max_length=120)
    details: str | None = Field(default=None, max_length=300)
    days: list[int] = Field(default_factory=list, description="0=Mon..6=Sun; empty = every day")
    active: bool = True


def _out(i: m.RoutineItem) -> dict:
    return {"id": str(i.id), "time_of_day": i.time_of_day, "kind": i.kind, "title": i.title, "details": i.details,
            "days": i.days or [], "active": i.active}


def _due(item: m.RoutineItem, day: date) -> datetime:
    return datetime.combine(day, time.fromisoformat(item.time_of_day), tz())


def _matches(item: m.RoutineItem, log: m.CareLog, due: datetime) -> bool:
    payload = log.payload or {}
    if f"routine:{item.id}" in (payload.get("note") or ""):
        return True
    kind, acts = LOG_FOR[item.kind]
    if kind is None or log.kind != kind:
        return False
    if acts is not None and payload.get("activity") not in acts:
        return False
    if item.kind == "nap" and payload.get("phase") != "start":
        return False
    return due - timedelta(minutes=30) <= to_utc(log.ts) <= due + timedelta(minutes=90)


async def today_status(session: AsyncSession, baby_id: uuid.UUID, now: datetime) -> list[dict]:
    now = to_utc(now)
    local = now.astimezone(tz())
    day = local.date()
    items = (await session.execute(
        select(m.RoutineItem).where(m.RoutineItem.baby_id == baby_id, m.RoutineItem.active.is_(True))
        .order_by(m.RoutineItem.time_of_day)
    )).scalars().all()
    midnight = datetime.combine(day, time(0), tz())
    logs = (await session.execute(
        select(m.CareLog).where(m.CareLog.baby_id == baby_id, m.CareLog.ts >= midnight - timedelta(hours=1))
    )).scalars().all()
    names = {u.id: u.name for u in (await session.execute(select(m.User))).scalars()}
    out, used = [], set()
    for item in items:
        if item.days and day.weekday() not in item.days:
            continue
        due = _due(item, day)
        tag = f"routine:{item.id}"
        tagged = [lg for lg in logs if lg.id not in used and tag in ((lg.payload or {}).get("note") or "")]
        done = tagged[0] if tagged else next((lg for lg in logs if lg.id not in used and _matches(item, lg, due)), None)
        if done:
            used.add(done.id)
            state = "done"
        elif now < due - timedelta(minutes=10):
            state = "upcoming"
        elif now <= due + scaled(PROMPT_MISSED_AFTER):
            state = "due"
        else:
            state = "missed"
        out.append({**_out(item), "due": due.isoformat(), "status": state,
                    "done_at": to_utc(done.ts).isoformat() if done else None,
                    "done_by": names.get(done.logged_by) if done and done.logged_by else None})
    return out


# ------------------------------------------------------------------ API


@router.get("/babies/{baby_id}/routine")
async def list_routine(access: Access = Depends(baby_access), session: AsyncSession = Depends(get_session)):
    access.require(Perm.view_care_logs)
    rows = (await session.execute(
        select(m.RoutineItem).where(m.RoutineItem.baby_id == access.baby_id).order_by(m.RoutineItem.time_of_day)
    )).scalars().all()
    return [_out(i) for i in rows]


@router.post("/babies/{baby_id}/routine", status_code=201)
async def add_routine(body: RoutineIn, access: Access = Depends(baby_access), session: AsyncSession = Depends(get_session)):
    access.require(Perm.manage_members)
    item = m.RoutineItem(baby_id=access.baby_id, **body.model_dump())
    session.add(item)
    await session.commit()
    return _out(item)


@router.put("/babies/{baby_id}/routine/{item_id}")
async def edit_routine(item_id: uuid.UUID, body: RoutineIn, access: Access = Depends(baby_access),
                       session: AsyncSession = Depends(get_session)):
    access.require(Perm.manage_members)
    item = await session.get(m.RoutineItem, item_id)
    if item is None or item.baby_id != access.baby_id:
        raise HTTPException(status.HTTP_404_NOT_FOUND, "routine step not found")
    for k, v in body.model_dump().items():
        setattr(item, k, v)
    await session.commit()
    return _out(item)


@router.delete("/babies/{baby_id}/routine/{item_id}", status_code=204)
async def delete_routine(item_id: uuid.UUID, access: Access = Depends(baby_access), session: AsyncSession = Depends(get_session)):
    access.require(Perm.manage_members)
    item = await session.get(m.RoutineItem, item_id)
    if item is None or item.baby_id != access.baby_id:
        raise HTTPException(status.HTTP_404_NOT_FOUND, "routine step not found")
    await session.delete(item)
    await session.commit()


@router.get("/babies/{baby_id}/routine/today")
async def routine_today(access: Access = Depends(baby_access), session: AsyncSession = Depends(get_session)):
    access.require(Perm.view_care_logs)
    return await today_status(session, access.baby_id, datetime.now(timezone.utc))


class SosIn(BaseModel):
    note: str | None = Field(default=None, max_length=300)


@router.post("/babies/{baby_id}/sos", status_code=201)
async def sos(body: SosIn, access: Access = Depends(baby_access), session: AsyncSession = Depends(get_session),
              fan: Fanout = Depends(get_fanout)):
    """The caregiver's SOS button: an emergency for the whole family, escalating every 30 s."""
    baby = await session.get(m.Baby, access.baby_id)
    who = access.user.name
    alert = AlertEnvelope(
        baby_id=access.baby_id, source=Source.engine, ts=datetime.now(timezone.utc),
        payload=Alert(
            severity=Severity.emergency, category="safety:sos", title=f"SOS from {who}",
            message=f"{who} pressed SOS while looking after {baby.name}." + (f' "{body.note}"' if body.note else "")
                    + " Call them now.",
            reasons=[AlertReason(signal="SOS", observed=f"pressed by {who}", weight=1.0)],
            confidence=Confidence(level=ConfidenceLevel.high, score=1.0),
            recommended_action=f"Call {who}. If it's a medical emergency, call 112.",
        ),
    )
    await ingest(session, alert, fan)
    return {"alert_id": str(alert.payload.alert_id)}


@router.get("/babies/{baby_id}/care-summary")
async def care_summary(access: Access = Depends(baby_access), session: AsyncSession = Depends(get_session)):
    """Today at a glance: feeds, diapers, naps, medicines and the routine."""
    access.require(Perm.view_care_logs)
    now = datetime.now(timezone.utc)
    midnight = datetime.combine(now.astimezone(tz()).date(), time(0), tz())
    logs = (await session.execute(
        select(m.CareLog).where(m.CareLog.baby_id == access.baby_id, m.CareLog.ts >= midnight).order_by(m.CareLog.ts)
    )).scalars().all()
    feeds = [lg.payload for lg in logs if lg.kind == "feed"]
    diapers = [lg.payload for lg in logs if lg.kind == "diaper"]
    meds = [lg.payload for lg in logs if lg.kind == "medicine"]
    asleep = (await session.execute(
        select(m.Reading.ts).where(m.Reading.baby_id == access.baby_id, m.Reading.ts >= midnight,
                                   m.Reading.sleep_state == "asleep")
    )).scalars().all()
    routine = await today_status(session, access.baby_id, now)
    last_feed = max((to_utc(lg.ts) for lg in logs if lg.kind == "feed"), default=None)
    from .medicines import doses_today

    doses = [d for d in await doses_today(session, access.baby_id, now) if d["kind"] == "scheduled"]
    nxt = next((d for d in doses if d["status"] in ("due", "missed", "upcoming")), None)
    return {
        "next_dose": {"name": nxt["name"], "time": nxt["time_of_day"], "amount": f"{nxt['amount']:g} {nxt['unit']}",
                      "status": nxt["status"]} if nxt else None,
        "doses_given": sum(1 for d in doses if d["status"] == "given"),
        "doses_total": len(doses),
        "feeds": len(feeds),
        "bottle_ml": round(sum(f.get("amount_ml") or 0 for f in feeds if f.get("method") == "bottle")),
        "solids": [f.get("food") for f in feeds if f.get("method") == "solids" and f.get("food")],
        "last_feed": last_feed.isoformat() if last_feed else None,
        "wet_diapers": sum(1 for d in diapers if d.get("wet")),
        "dirty_diapers": sum(1 for d in diapers if d.get("dirty")),
        "sleep_minutes": len({to_utc(t).replace(second=0, microsecond=0) for t in asleep}),
        "medicines": [{"name": x.get("medicine_name"), "status": x.get("status")} for x in meds],
        "routine_done": sum(1 for r in routine if r["status"] == "done"),
        "routine_total": len(routine),
    }


@router.get("/babies/{baby_id}/caregiver-insights")
async def caregiver_insights(days: int = 7, access: Access = Depends(baby_access), session: AsyncSession = Depends(get_session)):
    """For parents: how quickly each person responds to alerts, what they log, and crying with no one there."""
    access.require(Perm.manage_members)
    since = datetime.now(timezone.utc) - timedelta(days=max(1, min(days, 30)))
    members = (await session.execute(
        select(m.User, m.Membership.role).join(m.Membership, m.Membership.user_id == m.User.id)
        .where(m.Membership.baby_id == access.baby_id)
    )).all()
    acks = (await session.execute(
        select(m.AlertAction.by_user_id, m.AlertAction.ts, m.Alert.ts).join(m.Alert, m.Alert.id == m.AlertAction.alert_id)
        .where(m.Alert.baby_id == access.baby_id, m.AlertAction.action == "with_baby", m.AlertAction.ts >= since)
    )).all()
    logs = (await session.execute(
        select(m.CareLog.logged_by, m.CareLog.kind).where(m.CareLog.baby_id == access.baby_id, m.CareLog.ts >= since)
    )).all()
    unattended = (await session.execute(
        select(m.Reading.cry_seconds).where(m.Reading.baby_id == access.baby_id, m.Reading.ts >= since,
                                            m.Reading.adult_present < 0.2, m.Reading.cry_seconds > 0)
    )).scalars().all()
    people = []
    for user, role in members:
        mine = [(to_utc(a) - to_utc(b)).total_seconds() / 60 for uid, a, b in acks if uid == user.id]
        kinds: dict[str, int] = {}
        for uid, kind in logs:
            if uid == user.id:
                kinds[kind] = kinds.get(kind, 0) + 1
        people.append({"name": user.name, "role": role, "alerts_answered": len(mine),
                       "median_response_min": round(statistics.median(mine), 1) if mine else None,
                       "logs": kinds})
    return {"days": days, "people": people, "unattended_crying_min": round(sum(unattended) / 60, 1)}


# ------------------------------------------------------------------ background checks


async def tick(session: AsyncSession, fan: Fanout, now: datetime) -> int:
    """Prompt due routine steps, report missed ones, watch wet diapers. Returns actions taken."""
    from .alerting import tokens_for

    now = to_utc(now)
    day = now.astimezone(tz()).date()
    actions = 0
    babies = (await session.execute(select(m.Baby))).scalars().all()
    for baby in babies:
        statuses = await today_status(session, baby.id, now)
        for st in statuses:
            if st["status"] not in ("due", "missed"):
                continue
            item_id = uuid.UUID(st["id"])
            p = await session.get(m.RoutinePrompt, (item_id, day))
            if p is None:
                p = m.RoutinePrompt(item_id=item_id, day=day)
                session.add(p)
            if st["status"] == "due" and p.prompted_at is None and now >= datetime.fromisoformat(st["due"]):
                p.prompted_at = now
                carers = [uid for uid, role in (await session.execute(
                    select(m.Membership.user_id, m.Membership.role).where(m.Membership.baby_id == baby.id))).all()
                    if role == "caregiver"]
                from .reasoning import notify_people

                await notify_people(session, fan.notifier, baby.id, carers or None, "routine",
                                    {"kind": "routine", "item_id": st["id"], "baby_id": str(baby.id)},
                                    title=st["title"], details=st.get("details"))
                actions += 1
            if st["status"] == "missed" and p.missed_at is None:
                p.missed_at = now
                await ingest(session, AlertEnvelope(
                    baby_id=baby.id, source=Source.engine, ts=now,
                    payload=Alert(severity=Severity.watch, category="routine:missed",
                                  title=f"{st['title']} not logged yet",
                                  message=f"The {datetime.fromisoformat(st['due']).astimezone(tz()):%H:%M} step "
                                          f"\"{st['title']}\" for {baby.name} hasn't been logged.",
                                  reasons=[AlertReason(signal="routine", observed="not logged", usual=f"due at {st['time_of_day']}")],
                                  confidence=Confidence(level=ConfidenceLevel.medium, score=0.7),
                                  recommended_action="Ask the caregiver, or log it if it was done.",
                                  source_event_ids=[item_id])), fan)
                actions += 1
        actions += await _wet_diapers(session, fan, baby, now)
    await session.commit()
    return actions


async def _wet_diapers(session: AsyncSession, fan: Fanout, baby: m.Baby, now: datetime) -> int:
    diapers = (await session.execute(
        select(m.CareLog.ts, m.CareLog.payload).where(m.CareLog.baby_id == baby.id, m.CareLog.kind == "diaper",
                                                      m.CareLog.ts >= now - timedelta(hours=30))
    )).all()
    if not diapers or min(to_utc(t) for t, _ in diapers) > now - timedelta(hours=20):
        return 0  # not logging diapers, or only just started: no judgement
    wet = sum(1 for t, p in diapers if to_utc(t) >= now - timedelta(hours=24) and (p or {}).get("wet"))
    if wet >= WET_DIAPERS_MIN:
        return 0
    recent = (await session.execute(
        select(m.Alert.id).where(m.Alert.baby_id == baby.id, m.Alert.category == "health:dehydration",
                                 m.Alert.ts >= now - timedelta(hours=12)).limit(1)
    )).first()
    if recent:
        return 0
    await ingest(session, AlertEnvelope(
        baby_id=baby.id, source=Source.engine, ts=now,
        payload=Alert(severity=Severity.urgent if wet < 3 else Severity.watch, category="health:dehydration",
                      title=f"Few wet diapers for {baby.name}",
                      message=(f"Only {wet} wet diaper{'s' if wet != 1 else ''} logged in the last 24 hours (usually 6 or more). "
                               "Offer feeds or fluids. If there are fewer than 4 a day, very dark urine, a dry mouth or "
                               "unusual sleepiness, call your doctor."),
                      reasons=[AlertReason(signal="wet diapers", observed=f"{wet} in 24 h", usual="6 or more a day")],
                      confidence=Confidence(level=ConfidenceLevel.medium, score=0.65),
                      recommended_action="Offer a feed; call your doctor if it continues.")), fan)
    return 1


STOOL_WARNINGS = {
    "white": "Pale or white stool in a baby can be a sign of a liver problem. Call your doctor today.",
    "red": "Red in the stool can be blood. Call your doctor today.",
    "black": "Black stool after the first days of life can mean bleeding (iron drops can also darken stool). Call your doctor.",
}


def care_log_alerts(env: CareLogEnvelope, baby_name: str) -> list[AlertEnvelope]:
    """Diaper colours worth a call to the doctor (stool colour card)."""
    p = env.payload
    if p.kind != "diaper" or not p.dirty or p.stool_color is None or p.stool_color.value not in STOOL_WARNINGS:
        return []
    color = p.stool_color.value
    return [AlertEnvelope(
        baby_id=env.baby_id, source=Source.engine, ts=env.ts,
        payload=Alert(severity=Severity.urgent, category="health:stool", title=f"{color.title()} stool for {baby_name}",
                      message=STOOL_WARNINGS[color],
                      reasons=[AlertReason(signal="stool colour", observed=color, usual="yellow, green or brown")],
                      confidence=Confidence(level=ConfidenceLevel.medium, score=0.7),
                      recommended_action="Call your doctor. Keep the diaper or take a photo to show them.",
                      source_event_ids=[env.id]))]


async def resolve_missed(session: AsyncSession, env: CareLogEnvelope) -> list[AlertUpdateEnvelope]:
    """A care log arrives: close matching 'not logged yet' alerts from the last 6 hours."""
    rows = (await session.execute(
        select(m.Alert).where(m.Alert.baby_id == env.baby_id, m.Alert.category == "routine:missed",
                              m.Alert.status.in_(["open", "escalated"]),
                              m.Alert.ts >= to_utc(env.ts) - timedelta(hours=6))
    )).scalars().all()
    out = []
    log = m.CareLog(id=env.id, baby_id=env.baby_id, ts=to_utc(env.payload.occurred_at), kind=env.payload.kind,
                    payload=env.payload.model_dump(mode="json"))
    for a in rows:
        item = await session.get(m.RoutineItem, uuid.UUID(a.source_event_ids[0])) if a.source_event_ids else None
        if item and _matches(item, log, _due(item, to_utc(a.ts).astimezone(tz()).date())):
            out.append(AlertUpdateEnvelope(baby_id=env.baby_id, source=Source.engine, ts=env.ts,
                                           payload=AlertUpdate(alert_id=a.id, action="resolved", note="logged")))
    return out

