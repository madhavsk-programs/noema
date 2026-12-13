"""Is this unusual *for this baby*? The last 15 minutes against their personal baseline.

Signals, each compared with the same hour on past days (median and robust spread):
  * crying minutes per hour          -> unusual if well above this baby's usual for the hour
  * movement while awake             -> restless compared with usual
  * awake when usually asleep        -> e.g. awake at 3 am on a usual sleeping hour
  * missed nap                       -> past a usual nap time with no sleep
Unusual crying is the trigger; the other signals add reasons and confidence. Signals are
combined into ONE alert with what was observed vs usual. Confidence depends on how many
signals agree, how much history there is, and how clearly the room phone can see and hear.
"""

from __future__ import annotations

from dataclasses import dataclass
from datetime import datetime, timedelta

from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from noema_contract.models import (
    Alert,
    AlertEnvelope,
    AlertReason,
    Confidence,
    ConfidenceLevel,
    ReadingEnvelope,
    Severity,
    Source,
)

from . import models as m
from .baseline import Baseline, fmt_hour, get_baseline, tz

WINDOW_MIN = 15


@dataclass
class Assessment:
    cry_rate: float               # minutes per hour over the window
    usual_cry: float | None
    cry_unusual: bool
    cry_expected: bool            # crying, but within this baby's usual for the hour
    reasons: list[AlertReason]
    parts: list[str]              # short phrases for the message
    since: datetime | None
    video_quality: float
    audio_quality: float
    blocked: bool


async def window(session: AsyncSession, env: ReadingEnvelope, minutes: int = WINDOW_MIN) -> list[m.Reading]:
    from .ingest import to_utc

    end = to_utc(env.payload.window_start)
    return (await session.execute(
        select(m.Reading).where(
            m.Reading.baby_id == env.baby_id, m.Reading.device_id == env.device_id,
            m.Reading.ts > end - timedelta(minutes=minutes), m.Reading.ts <= end,
        ).order_by(m.Reading.ts)
    )).scalars().all()


def assess(rows: list[m.Reading], b: Baseline, now_local: datetime, name: str) -> Assessment | None:
    from .ingest import to_utc

    if not rows:
        return None
    hour = now_local.hour
    n = len(rows)
    cry_min = sum(r.cry_seconds for r in rows) / 60
    cry_rate = cry_min * 60 / n
    stat = b.cry_per_hour.get(hour)
    usual = stat.median if stat else None
    high = stat.high(3.0, floor=1.0) if stat else 4.0
    cry_unusual = cry_rate >= max(4.0, 2 * (usual or 0)) and cry_rate > high
    cry_expected = cry_min > 0 and not cry_unusual
    reasons: list[AlertReason] = []
    parts: list[str] = []
    since = next((to_utc(r.ts) for r in rows if r.cry_seconds >= 10), None)

    if cry_unusual:
        times = f"about {cry_rate / usual:.0f}× {name}'s usual" if usual and usual >= 0.5 else "far more than usual"
        reasons.append(AlertReason(signal="crying", observed=f"{cry_rate:.0f} min/hour",
                                   usual=f"{usual:.1f} min/hour at this time" if usual is not None else None, weight=0.55))
        parts.append(f"crying {times} for this time")

    awake = [r for r in rows if r.sleep_state == "awake"]
    mstat = b.movement_awake.get(hour)
    if awake and mstat:
        mv = sum(r.movement for r in awake) / len(awake)
        if mv > mstat.high(3.0, floor=0.05) and mv > 1.5 * mstat.median:
            reasons.append(AlertReason(signal="movement", observed=f"{mv / max(mstat.median, 0.01):.1f}× usual",
                                       usual="calmer at this time", weight=0.2))
            parts.append("moving more than usual")

    asleep_share = b.asleep_share.get(hour, 0.0)
    if asleep_share >= 0.7 and len(awake) >= 0.8 * n:
        reasons.append(AlertReason(signal="sleep", observed="awake",
                                   usual=f"asleep {asleep_share:.0%} of the time at this hour", weight=0.15))
        parts.append("awake at a usual sleeping time")

    h_now = hour + now_local.minute / 60
    for nap in b.nap_starts:
        if nap + 0.75 <= h_now <= nap + 2.0 and not any(r.sleep_state == "asleep" for r in rows):
            reasons.append(AlertReason(signal="nap", observed="no nap yet", usual=f"usually naps around {fmt_hour(nap)}",
                                       weight=0.15))
            parts.append(f"missed the usual {fmt_hour(nap)} nap")
            break

    vq = sum(r.video_quality for r in rows) / n
    aq = sum(r.audio_quality for r in rows) / n
    blocked = sum(1 for r in rows[-5:] if r.camera_blocked) >= 3 or rows[-1].video_quality < 0.3
    return Assessment(cry_rate, usual, cry_unusual, cry_expected, reasons, parts, since, vq, aq, blocked)


def confidence(a: Assessment, b: Baseline) -> Confidence:
    agreeing = len(a.reasons)
    score = 0.45 + 0.12 * (agreeing - 1) + 0.15 * min(1.0, b.days / 7)
    score *= min(1.0, 0.4 + a.audio_quality)          # crying is heard: audio matters most
    if a.blocked:
        score = min(score, 0.4)
    score = max(0.05, min(0.95, score))
    level = ConfidenceLevel.high if score >= 0.75 else ConfidenceLevel.medium if score >= 0.55 else ConfidenceLevel.low
    return Confidence(level=level, score=round(score, 2))


async def evaluate(session: AsyncSession, env: ReadingEnvelope, name: str) -> tuple[Assessment | None, AlertEnvelope | None]:
    """Returns the assessment (for other rules) and, if warranted, the combined pattern alert."""
    from .ingest import to_utc

    b = await get_baseline(session, env.baby_id, env.ts)
    if not b.ready:
        return None, None
    rows = await window(session, env)
    now_local = to_utc(env.payload.window_start).astimezone(tz())
    a = assess(rows, b, now_local, name)
    if a is None or not a.cry_unusual:
        return a, None
    conf = confidence(a, b)
    since = f" since {fmt_hour(a.since.astimezone(tz()).hour + a.since.astimezone(tz()).minute / 60)}" if a.since else ""
    if a.blocked:
        title = f"Unsure what's happening with {name}"
        message = (f"Crying is unusual for this time{since}, but the camera can't see clearly, so NOEMA can't tell more. "
                   f"Please check on {name}.")
        severity = Severity.watch
        a.reasons.append(AlertReason(signal="camera", observed="blocked or too dark", weight=0.0))
    else:
        title = f"Unusual for {name}"
        message = f"Unusual for {name}: " + ", ".join(a.parts) + f"{since}. Please check on {name}."
        severity = Severity.urgent if len(a.reasons) >= 2 or a.cry_rate >= 10 else Severity.watch
    alert = AlertEnvelope(
        baby_id=env.baby_id, device_id=env.device_id, source=Source.engine, ts=env.ts,
        payload=Alert(severity=severity, category="pattern:unusual", title=title, message=message,
                      reasons=a.reasons, confidence=conf, recommended_action=f"Check on {name}."),
    )
    return a, alert

