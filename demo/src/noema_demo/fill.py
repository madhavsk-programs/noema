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


# ------------------------------------------------------------------ medical history (the story for the doctor)

NS = uuid.UUID("6f1d3c52-6a0e-4c35-9a4c-6e6f656d6131")  # fixed namespace: the same ids on every run


def _id(*parts) -> uuid.UUID:
    return uuid.uuid5(NS, "|".join(str(x) for x in parts))


async def medical_history(s, p: People, today: date, tz: ZoneInfo) -> dict:
    """An ear infection with an antibiotic course (3 weeks ago), teething this week, and past alerts.
    The cold ten days back comes with the daily fill. Safe to run again (fixed ids)."""
    from noema_backend.health import make_alert
    from noema_contract.models import AlertReason, AlertStatus, CryReason, CryReasonHint, CryDetection, Severity

    at = lambda d, hh, mm: datetime.combine(d, time(hh, mm), tzinfo=tz)  # noqa: E731
    added = {"care_logs": 0, "detections": 0, "alerts": 0, "medicines": 0}

    async def put(env, key):
        if await store(s, env):
            added[key] += 1

    def log(key, when, payload_cls, by, **kw):
        return CareLogEnvelope(id=_id("log", key), baby_id=p.baby_id, source=Source.family, ts=when + timedelta(minutes=4),
                               payload=payload_cls(occurred_at=when, logged_by=by, **kw))

    # Vitamin D3 every morning since birth: its schedule covers the whole filled history.
    vit = (await s.execute(select(m.Medicine).where(m.Medicine.baby_id == p.baby_id, m.Medicine.name == "Vitamin D3 drops"))).scalar_one_or_none()
    if vit is not None:
        for sched in (await s.execute(select(m.DoseSchedule).where(m.DoseSchedule.medicine_id == vit.id))).scalars():
            if sched.start_date > today - timedelta(days=90):
                sched.start_date = today - timedelta(days=90)

    # Ear infection: fever from the evening of day 0, seen by the doctor on day 1, Amoxicillin twice a day for 7 days.
    ear = today - timedelta(days=24)
    amox = (await s.execute(select(m.Medicine).where(m.Medicine.baby_id == p.baby_id, m.Medicine.name == "Amoxicillin 125"))).scalar_one_or_none()
    if amox is None:
        amox = m.Medicine(id=_id("med", "amox"), baby_id=p.baby_id, name="Amoxicillin 125", ingredient="amoxicillin",
                          strength="125 mg/5 ml", form="syrup", measure="syringe",
                          instructions="Twice a day after a feed, for 7 days. Finish the whole course.",
                          status="approved", source="prescription_scan", approved_by=p.mom_id,
                          check=[{"level": "ok", "message": "Within the usual range for an ear infection at this weight: "
                                  "about 40 mg per kg a day, in two doses."}])
        s.add(amox)
        await s.flush()
        for hhmm in ("08:00", "20:00"):
            s.add(m.DoseSchedule(id=_id("sched", "amox", hhmm), medicine_id=amox.id, time_of_day=hhmm, amount=4, unit="ml",
                                 start_date=ear + timedelta(days=1), end_date=ear + timedelta(days=7)))
        added["medicines"] += 1
    temps = [(0, 19, 30, 38.4, p.mom_id, "Pulling at his right ear, very fussy"), (0, 23, 50, 38.6, p.dad_id, None),
             (1, 7, 40, 38.3, p.mom_id, None), (1, 21, 0, 37.9, p.mom_id, None), (2, 8, 10, 37.6, p.nanny_id, None),
             (3, 8, 0, 37.2, p.mom_id, "Much better, feeding well again"), (5, 9, 0, 36.8, p.mom_id, None)]
    for i, (dd, hh, mm, c, by, note) in enumerate(temps):
        await put(log(("ear-temp", i), at(ear + timedelta(days=dd), hh, mm), TemperatureLog, by, celsius=c, method="armpit", note=note), "care_logs")
    await put(log("ear-sym-fever", at(ear, 19, 35), SymptomLog, p.mom_id, symptom="fever", note="Fever and tugging the right ear"), "care_logs")
    await put(log("ear-visit", at(ear + timedelta(days=1), 11, 30), SymptomLog, p.mom_id, symptom="other",
                  note="Seen by Dr. Ananya Mehta: right ear infection (otitis media). Amoxicillin for 7 days, "
                       "Calpol if above 38.5 °C. Review if fever lasts beyond 3 days."), "care_logs")
    for i, (dd, hh, mm) in enumerate([(0, 23, 55), (1, 7, 45)]):
        await put(log(("ear-calpol", i), at(ear + timedelta(days=dd), hh, mm), MedicineLog, p.dad_id if dd == 0 else p.mom_id,
                      medicine_name="Calpol 120", amount=4, unit="ml", note="For fever above 38.5 °C"), "care_logs")
    for d in range(1, 8):  # 14 doses: one missed (day 4 evening), one spat out and given again
        day = ear + timedelta(days=d)
        for hh in (8, 20):
            if d == 4 and hh == 20:
                continue
            by = p.nanny_id if hh == 8 and day.weekday() < 5 else p.mom_id
            note = "Spat some out, gave the rest after his feed" if (d, hh) == (2, 8) else None
            await put(log(("amox", d, hh), at(day, hh, 5 + d % 7), MedicineLog, by, medicine_name="Amoxicillin 125",
                          medicine_id=amox.id, amount=4, unit="ml", note=note), "care_logs")
    for dd, hh, mm in [(0, 22, 40), (1, 1, 20), (1, 3, 5), (1, 15, 30), (2, 2, 10)]:  # crying in pain, mostly lying down
        when = at(ear + timedelta(days=dd), hh, mm)
        hint = CryReasonHint(label=CryReason.pain, confidence=0.72)
        await put(DetectionEnvelope(id=_id("ear-cry", dd, hh, mm, "s"), baby_id=p.baby_id, device_id=p.device_id, source=Source.room,
                                    ts=when, payload=CryDetection(phase="start", confidence=0.93, intensity=0.82, reason_hint=hint)), "detections")
        await put(DetectionEnvelope(id=_id("ear-cry", dd, hh, mm, "e"), baby_id=p.baby_id, device_id=p.device_id, source=Source.room,
                                    ts=when + timedelta(minutes=9), payload=CryDetection(phase="end", confidence=0.93, duration_s=410,
                                                                                         reason_hint=hint)), "detections")

    # Teething this week: night-time pain cries, drooling, one dose of Calpol.
    for dd in range(5):
        day = today - timedelta(days=4 - dd)
        for k, (hh, mm) in enumerate([(1, 40 + dd), (3, 15 + 2 * dd)][: 1 + dd % 2]):
            when = at(day, hh, mm)
            if when > datetime.now(tz):
                continue
            hint = CryReasonHint(label=CryReason.pain, confidence=0.61)
            await put(DetectionEnvelope(id=_id("teeth-cry", day, k, "s"), baby_id=p.baby_id, device_id=p.device_id, source=Source.room,
                                        ts=when, payload=CryDetection(phase="start", confidence=0.9, intensity=0.7, reason_hint=hint)), "detections")
            await put(DetectionEnvelope(id=_id("teeth-cry", day, k, "e"), baby_id=p.baby_id, device_id=p.device_id, source=Source.room,
                                        ts=when + timedelta(minutes=6), payload=CryDetection(phase="end", confidence=0.9, duration_s=300,
                                                                                             reason_hint=hint)), "detections")
    await put(log("teeth-sym", at(today - timedelta(days=4), 10, 20), SymptomLog, p.nanny_id, symptom="other",
                  note="Drooling a lot and chewing everything: first tooth coming (lower front)"), "care_logs")
    await put(log("teeth-calpol", at(today - timedelta(days=2), 2, 30), MedicineLog, p.mom_id, medicine_name="Calpol 120",
                  amount=4, unit="ml", note="Teething pain, couldn't settle"), "care_logs")
    await put(log("teeth-temp", at(today - timedelta(days=2), 2, 20), TemperatureLog, p.mom_id, celsius=37.4, method="armpit",
                  note="Slightly warm, teething"), "care_logs")

    # Alerts NOEMA raised in the past, already dealt with.
    past = [
        (at(ear, 19, 31), Severity.urgent, "health:fever", "Fever in Aarav", "38.4 °C and pulling at his ear.",
         [AlertReason(signal="temperature", observed="38.4 °C (armpit)", usual="36.5-37.5 °C")], "Give Calpol if above 38.5 °C; call the doctor if it lasts.", "resolved"),
        (at(ear + timedelta(days=4), 22, 35), Severity.watch, "medicine:missed", "Evening Amoxicillin not given",
         "The 8:00 pm dose of Amoxicillin 125 hasn't been logged.", [AlertReason(signal="medicine", observed="not logged by 10:30 pm")],
         "Give it now unless the next dose is close.", "acknowledged"),
        (at(today - timedelta(days=6), 14, 12), Severity.urgent, "safety:baby_alone", "Aarav is alone in the room",
         "No adult has been in the room for 5 minutes while Aarav is awake.", [AlertReason(signal="presence", observed="5 min without an adult")],
         "Go to Aarav.", "resolved"),
        (at(today - timedelta(days=3), 2, 5), Severity.watch, "pattern:night_crying", "More night crying than usual",
         "Aarav cried 14 minutes after midnight, usually about 4.", [AlertReason(signal="crying", observed="14 min after midnight", usual="about 4 min")],
         "Teething is likely; check his gums and temperature.", "acknowledged"),
    ]
    for i, (ts, sev, cat, title, msg, reasons, action, status) in enumerate(past):
        env = make_alert(p.baby_id, ts, sev, cat, title, msg, reasons, action, 0.8)
        env = env.model_copy(update={"id": _id("alert-env", i),
                                     "payload": env.payload.model_copy(update={"alert_id": _id("alert", i), "status": AlertStatus(status)})})
        await put(env, "alerts")
    await s.commit()
    return added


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
        history = await medical_history(s, p, today, tz)
    return {"days": filled_days, **added, "history": history}


def main(argv: list[str] | None = None) -> None:
    ap = argparse.ArgumentParser(description="Top up the demo baby with realistic history (no reset).")
    ap.add_argument("--days", type=int, default=60, help="how many days back to fill (default 60)")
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
    h = r["history"]
    print(f"Medical history: {h['care_logs']} health logs, {h['detections']} cry events, {h['alerts']} past alerts, "
          f"{h['medicines']} medicine added")


if __name__ == "__main__":
    main()
