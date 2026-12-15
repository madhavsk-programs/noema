"""Insights for the family app: today vs this baby's usual, and when the next nap is likely."""

from __future__ import annotations

import uuid
from collections import defaultdict
from datetime import datetime, timedelta

from fastapi import APIRouter, Depends
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from . import models as m
from .baseline import fmt_hour, get_baseline, tz
from .context import WAKE_WINDOW_MIN, _for_age, awake_since, duration, months_old
from .deps import Access, baby_access, get_session
from .roles import Perm

router = APIRouter(prefix="/v1", tags=["insights"])


async def next_nap(session: AsyncSession, baby_id: uuid.UUID, now: datetime) -> dict | None:
    """Likely next nap: the baby's own wake window after the last wake-up, nudged towards
    their usual nap time if one is close. None while asleep or with no history."""
    from .ingest import to_utc

    now = to_utc(now)
    woke = await awake_since(session, baby_id, now)
    if woke is None:
        return None
    b = await get_baseline(session, baby_id, now)
    baby = await session.get(m.Baby, baby_id)
    window = b.wake_window_min or _for_age(WAKE_WINDOW_MIN, months_old(baby.date_of_birth, now) if baby else 6)
    est = woke + timedelta(minutes=window)
    zone = tz()
    local = est.astimezone(zone)
    basis = [f"awake since {fmt_hour(woke.astimezone(zone).hour + woke.astimezone(zone).minute / 60)}",
             f"usual wake window {duration(window)}"]
    est_h = local.hour + local.minute / 60
    near = [h for h in b.nap_starts if abs(h - est_h) <= 0.75]
    if near:
        h = near[0]
        usual = local.replace(hour=int(h), minute=int(round((h % 1) * 60)) % 60, second=0, microsecond=0)
        est = est + (usual.astimezone(est.tzinfo) - est) / 2
        basis.append(f"usually naps around {fmt_hour(h)}")
    if est < now:
        est = now + timedelta(minutes=5)
        basis.append("overdue")
    # From about 7 pm until 6 am the next sleep is the night, not a nap.
    hour = est.astimezone(zone).hour
    kind = "bedtime" if hour >= 19 or hour < 6 else "nap"  # late evening and the small hours are night sleep
    return {"kind": kind, "from": (est - timedelta(minutes=15)).isoformat(), "to": (est + timedelta(minutes=15)).isoformat(),
            "basis": basis}


async def build(session: AsyncSession, baby_id: uuid.UUID, now: datetime) -> dict:
    from .ingest import to_utc

    zone = tz()
    b = await get_baseline(session, baby_id, now)
    local_now = to_utc(now).astimezone(zone)
    midnight = local_now.replace(hour=0, minute=0, second=0, microsecond=0)
    rows = (await session.execute(
        select(m.Reading.ts, m.Reading.cry_seconds, m.Reading.sleep_state)
        .where(m.Reading.baby_id == baby_id, m.Reading.ts >= midnight, m.Reading.ts <= now)
    )).all()
    cry_today = defaultdict(float)
    for ts, cry_s, _ in rows:
        cry_today[to_utc(ts).astimezone(zone).hour] += cry_s / 60
    series = []
    for h in range(24):
        s = b.cry_per_hour.get(h)
        series.append({
            "hour": h,
            "usual": round(s.median, 1) if s else None,
            "usual_high": round(s.high(2.0, floor=0.5), 1) if s else None,
            "today": round(cry_today[h], 1) if h <= local_now.hour else None,
        })
    return {
        "baseline_ready": b.ready,
        "days_of_history": b.days,
        "crying_by_hour": series,
        "usual_nap_times": [fmt_hour(h) for h in b.nap_starts],
        "next_nap": await next_nap(session, baby_id, now),
    }


@router.get("/babies/{baby_id}/insights")
async def insights(access: Access = Depends(baby_access), session: AsyncSession = Depends(get_session)):
    access.require(Perm.view_readings)
    from datetime import timezone

    return await build(session, access.baby_id, datetime.now(timezone.utc))
