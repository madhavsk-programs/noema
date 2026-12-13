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


def _in_quiet(prefs: AlertPrefs, now: datetime) -> bool:
    if not prefs.quiet_start or not prefs.quiet_end:
        return False
    t = now.astimezone(tz()).time()
    start, end = time.fromisoformat(prefs.quiet_start), time.fromisoformat(prefs.quiet_end)
    return start <= t < end if start < end else (t >= start or t < end)


def wants(prefs: AlertPrefs, alert: Alert, now: datetime) -> bool:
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
        if alert is None or wants(AlertPrefs.model_validate(prefs or {}), alert, now or datetime.now(timezone.utc)):
            out.append(token)
    return out


async def push_alert(session: AsyncSession, env: AlertEnvelope, notifier: Notifier) -> None:
    a = env.payload
    if a.severity == Severity.info:
        return
    tokens = await tokens_for(session, env.baby_id, alert=a, now=env.ts)
    await notifier.send(PushMessage(
        tokens=tokens, title=a.title, body=a.message,
        data={"alert_id": str(a.alert_id), "baby_id": str(env.baby_id), "severity": a.severity.value, "kind": "alert"},
        urgent=a.severity in (Severity.urgent, Severity.emergency),
    ))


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
                if kind == "person":
                    tokens = await tokens_for(session, a.baby_id, [uid])
                    await notifier.send(PushMessage(tokens, f"Escalated: {a.title}",
                                                    f"{first} hasn't responded yet. {a.message}",
                                                    {"alert_id": str(a.id), "kind": "alert", "severity": a.severity}, True))
                elif kind == "ring":
                    tokens = await tokens_for(session, a.baby_id)
                    await notifier.send(PushMessage(tokens, f"{baby.name if baby else 'Baby'} needs someone now",
                                                    f"No one has answered: {a.title}",
                                                    {"alert_id": str(a.id), "kind": "ring", "severity": a.severity},
                                                    True, data_only=True))
                else:
                    tokens = await tokens_for(session, a.baby_id)
                    await notifier.send(PushMessage(tokens, "Find the nearest children's hospital",
                                                    f"Still no answer to: {a.title}. If this is an emergency, call 112.",
                                                    {"alert_id": str(a.id), "kind": "hospital", "severity": a.severity},
                                                    True, data_only=True))  # the app opens maps on tap
                steps += 1
        steps += await _follow_up(session, fan, now)
        global _last_routine
        if _last_routine is None or now - _last_routine >= timedelta(seconds=30) or now < _last_routine:
            _last_routine = now
            from . import routine

            steps += await routine.tick(session, fan, now)
    return steps


_last_routine: datetime | None = None


async def _follow_up(session: AsyncSession, fan, now: datetime) -> int:
    """5 minutes after "I'm with the baby": still crying? -> 'not settling' alert (once)."""
    from .ingest import ingest, to_utc

    acked = (await session.execute(
        select(m.Alert, m.AlertAction).join(m.AlertAction, m.AlertAction.alert_id == m.Alert.id).where(
            m.Alert.status == "acknowledged", m.Alert.followup_at.is_(None), m.AlertAction.action == "with_baby",
            m.AlertAction.ts <= now - timedelta(minutes=5), m.AlertAction.ts >= now - timedelta(minutes=30),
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
