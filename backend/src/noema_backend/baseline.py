"""This baby's normal: a personal baseline from the last days of one-minute readings.

For every hour of the day it keeps robust statistics across days (median and MAD, so one
odd day doesn't move "normal"): crying minutes per hour, movement while awake, and how
often the baby is asleep at that hour. Neighbouring hours are pooled (±1 h) for stability.
It also learns typical nap start times and the usual wake window, for nap prediction.

Cold start: with fewer than MIN_DAYS of history the baseline is "not ready" and the engine
falls back to its generic rules.
"""

from __future__ import annotations

import statistics
import time
import uuid
from collections import defaultdict
from dataclasses import dataclass, field
from datetime import datetime, timedelta
from zoneinfo import ZoneInfo

from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from . import models as m
from .config import get_settings

MIN_DAYS = 3
HISTORY_DAYS = 14
CACHE_SECONDS = 600


@dataclass
class Stat:
    median: float
    mad: float          # median absolute deviation
    n: int

    @property
    def spread(self) -> float:
        """Robust standard deviation (1.4826 x MAD)."""
        return 1.4826 * self.mad

    def high(self, k: float = 3.0, floor: float = 0.0) -> float:
        return self.median + k * max(self.spread, floor)


@dataclass
class Baseline:
    days: int
    cry_per_hour: dict[int, Stat] = field(default_factory=dict)      # minutes of crying per clock hour
    movement_awake: dict[int, Stat] = field(default_factory=dict)    # mean movement while awake
    asleep_share: dict[int, float] = field(default_factory=dict)     # share of minutes asleep
    nap_starts: list[float] = field(default_factory=list)            # typical daytime nap start hours (e.g. 9.5)
    wake_window_min: float | None = None                             # median awake stretch before daytime naps
    computed_at: float = field(default_factory=time.time)

    @property
    def ready(self) -> bool:
        return self.days >= MIN_DAYS


def _stat(values: list[float]) -> Stat:
    med = statistics.median(values)
    mad = statistics.median([abs(v - med) for v in values])
    return Stat(med, mad, len(values))


def tz() -> ZoneInfo:
    return ZoneInfo(get_settings().timezone)


_cache: dict[uuid.UUID, Baseline] = {}


def invalidate(baby_id: uuid.UUID | None = None) -> None:
    if baby_id is None:
        _cache.clear()
    else:
        _cache.pop(baby_id, None)


async def get_baseline(session: AsyncSession, baby_id: uuid.UUID, now: datetime) -> Baseline:
    cached = _cache.get(baby_id)
    if cached and time.time() - cached.computed_at < CACHE_SECONDS:
        return cached
    b = await compute(session, baby_id, now)
    _cache[baby_id] = b
    return b


async def compute(session: AsyncSession, baby_id: uuid.UUID, now: datetime) -> Baseline:
    """Baseline from full days before today (today is what we compare against it)."""
    from .ingest import to_utc

    zone = tz()
    today = to_utc(now).astimezone(zone).date()
    start = datetime.combine(today - timedelta(days=HISTORY_DAYS), datetime.min.time(), zone)
    end = datetime.combine(today, datetime.min.time(), zone)
    rows = (await session.execute(
        select(m.Reading.ts, m.Reading.cry_seconds, m.Reading.movement, m.Reading.sleep_state)
        .where(m.Reading.baby_id == baby_id, m.Reading.ts >= start, m.Reading.ts < end)
    )).all()

    # per (day, hour): crying minutes, awake movement samples, asleep count, total
    cry = defaultdict(float)
    move = defaultdict(list)
    asleep = defaultdict(int)
    total = defaultdict(int)
    for ts, cry_s, mv, sleep in rows:
        local = to_utc(ts).astimezone(zone)
        key = (local.date(), local.hour)
        cry[key] += cry_s / 60
        total[key] += 1
        if sleep == "asleep":
            asleep[key] += 1
        elif sleep == "awake":
            move[key].append(mv)
    days = sorted({d for d, _ in list(total) if sum(total.get((d, h), 0) for h in range(24)) >= 18 * 60})
    b = Baseline(days=len(days))
    if not days:
        return b
    for hour in range(24):
        pool = [((hour + dh) % 24) for dh in (-1, 0, 1)]
        cries = [cry[(d, h)] for d in days for h in pool if total[(d, h)] >= 30]
        moves = [statistics.mean(move[(d, h)]) for d in days for h in pool if len(move[(d, h)]) >= 10]
        if cries:
            b.cry_per_hour[hour] = _stat(cries)
        if moves:
            b.movement_awake[hour] = _stat(moves)
        n = sum(total[(d, hour)] for d in days)
        if n:
            b.asleep_share[hour] = sum(asleep[(d, hour)] for d in days) / n

    # naps: daytime sleep_start events, and the awake stretch before each
    events = (await session.execute(
        select(m.Event.ts, m.Event.payload).where(
            m.Event.baby_id == baby_id, m.Event.kind == "body", m.Event.ts >= start, m.Event.ts < end,
        ).order_by(m.Event.ts)
    )).all()
    last_wake = None
    starts, windows = [], []
    for ts, payload in events:
        local = to_utc(ts).astimezone(zone)
        what = (payload or {}).get("what")
        if what == "wake":
            last_wake = local
        elif what == "sleep_start" and 8 <= local.hour < 19:
            starts.append(local.hour + local.minute / 60)
            if last_wake and last_wake.date() == local.date():
                windows.append((local - last_wake).total_seconds() / 60)
    b.nap_starts = _cluster(starts, len(days))
    b.wake_window_min = statistics.median(windows) if windows else None
    return b


def _cluster(hours: list[float], n_days: int, gap: float = 1.0) -> list[float]:
    """Group nap start times that are within an hour of each other; keep regular ones."""
    out, group = [], []
    for h in sorted(hours):
        if group and h - group[-1] > gap:
            if len(group) >= max(2, n_days // 2):
                out.append(statistics.median(group))
            group = []
        group.append(h)
    if group and len(group) >= max(2, n_days // 2):
        out.append(statistics.median(group))
    return out


def fmt_hour(h: float) -> str:
    hh, mm = int(h) % 24, int(round((h % 1) * 60))
    if mm == 60:
        hh, mm = (hh + 1) % 24, 0
    suffix = "am" if hh < 12 else "pm"
    return f"{(hh % 12) or 12}:{mm:02d} {suffix}"
