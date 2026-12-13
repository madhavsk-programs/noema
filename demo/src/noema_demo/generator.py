"""Generates a realistic week of history for the demo baby ("Aarav", 7 months).

Everything is produced as contract envelopes, exactly what a real room phone and the
family app would send, so the backend, the engine's baseline and the Reasoner dataset
all see the same shapes as in production.

The pattern is deliberately consistent (so a personal baseline can be learned) with
day-to-day jitter:
  * night sleep ~20:30 to ~06:30 with two night feeds (~23:30, ~03:30)
  * naps ~09:30 (~1 h), ~13:00 (~1.5 h), ~16:45 (~35 min)
  * fussy period 17:00 to 19:00, tired crying before naps, hungry crying at night wakes
  * nanny (Sunita) logs on weekdays 09:00 to 18:00, parents otherwise

This is synthetic demo data, not real infant data.
"""

from __future__ import annotations

import random
import uuid
from dataclasses import dataclass, field
from datetime import date, datetime, time, timedelta
from zoneinfo import ZoneInfo

from noema_contract.models import (
    ActivityLog,
    BodyDetection,
    CareLogEnvelope,
    CoughDetection,
    CryDetection,
    CryReason,
    CryReasonHint,
    DetectionEnvelope,
    DiaperLog,
    FeedLog,
    GrowthLog,
    MedicineLog,
    Quality,
    Reading,
    ReadingEnvelope,
    SleepState,
    Source,
    StoolColor,
)

MINUTES = 24 * 60

# WHO Child Growth Standards, boys, median (P50) by month 0..7: weight kg, length cm, head cm.
WHO_BOYS_P50 = [
    (3.3, 49.9, 34.5), (4.5, 54.7, 37.3), (5.6, 58.4, 39.1), (6.4, 61.4, 40.5),
    (7.0, 63.9, 41.6), (7.5, 65.9, 42.6), (7.9, 67.6, 43.3), (8.3, 69.2, 44.0),
]

SOLIDS = ["ragi porridge", "mashed banana", "dal ka paani", "moong dal khichdi", "apple puree", "sweet potato mash"]


@dataclass
class People:
    baby_id: uuid.UUID
    device_id: uuid.UUID
    mom_id: uuid.UUID
    dad_id: uuid.UUID
    nanny_id: uuid.UUID


@dataclass
class DemoConfig:
    date_of_birth: date = date(2026, 5, 10)
    days: int = 7
    end_date: date | None = None  # last full day; default = yesterday
    seed: int = 42
    until_now: bool = True        # also generate today up to the current minute (realistic "last feed" etc.)
    timezone: str = "Asia/Kolkata"


@dataclass
class DemoWeek:
    readings: list[ReadingEnvelope] = field(default_factory=list)
    detections: list[DetectionEnvelope] = field(default_factory=list)
    care_logs: list[CareLogEnvelope] = field(default_factory=list)
    days: list[date] = field(default_factory=list)

    def all(self):
        return [*self.readings, *self.detections, *self.care_logs]


def _clip(x: float, lo: float = 0.0, hi: float = 1.0) -> float:
    return max(lo, min(hi, x))


def _m(hh: int, mm: int) -> int:
    return hh * 60 + mm


@dataclass
class _DayPlan:
    sleep: list[tuple[int, int, str]]  # (start_min, end_min, label) within the day, end exclusive
    night_wakes: list[int]            # minute of each night wake (crying + feed)


def _plan_day(rng: random.Random) -> _DayPlan:
    j = lambda sd: int(rng.gauss(0, sd))  # noqa: E731
    wake = _m(6, 30) + j(15)
    w3 = _m(3, 30) + j(25)
    w3_len = rng.randint(10, 20)
    naps = [
        (_m(9, 30) + j(12), rng.randint(50, 75), "nap1"),
        (_m(13, 0) + j(15), rng.randint(80, 110), "nap2"),
        (_m(16, 45) + j(10), rng.randint(25, 45), "nap3"),
    ]
    bed = _m(20, 30) + j(12)
    w23 = _m(23, 30) + j(20)
    w23_len = rng.randint(10, 20)
    sleep = [(0, w3, "night"), (w3 + w3_len, wake, "night")]
    sleep += [(s, s + d, label) for s, d, label in naps]
    sleep += [(bed, w23, "night"), (w23 + w23_len, MINUTES, "night")]
    return _DayPlan(sleep=sleep, night_wakes=[w3, w23])


