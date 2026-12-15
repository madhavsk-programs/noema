"""Top up the demo baby with realistic history, without resetting anything.

Run from the repository root (the backend can stay running):

    uv run python -m noema_demo.fill            # the last 30 days, up to now
    uv run python -m noema_demo.fill --days 60

Fills every day with no data yet for Aarav's nursery phone: minute readings, sleep and cry events and
the family's care logs, in the same pattern as the seeded week (see generator.py). Today is filled up
to the current minute. Days that already have care logs keep them. Also adds a mild cold about ten
days ago (runny nose, cough, a low fever that settles), so the history has something to ask about.

Safe to run again: every envelope gets the same id on every run, so nothing is added twice.
This is synthetic test data, not real infant data.
"""

from __future__ import annotations

import argparse
import asyncio
import json
import random
import uuid
from datetime import date, datetime, time, timedelta
from pathlib import Path
from zoneinfo import ZoneInfo

from sqlalchemy import func, select

from noema_backend import models as m
from noema_backend.config import get_settings
from noema_backend.db import Database
from noema_backend.ingest import store
from noema_contract.models import (
    CareLogEnvelope, CoughDetection, DetectionEnvelope, MedicineLog, Source, SymptomLog, TemperatureLog,
)

from .generator import DemoWeek, People, _generate_day, _uid

CREDENTIALS = Path("demo/out/demo_credentials.json")
FULL_DAY_CARE_LOGS = 10  # a day with at least this many care logs is already filled


async def _people(s, creds: dict) -> People:
    emails = {a["email"] for a in creds["accounts"]}
    users = {u.email: u.id for u in (await s.execute(select(m.User).where(m.User.email.in_(emails)))).scalars()}
    return People(baby_id=uuid.UUID(creds["baby_id"]), device_id=uuid.UUID(creds["room_phone"]["device_id"]),
                  mom_id=users["priya@noema.demo"], dad_id=users["rohan@noema.demo"], nanny_id=users["sunita@noema.demo"])


async def _counts(s, p: People, day: date, tz: ZoneInfo) -> tuple[int, int]:
    start = datetime.combine(day, time(0), tzinfo=tz)
    end = start + timedelta(days=1)
    readings = await s.scalar(select(func.count()).select_from(m.Reading).where(
        m.Reading.baby_id == p.baby_id, m.Reading.device_id == p.device_id, m.Reading.ts >= start, m.Reading.ts < end))
    care = await s.scalar(select(func.count()).select_from(m.CareLog).where(
        m.CareLog.baby_id == p.baby_id, m.CareLog.ts >= start, m.CareLog.ts < end))
    return readings or 0, care or 0


def _cold(p: People, day: date, start: date, tz: ZoneInfo, rng: random.Random) -> DemoWeek:
    """A mild cold over three days starting at `start`: the day it is in, as extra envelopes."""
    out = DemoWeek()
    at = lambda hh, mm: datetime.combine(day, time(hh, mm), tzinfo=tz)  # noqa: E731
    n = (day - start).days

    def log(when: datetime, payload_cls, by, **kw):
        out.care_logs.append(CareLogEnvelope(id=_uid(rng), baby_id=p.baby_id, source=Source.family,
                                             ts=when + timedelta(minutes=rng.randint(1, 5)),
                                             payload=payload_cls(occurred_at=when, logged_by=by, **kw)))

    coughs = {0: 14, 1: 22, 2: 8}[n]
    for _ in range(coughs):  # more coughing than usual, mostly at night and on waking
        hh = rng.choice([0, 1, 2, 4, 5, 6, 7, 21, 22, 23, rng.randint(8, 20)])
        out.detections.append(DetectionEnvelope(
            id=_uid(rng), baby_id=p.baby_id, device_id=p.device_id, source=Source.room,
            ts=at(hh, rng.randint(0, 59)), payload=CoughDetection(confidence=round(rng.uniform(0.75, 0.95), 2),
                                                                count=rng.randint(1, 3))))
    if n == 0:
        log(at(8, 10), SymptomLog, p.mom_id, symptom="runny_nose", note="Clear runny nose since waking up")
        log(at(19, 40), TemperatureLog, p.mom_id, celsius=37.6, method="armpit", note="Feels a bit warm")
    elif n == 1:
        log(at(2, 50), SymptomLog, p.dad_id, symptom="cough", note="Coughing in his sleep, woke up twice")
        log(at(3, 0), TemperatureLog, p.dad_id, celsius=38.1, method="armpit")
        log(at(7, 30), TemperatureLog, p.mom_id, celsius=37.9, method="armpit", note="Drinking less, about 120 ml per bottle")
        log(at(11, 15), TemperatureLog, p.nanny_id, celsius=37.4, method="armpit")
        log(at(20, 30), TemperatureLog, p.mom_id, celsius=37.2, method="armpit", note="Saline drops before bed helped")
        log(at(20, 35), MedicineLog, p.mom_id, medicine_name="Saline nasal drops", amount=2, unit="drops",
            note="One drop in each nostril")
    else:
        log(at(7, 45), TemperatureLog, p.mom_id, celsius=36.8, method="armpit", note="Back to normal, still a little sniffly")
    return out


