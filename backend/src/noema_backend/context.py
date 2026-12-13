"""Why might the baby be crying? Context from the care log and sleep history.

A cry alone can't say why a baby cries. NOEMA looks at what usually explains it and is
already known: how long since the last feed, how long the baby has been awake compared
with the usual wake window for their age, and how long since the last diaper change.
These are hints for the caregiver, not a diagnosis.
"""

from __future__ import annotations

import uuid
from dataclasses import dataclass
from datetime import date, datetime, timedelta

from sqlalchemy import func, select
from sqlalchemy.ext.asyncio import AsyncSession

from . import models as m

# Typical ranges by age (months), from common paediatric sleep/feeding guidance; used as
# "usual" references in hints, not as rules.
WAKE_WINDOW_MIN = [(3, 75), (6, 105), (9, 150), (12, 180), (18, 240), (999, 300)]
FEED_GAP_MIN = [(3, 150), (6, 180), (12, 210), (999, 240)]
DIAPER_GAP_MIN = 180


@dataclass
class Hint:
    label: str        # hungry | tired | discomfort
    observed: str     # e.g. "last feed 3 h 10 min ago"
    usual: str        # e.g. "feeds about every 3 h"
    score: float      # >= 1 means past the usual gap


def _for_age(table: list[tuple[int, int]], months: float) -> int:
    return next(v for limit, v in table if months < limit)


def months_old(dob: date, now: datetime) -> float:
    return (now.date() - dob).days / 30.44


def duration(minutes: float) -> str:
    h, mnt = divmod(int(round(minutes)), 60)
    return f"{h} h {mnt} min" if h else f"{mnt} min"


async def _last_care(session: AsyncSession, baby_id: uuid.UUID, kind: str, now: datetime) -> datetime | None:
    return (await session.execute(
        select(func.max(m.CareLog.ts)).where(m.CareLog.baby_id == baby_id, m.CareLog.kind == kind, m.CareLog.ts <= now)
    )).scalar_one_or_none()


async def awake_since(session: AsyncSession, baby_id: uuid.UUID, now: datetime) -> datetime | None:
    """When the baby last woke up: the latest 'wake' event after the latest 'sleep_start',
    or else the end of the most recent sleeping minute."""
    from .ingest import to_utc

    events = (await session.execute(
        select(m.Event.ts, m.Event.payload).where(
            m.Event.baby_id == baby_id, m.Event.kind == "body", m.Event.ts <= now,
            m.Event.ts >= now - timedelta(hours=12),
        ).order_by(m.Event.ts.desc()).limit(50)
    )).all()
    for ts, payload in events:
        what = (payload or {}).get("what")
        if what == "wake":
            return to_utc(ts)
        if what == "sleep_start":
            return None  # asleep now
    last_asleep = (await session.execute(
        select(func.max(m.Reading.ts)).where(
            m.Reading.baby_id == baby_id, m.Reading.sleep_state == "asleep", m.Reading.ts <= now,
            m.Reading.ts >= now - timedelta(hours=12),
        )
    )).scalar_one_or_none()
    return to_utc(last_asleep) + timedelta(minutes=1) if last_asleep else None


async def cry_context(session: AsyncSession, baby_id: uuid.UUID, now: datetime) -> list[Hint]:
    """Hints ordered by how far past the usual gap they are (only those at >= 80%)."""
    from .ingest import to_utc

    now = to_utc(now)
    baby = await session.get(m.Baby, baby_id)
    age = months_old(baby.date_of_birth, now) if baby else 6.0
    hints: list[Hint] = []

    if (fed := await _last_care(session, baby_id, "feed", now)) is not None:
        gap = (now - to_utc(fed)).total_seconds() / 60
        usual = _for_age(FEED_GAP_MIN, age)
        hints.append(Hint("hungry", f"last feed {duration(gap)} ago", f"feeds about every {duration(usual)}", gap / usual))

    if (woke := await awake_since(session, baby_id, now)) is not None:
        awake = (now - woke).total_seconds() / 60
        usual = _for_age(WAKE_WINDOW_MIN, age)
        hints.append(Hint("tired", f"awake for {duration(awake)}", f"wake window about {duration(usual)} at this age",
                          awake / usual))

    if (changed := await _last_care(session, baby_id, "diaper", now)) is not None:
        gap = (now - to_utc(changed)).total_seconds() / 60
        hints.append(Hint("discomfort", f"diaper last changed {duration(gap)} ago",
                          f"usually changed within {duration(DIAPER_GAP_MIN)}", gap / DIAPER_GAP_MIN))

    return sorted((h for h in hints if h.score >= 0.8), key=lambda h: h.score, reverse=True)