def generate_week(people: People, cfg: DemoConfig | None = None) -> DemoWeek:
    cfg = cfg or DemoConfig()
    rng = random.Random(cfg.seed)
    tz = ZoneInfo(cfg.timezone)
    end = cfg.end_date or (datetime.now(tz).date() - timedelta(days=1))
    days = [end - timedelta(days=cfg.days - 1 - i) for i in range(cfg.days)]
    week = DemoWeek(days=days)
    for day in days:
        _generate_day(week, people, day, tz, rng)
    if cfg.until_now and cfg.end_date is None:
        now = datetime.now(tz)
        today = now.date()
        _generate_day(week, people, today, tz, rng)
        week.days.append(today)
        week.readings = [r for r in week.readings if r.payload.window_start <= now - timedelta(minutes=1)]
        week.detections = [d for d in week.detections if d.ts <= now]
        week.care_logs = [c for c in week.care_logs if c.payload.occurred_at <= now]
    _growth_logs(week, people, cfg, tz)
    return week


def _uid(rng: random.Random) -> uuid.UUID:
    return uuid.UUID(int=rng.getrandbits(128), version=4)


def _generate_day(week: DemoWeek, p: People, day: date, tz: ZoneInfo, rng: random.Random) -> None:
    plan = _plan_day(rng)
    midnight = datetime.combine(day, time(0, 0), tzinfo=tz)
    at = lambda minute: midnight + timedelta(minutes=minute)  # noqa: E731

    state = ["awake"] * MINUTES
    label = [""] * MINUTES
    for s, e, lab in plan.sleep:
        for m in range(max(0, s), min(MINUTES, e)):
            state[m], label[m] = "asleep", lab
    # stirring just before waking up from any sleep block
    for s, e, _ in plan.sleep:
        if e < MINUTES:
            for m in range(max(s, e - rng.randint(2, 5)), e):
                state[m] = "stirring"

    sleep_starts = sorted(s for s, _, _ in plan.sleep if s > 0)
    cry = [0.0] * MINUTES
    reason = [CryReason.unknown] * MINUTES
    for m in range(MINUTES):
        if state[m] != "awake":
            continue
        hour = m // 60
        p_cry, why = 0.025, rng.choice([CryReason.discomfort, CryReason.attention])
        if 17 <= hour < 19:
            p_cry, why = 0.11, rng.choice([CryReason.discomfort, CryReason.attention, CryReason.tired])
        if any(0 < s - m <= 15 for s in sleep_starts):
            p_cry, why = 0.13, CryReason.tired
        if rng.random() < p_cry:
            cry[m], reason[m] = rng.uniform(15, 50), why
    for w in plan.night_wakes:  # hungry crying at night wakes, until fed
        for m in range(w, min(MINUTES, w + rng.randint(2, 4))):
            cry[m], reason[m] = rng.uniform(40, 60), CryReason.hungry

    # adults: present most of the time the baby is awake, briefly at night wakes
    adult = [0.0] * MINUTES
    for m in range(MINUTES):
        if state[m] == "awake":
            adult[m] = 0.0 if rng.random() < 0.08 else _clip(rng.uniform(0.7, 1.0))
        else:
            adult[m] = _clip(rng.uniform(0.0, 0.1))
    for w in plan.night_wakes:
        for m in range(w, min(MINUTES, w + 20)):
            adult[m] = 1.0

    readings_day: list[ReadingEnvelope] = []
    for m in range(MINUTES):
        st, c = state[m], cry[m]
        hour = m // 60
        daylight = 6 <= hour < 19 or (hour == 19 and m % 60 < 30)
        asleep = st == "asleep"
        if asleep:
            movement = rng.gauss(0.04, 0.015)
        elif st == "stirring":
            movement = rng.gauss(0.16, 0.04)
        else:
            movement = rng.gauss(0.36, 0.09) + (0.3 if c else 0)
        light = (rng.uniform(30, 60) if asleep else rng.uniform(150, 260)) if daylight else rng.uniform(1, 5)
        noise = rng.gauss(72, 4) if c else (rng.gauss(33, 2) if asleep else rng.gauss(48, 4))
        cough = 1 if rng.random() < 0.0015 else 0
        readings_day.append(ReadingEnvelope(
            id=_uid(rng), baby_id=p.baby_id, device_id=p.device_id, source=Source.room, ts=at(m + 1),
            payload=Reading(
                window_start=at(m), cry_seconds=round(c, 1),
                cry_intensity=round(_clip(rng.gauss(0.75 if reason[m] == CryReason.hungry else 0.55, 0.1)), 2) if c else None,
                cough_count=cough, movement=round(_clip(movement), 3), sleep_state=SleepState(st),
                baby_in_view=1.0 if st != "awake" else round(_clip(rng.uniform(0.55, 0.95)), 2),
                baby_in_cot=1.0 if st != "awake" else round(_clip(rng.uniform(0.0, 0.4)), 2),
                adult_present=round(adult[m], 2), noise_db=round(noise, 1), light_lux=round(light, 1),
                breathing_rpm=round(rng.gauss(30, 2.5), 1) if asleep else None,
                quality=Quality(video=round(_clip(rng.gauss(0.92 if daylight else 0.66, 0.03)), 2),
                                audio=round(_clip(rng.gauss(0.95, 0.02)), 2)),
            ),
        ))
        if cough:
            week.detections.append(DetectionEnvelope(
                id=_uid(rng), baby_id=p.baby_id, device_id=p.device_id, source=Source.room,
                ts=at(m) + timedelta(seconds=rng.randint(0, 59)),
                payload=CoughDetection(confidence=round(rng.uniform(0.7, 0.95), 2)),
            ))
    week.readings.extend(readings_day)

    # cry episodes: consecutive crying minutes with >= 30 s total
    m = 0
    while m < MINUTES:
        if cry[m]:
            s = m
            while m < MINUTES and cry[m]:
                m += 1
            total = sum(cry[s:m])
            if total >= 30:
                hint = CryReasonHint(label=reason[s], confidence=round(rng.uniform(0.45, 0.8), 2))
                week.detections.append(DetectionEnvelope(
                    id=_uid(rng), baby_id=p.baby_id, device_id=p.device_id, source=Source.room, ts=at(s),
                    payload=CryDetection(phase="start", confidence=round(rng.uniform(0.85, 0.98), 2),
                                         intensity=round(_clip(rng.gauss(0.6, 0.12)), 2), reason_hint=hint)))
                week.detections.append(DetectionEnvelope(
                    id=_uid(rng), baby_id=p.baby_id, device_id=p.device_id, source=Source.room, ts=at(m),
                    payload=CryDetection(phase="end", confidence=round(rng.uniform(0.85, 0.98), 2),
                                         duration_s=round(total, 1), reason_hint=hint)))
        m += 1

    # sleep start / wake events at state transitions
    for m in range(1, MINUTES):
        was_asleep, now_asleep = state[m - 1] != "awake", state[m] != "awake"
        if was_asleep != now_asleep:
            week.detections.append(DetectionEnvelope(
                id=_uid(rng), baby_id=p.baby_id, device_id=p.device_id, source=Source.room, ts=at(m),
                payload=BodyDetection(what="sleep_start" if now_asleep else "wake",
                                      confidence=round(rng.uniform(0.8, 0.95), 2)),
            ))

    _care_logs_for_day(week, p, day, plan, at, rng)


