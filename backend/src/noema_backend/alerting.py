"""Who gets told, when, and what happens if nobody answers.

* Per-person alert settings: minimum level, quiet hours (only urgent/emergency get through),
  muted categories (emergencies always get through).
* Escalation chain for urgent and emergency alerts nobody has acknowledged:
      everyone -> next person in the family's order (parent 2, grandparent, ...)
               -> a phone-call-style full-screen ring on every phone
               -> "nearest children's hospital" to everyone
  Steps are `escalation_seconds` apart (30 s for emergencies).
* Consolability: 5 minutes after someone says "I'm with the baby" on a crying / pain alert,
  if the baby is still crying, a "not settling" alert follows.
"""

from __future__ import annotations

import asyncio
import logging
import uuid
from datetime import datetime, time, timedelta, timezone

from fastapi import APIRouter, Depends
from pydantic import BaseModel, Field
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from noema_contract.models import (
    Alert,
    AlertEnvelope,
    AlertReason,
    AlertUpdate,
    AlertUpdateEnvelope,
    Confidence,
    ConfidenceLevel,
    DeviceSettings,
    Severity,
    Source,
)

from . import models as m
from .baseline import tz
from .db import get_database
from .deps import Access, baby_access, get_session
from .notify import Notifier, PushMessage
from .timing import scaled

log = logging.getLogger(__name__)
router = APIRouter(prefix="/v1", tags=["alerts"])

LEVELS = ["info", "watch", "urgent", "emergency"]
FOLLOW_UP_CATEGORIES = ("crying:", "pattern:", "health:")


# ------------------------------------------------------------------ per-person settings


class AlertPrefs(BaseModel):
    min_severity: str = Field(default="watch", pattern="^(watch|urgent|emergency)$")
    quiet_start: str | None = Field(default=None, pattern=r"^\d{2}:\d{2}$", description="e.g. 22:00")
    quiet_end: str | None = Field(default=None, pattern=r"^\d{2}:\d{2}$", description="e.g. 06:30")
    muted: list[str] = Field(default_factory=list, description="categories: crying, safety, health, room, device, pattern, soothe")
    paused: bool = Field(default=False, description="this person stopped all pushes (alarms, prompts) until they resume")


def _in_quiet(prefs: AlertPrefs, now: datetime) -> bool:
    if not prefs.quiet_start or not prefs.quiet_end:
        return False
    t = now.astimezone(tz()).time()
    start, end = time.fromisoformat(prefs.quiet_start), time.fromisoformat(prefs.quiet_end)
    return start <= t < end if start < end else (t >= start or t < end)


def wants(prefs: AlertPrefs, alert: Alert, now: datetime) -> bool:
    if prefs.paused:
        return False
    sev = alert.severity.value
    if sev == "emergency":
        return True
    if LEVELS.index(sev) < LEVELS.index(prefs.min_severity):
        return False
    if alert.category.split(":")[0] in prefs.muted:
        return False
    if _in_quiet(prefs, now) and sev != "urgent":
        return False
    return True


@router.get("/babies/{baby_id}/me/alerts", response_model=AlertPrefs)
async def get_prefs(access: Access = Depends(baby_access), session: AsyncSession = Depends(get_session)):
    mem = await _membership(session, access.user.id, access.baby_id)
    return AlertPrefs.model_validate(mem.prefs or {})


class PauseIn(BaseModel):
    paused: bool


@router.put("/babies/{baby_id}/me/alerts/paused", response_model=AlertPrefs)
async def put_paused(body: PauseIn, access: Access = Depends(baby_access), session: AsyncSession = Depends(get_session)):
    """Stop (or restart) every push to this person, leaving their other alert settings as they are."""
    mem = await _membership(session, access.user.id, access.baby_id)
    prefs = AlertPrefs.model_validate(mem.prefs or {}).model_copy(update={"paused": body.paused})
    mem.prefs = prefs.model_dump()
    await session.commit()
    return prefs


@router.put("/babies/{baby_id}/me/alerts", response_model=AlertPrefs)
async def put_prefs(body: AlertPrefs, access: Access = Depends(baby_access), session: AsyncSession = Depends(get_session)):
    mem = await _membership(session, access.user.id, access.baby_id)
    mem.prefs = body.model_dump()
    await session.commit()
    return body


async def _membership(session: AsyncSession, user_id: uuid.UUID, baby_id: uuid.UUID) -> m.Membership:
    return (await session.execute(
        select(m.Membership).where(m.Membership.user_id == user_id, m.Membership.baby_id == baby_id)
    )).scalar_one()