async def fill(db: Database, days: int = 30, seed: int = 7, creds_path: Path = CREDENTIALS, now: datetime | None = None) -> dict:
    tz = ZoneInfo(get_settings().timezone)
    now = now or datetime.now(tz)
    today = now.date()
    creds = json.loads(creds_path.read_text(encoding="utf-8"))
    cold_start = today - timedelta(days=11)
    added = {"readings": 0, "detections": 0, "care_logs": 0}
    filled_days = []
    async with db.sessionmaker() as s:
        p = await _people(s, creds)
        for i in range(days, -1, -1):
            day = today - timedelta(days=i)
            readings, care = await _counts(s, p, day, tz)
            full_minutes = 24 * 60 if day < today else int((now - datetime.combine(day, time(0), tzinfo=tz)).total_seconds() // 60)
            if readings >= full_minutes - 5 and care >= FULL_DAY_CARE_LOGS:
                continue
            rng = random.Random(seed * 100_000 + day.toordinal())  # same day, same envelopes, every run
            week = DemoWeek()
            _generate_day(week, p, day, tz, rng)
            if cold_start <= day < cold_start + timedelta(days=3):
                extra = _cold(p, day, cold_start, tz, rng)
                week.detections += extra.detections
                week.care_logs += extra.care_logs
                if day == cold_start + timedelta(days=1):  # fed less while unwell
                    for c in week.care_logs:
                        if c.payload.kind == "feed" and c.payload.amount_ml:
                            c.payload.amount_ml = float(round(c.payload.amount_ml * 0.75 / 10) * 10)
            envs = [r for r in week.readings if r.payload.window_start <= now - timedelta(minutes=1)]
            if care < FULL_DAY_CARE_LOGS:
                envs += [d for d in week.detections if d.ts <= now]
                envs += [c for c in week.care_logs if c.payload.occurred_at <= now]
            n = {"readings": 0, "detections": 0, "care_logs": 0}
            for env in envs:
                if await store(s, env):
                    key = {"reading": "readings", "detection": "detections", "care_log": "care_logs"}[env.type]
                    n[key] += 1
            await s.commit()  # one day at a time: short writes, so a running backend isn't held up
            if any(n.values()):
                filled_days.append(str(day))
                for k in added:
                    added[k] += n[k]
    return {"days": filled_days, **added}


def main(argv: list[str] | None = None) -> None:
    ap = argparse.ArgumentParser(description="Top up the demo baby with realistic history (no reset).")
    ap.add_argument("--days", type=int, default=30, help="how many days back to fill (default 30)")
    ap.add_argument("--seed", type=int, default=7)
    args = ap.parse_args(argv)
    db = Database(get_settings())

    async def _run():
        try:
            return await fill(db, days=args.days, seed=args.seed)
        finally:
            await db.dispose()

    r = asyncio.run(_run())
    print(f"Added {r['readings']} readings, {r['detections']} detections and {r['care_logs']} care logs "
          f"over {len(r['days'])} days" + (f" ({r['days'][0]} .. {r['days'][-1]})" if r["days"] else " (nothing missing)"))


if __name__ == "__main__":
    main()