def _care_logs_for_day(week, p: People, day: date, plan: _DayPlan, at, rng: random.Random) -> None:
    weekday = day.weekday() < 5

    def who(minute: int) -> uuid.UUID:
        if weekday and _m(9, 0) <= minute < _m(18, 0):
            return p.nanny_id
        return p.mom_id if rng.random() < 0.65 else p.dad_id

    def log(minute: int, payload_cls, **kw):
        minute = max(0, min(MINUTES - 1, minute))
        occurred = at(minute)
        week.care_logs.append(CareLogEnvelope(
            id=_uid(rng), baby_id=p.baby_id, source=Source.family,
            ts=occurred + timedelta(minutes=rng.randint(0, 6)),  # people log a few minutes later
            payload=payload_cls(occurred_at=occurred, logged_by=who(minute), **kw),
        ))

    j = lambda sd: int(rng.gauss(0, sd))  # noqa: E731
    for w in plan.night_wakes:
        log(w + rng.randint(3, 6), FeedLog, method="bottle", amount_ml=float(rng.choice([120, 130, 150])))
        log(w + rng.randint(12, 18), DiaperLog, wet=True, dirty=False)
    for hh, mm in [(7, 0), (10, 40), (14, 40), (17, 45), (20, 0)]:
        log(_m(hh, mm) + j(10), FeedLog, method="bottle", amount_ml=float(rng.choice([150, 160, 180, 200])))
    log(_m(12, 15) + j(10), FeedLog, method="solids", food=rng.choice(SOLIDS))

    dirty_slots = set(rng.sample(range(6), k=rng.choice([1, 2])))
    for i, (hh, mm) in enumerate([(6, 45), (9, 15), (11, 30), (14, 30), (17, 0), (20, 15)]):
        dirty = i in dirty_slots
        log(_m(hh, mm) + j(10), DiaperLog, wet=True, dirty=dirty,
            stool_color=rng.choice([StoolColor.yellow, StoolColor.brown]) if dirty else None)

    # Vitamin D3 drops every morning (one day of the week skipped, for the missed-dose story)
    skipped = day.toordinal() % 7 == 3
    log(_m(9, 0) + j(5), MedicineLog, medicine_name="Vitamin D3 drops", amount=400, unit="IU",
        status="skipped" if skipped else "given",
        note="Forgot in the morning rush" if skipped else None)

    log(_m(10, 50) + j(10), ActivityLog, activity="bath", duration_min=float(rng.randint(10, 15)))
    log(_m(15, 30) + j(15), ActivityLog, activity="tummy_time", duration_min=float(rng.randint(10, 20)))
    log(_m(17, 20) + j(10), ActivityLog, activity="outdoor", duration_min=float(rng.randint(20, 35)))


def _growth_logs(week: DemoWeek, p: People, cfg: DemoConfig, tz: ZoneInfo) -> None:
    rng = random.Random(cfg.seed + 1)
    last_day = week.days[-1]
    for month, (w, h, hc) in enumerate(WHO_BOYS_P50):
        y, mo = divmod(cfg.date_of_birth.month - 1 + month, 12)
        d = date(cfg.date_of_birth.year + y, mo + 1, min(cfg.date_of_birth.day, 28))
        if d > last_day:
            break
        occurred = datetime.combine(d, time(11, 0), tzinfo=tz)
        week.care_logs.append(CareLogEnvelope(
            id=_uid(rng), baby_id=p.baby_id, source=Source.doctor if month else Source.family, ts=occurred,
            payload=GrowthLog(occurred_at=occurred, logged_by=p.mom_id,
                              weight_kg=round(w * rng.uniform(0.97, 1.03), 2),
                              height_cm=round(h * rng.uniform(0.99, 1.01), 1),
                              head_cm=round(hc * rng.uniform(0.99, 1.01), 1),
                              note="Birth (hospital record)" if month == 0 else f"{month}-month check-up"),
        ))