# ------------------------------------------------------------------ sending


async def tokens_for(session: AsyncSession, baby_id: uuid.UUID, user_ids: list[uuid.UUID] | None = None,
                     alert: Alert | None = None, now: datetime | None = None) -> list[str]:
    q = (select(m.PushToken.token, m.Membership.prefs)
         .join(m.Membership, m.Membership.user_id == m.PushToken.user_id)
         .where(m.Membership.baby_id == baby_id))
    if user_ids is not None:
        q = q.where(m.PushToken.user_id.in_(user_ids))
    out = []
    for token, prefs in (await session.execute(q)).all():
        p = AlertPrefs.model_validate(prefs or {})
        if p.paused:
            continue
        if alert is None or wants(p, alert, now or datetime.now(timezone.utc)):
            out.append(token)
    return out


async def push_alert(session: AsyncSession, env: AlertEnvelope, notifier: Notifier) -> None:
    """Pushes in each reader's language (see reasoning.push_alert)."""
    from .reasoning import push_alert as localized

    await localized(session, env, notifier)


ESCALATION_WORDS = {
    "en": ("Escalated: {title}", "{first} hasn't responded yet. {message}", "{name} needs someone now", "No one has answered: {title}",
           "Find the nearest children's hospital", "Still no answer to: {title}. If this is an emergency, call 112."),
    "hi": ("आगे भेजा गया: {title}", "{first} ने अभी तक जवाब नहीं दिया। {message}", "{name} को अभी किसी की ज़रूरत है",
           "किसी ने जवाब नहीं दिया: {title}", "नज़दीकी बच्चों का अस्पताल खोजें",
           "अब भी कोई जवाब नहीं: {title}। आपातकाल हो तो 112 पर कॉल करें।"),
    "ta": ("அடுத்தவருக்கு அனுப்பப்பட்டது: {title}", "{first} இன்னும் பதிலளிக்கவில்லை. {message}", "{name}-க்கு இப்போது யாராவது தேவை",
           "யாரும் பதிலளிக்கவில்லை: {title}", "அருகிலுள்ள குழந்தைகள் மருத்துவமனையைத் தேடுங்கள்",
           "இன்னும் பதில் இல்லை: {title}. அவசரம் என்றால் 112 அழையுங்கள்."),
}


async def _escalation_push(session: AsyncSession, notifier: Notifier, a: m.Alert, baby, kind: str,
                           user_ids: list[uuid.UUID] | None, first: str) -> None:
    from .reasoning import alert_facts, alert_text, tokens_by_lang

    facts = alert_facts(a, baby)
    for lang, tokens in (await tokens_by_lang(session, a.baby_id, user_ids)).items():
        t = await alert_text(session, a.id, facts, lang, wait=None)
        w = ESCALATION_WORDS[lang]
        fill = {"title": t.title, "message": t.message, "first": first, "name": baby.name if baby else "Baby"}
        if kind == "person":
            await notifier.send(PushMessage(tokens, w[0].format(**fill), w[1].format(**fill),
                                            {"alert_id": str(a.id), "kind": "alert", "severity": a.severity}, True))
        elif kind == "ring":
            await notifier.send(PushMessage(tokens, w[2].format(**fill), w[3].format(**fill),
                                            {"alert_id": str(a.id), "kind": "ring", "severity": a.severity}, True, data_only=True))
        else:  # the app opens maps on tap
            await notifier.send(PushMessage(tokens, w[4].format(**fill), w[5].format(**fill),
                                            {"alert_id": str(a.id), "kind": "hospital", "severity": a.severity}, True, data_only=True))


# ------------------------------------------------------------------ escalation + follow-up


async def _chain(session: AsyncSession, baby_id: uuid.UUID) -> list[tuple[uuid.UUID, str]]:
    rows = (await session.execute(
        select(m.User.id, m.User.name).join(m.Membership, m.Membership.user_id == m.User.id)
        .where(m.Membership.baby_id == baby_id, m.Membership.escalation_order > 0)
        .order_by(m.Membership.escalation_order)
    )).all()
    return [(uid, name) for uid, name in rows]


async def tick(hub, notifier: Notifier, now: datetime | None = None) -> int:
    """One pass of escalation and consolability checks. Returns how many steps were taken."""
    from .ingest import Fanout, ingest, to_utc

    # Always UTC: SQLite compares stored times as text, so a +05:30 time would compare wrongly.
    now = to_utc(now) if now else datetime.now(timezone.utc)
    fan = Fanout(hub=hub, notifier=notifier)
    steps = 0
    async with get_database().sessionmaker() as session:
        open_alerts = (await session.execute(
            select(m.Alert).where(
                m.Alert.status.in_(["open", "escalated"]), m.Alert.severity.in_(["urgent", "emergency"]),
                m.Alert.ts >= now - timedelta(hours=1),
            )
        )).scalars().all()
        for a in open_alerts:
            baby = await session.get(m.Baby, a.baby_id)
            s = DeviceSettings.model_validate((baby.settings if baby else None) or {})
            wait = 30 if a.severity == "emergency" else s.escalation_seconds
            chain = await _chain(session, a.baby_id)
            plan = [("person", uid, name) for uid, name in chain[1:]] + [("ring", None, None), ("hospital", None, None)]
            due = min(int((now - to_utc(a.ts)).total_seconds() // wait), len(plan))
            while a.escalation_level < due:
                kind, uid, name = plan[a.escalation_level]
                first = chain[0][1] if chain else "No one"
                note = {"person": f"escalated to {name}", "ring": "ringing every phone",
                        "hospital": "sent the nearest children's hospital"}[kind]
                await ingest(session, AlertUpdateEnvelope(
                    baby_id=a.baby_id, source=Source.engine, ts=now,
                    payload=AlertUpdate(alert_id=a.id, action="escalated", note=note)), fan)
                await session.refresh(a)
                await _escalation_push(session, notifier, a, baby, kind, [uid] if kind == "person" else None, first)
                steps += 1
        steps += await _follow_up(session, fan, now)
        global _last_routine
        if _last_routine is None or now - _last_routine >= timedelta(seconds=30) or now < _last_routine:
            _last_routine = now
            from . import medicines, routine, vaccines

            steps += await routine.tick(session, fan, now)
            steps += await medicines.tick(session, fan, now)
            steps += await vaccines.tick(session, fan, now)
    return steps


_last_routine: datetime | None = None


async def _follow_up(session: AsyncSession, fan, now: datetime) -> int:
    """5 minutes after "I'm with the baby": still crying? -> 'not settling' alert (once)."""
    from .ingest import ingest, to_utc

    acked = (await session.execute(
        select(m.Alert, m.AlertAction).join(m.AlertAction, m.AlertAction.alert_id == m.Alert.id).where(
            m.Alert.status == "acknowledged", m.Alert.followup_at.is_(None), m.AlertAction.action == "with_baby",
            m.AlertAction.ts <= now - scaled(timedelta(minutes=5)), m.AlertAction.ts >= now - timedelta(minutes=30),
        )
    )).all()
    made = 0
    for a, action in acked:
        if not a.category.startswith(FOLLOW_UP_CATEGORIES) or a.category == "crying:not_settling":
            continue
        a.followup_at = now
        rows = (await session.execute(
            select(m.Reading.cry_seconds).where(m.Reading.baby_id == a.baby_id,
                                                m.Reading.ts > now - timedelta(minutes=6), m.Reading.ts <= now)
        )).scalars().all()
        crying = sum(1 for c in rows if c >= 10)
        if crying >= 3:
            who = (await session.get(m.User, action.by_user_id)).name if action.by_user_id else "someone"
            baby = await session.get(m.Baby, a.baby_id)
            name = baby.name if baby else "The baby"
            since = to_utc(action.ts).astimezone(tz())
            await ingest(session, AlertEnvelope(
                baby_id=a.baby_id, source=Source.engine, ts=now,
                payload=Alert(
                    severity=Severity.urgent, category="crying:not_settling", title=f"{name} isn't settling",
                    message=(f"{name} is still crying {round((now - to_utc(action.ts)).total_seconds() / 60)} minutes after "
                             f"{who} went in. If this continues or {name} seems unwell, consider calling your doctor."),
                    reasons=[AlertReason(signal="crying", observed=f"{crying} of the last {len(rows)} minutes", weight=0.7),
                             AlertReason(signal="with the baby", observed=f"{who} since {since:%H:%M}", weight=0.3)],
                    confidence=Confidence(level=ConfidenceLevel.medium, score=0.7),
                    recommended_action="Try feeding, burping, a diaper change; call your doctor if it continues.",
                    source_event_ids=[],
                ),
            ), fan)
            made += 1
    await session.commit()
    return made


async def loop(hub, notifier: Notifier) -> None:
    while True:
        try:
            await tick(hub, notifier)
        except Exception:
            log.exception("escalation tick failed")
        await asyncio.sleep(5)
