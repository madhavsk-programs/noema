"""NOEMA engine.

Every stored envelope passes through `on_envelope`. It returns the alerts the engine
decides to raise; ingest stores them, sends them live to the apps and pushes them.

Phase 1 (this file): direct rules.
  * cry start                      -> "watch" alert ("started crying")
  * crying in >= 3 of the last 5 min -> "urgent" alert; mentions if no adult is in the room
  * safety detections (danger zone, out of cot, baby alone, unknown adult, hazard object,
    dangerous sound, face covered / face down, no motion) -> urgent / emergency alerts
  * device health (camera blocked, battery low, unplugged, overheating, storage low)
Each rule has a cool-down so the same alert is not repeated while it is still open.
Low-confidence detections are downgraded one level and say they are unsure.

Phase 4 replaces the crying rules with the personal baseline, combined signals and
calibrated confidence.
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
    DetectionEnvelope,
    Envelope,
    ReadingEnvelope,
    Severity,
    Source,
)

from . import models as m

COOLDOWN = {
    "cry_started": timedelta(minutes=10),
    "cry_persistent": timedelta(minutes=10),
    "safety": timedelta(minutes=2),
    "device": timedelta(minutes=30),
    "room": timedelta(minutes=60),
}

_ORDER = [Severity.info, Severity.watch, Severity.urgent, Severity.emergency]


def _to_utc(dt: datetime) -> datetime:
    from .ingest import to_utc

    return to_utc(dt)


def confidence_of(score: float) -> Confidence:
    level = ConfidenceLevel.high if score >= 0.8 else ConfidenceLevel.medium if score >= 0.6 else ConfidenceLevel.low
    return Confidence(level=level, score=round(score, 2))


def _downgrade(sev: Severity) -> Severity:
    i = _ORDER.index(sev)
    return _ORDER[max(1, i - 1)] if sev != Severity.emergency else Severity.urgent


@dataclass
class Rule:
    key: str            # dedupe key, stored as the alert's category suffix
    category: str
    severity: Severity
    title: str          # may contain {name}
    message: str        # may contain {name}
    action: str
    cooldown: str


# Safety and device detections -> alert template. Key: (kind, what/transition/label).
DETECTION_RULES: dict[tuple[str, str], Rule] = {
    ("zone", "enter"): Rule("zone_enter", "safety", Severity.urgent, "{name} is in the {zone} zone",
                            "{name} moved into the {zone} danger zone.", "Check on {name} now.", "safety"),
    ("presence", "out_of_cot"): Rule("out_of_cot", "safety", Severity.urgent, "{name} is out of the cot",
                                     "{name} has left the cot area.", "Check on {name} now.", "safety"),
    ("presence", "out_of_view"): Rule("out_of_view", "safety", Severity.urgent, "Can't see {name}",
                                      "{name} has moved out of the camera's view.", "Check where {name} is.", "safety"),
    ("presence", "baby_alone"): Rule("baby_alone", "safety", Severity.urgent, "{name} is alone",
                                     "{name} is awake and no adult has been in the room for {alone}.",
                                     "Someone should go to {name}.", "safety"),
    ("unknown_adult", "*"): Rule("unknown_adult", "safety", Severity.urgent, "Unknown adult near {name}",
                                 "An adult who isn't a registered caregiver is in the room.",
                                 "Look at the live view and check who it is.", "safety"),
    ("hazard_object", "*"): Rule("hazard_object", "safety", Severity.urgent, "Dangerous object near {name}",
                                 "A {label} is close to {name}.", "Move it out of reach.", "safety"),
    ("dangerous_sound", "smoke_alarm"): Rule("smoke_alarm", "safety", Severity.emergency, "Smoke alarm in {name}'s room",
                                             "A smoke alarm is sounding near {name}.", "Go to {name} immediately.", "safety"),
    ("dangerous_sound", "*"): Rule("dangerous_sound", "safety", Severity.urgent, "Loud sound near {name}",
                                   "A {label} sound was heard in {name}'s room.", "Check on {name}.", "safety"),
    ("body", "face_covered"): Rule("face_covered", "safety", Severity.emergency, "{name}'s face is covered",
                                   "Something seems to be covering {name}'s face.", "Check on {name} immediately.", "safety"),
    ("body", "face_down"): Rule("face_down", "safety", Severity.urgent, "{name} is sleeping face down",
                                "{name} seems to have rolled onto the tummy while asleep.", "Check on {name}.", "safety"),
    ("body", "no_motion"): Rule("no_motion", "safety", Severity.emergency, "No movement seen from {name}",
                                "No breathing movement was seen for a while.", "Check on {name} immediately.", "safety"),
    ("room_condition", "too_noisy"): Rule("too_noisy", "room", Severity.watch, "{name}'s room is noisy",
                                          "It has been loud ({value}) while {name} sleeps.",
                                          "Close the door or lower the TV.", "room"),
    ("room_condition", "too_bright"): Rule("too_bright", "room", Severity.watch, "{name}'s room is bright",
                                           "The room is bright ({value}) during sleep.", "Draw the curtains or dim the lights.", "room"),
    ("room_condition", "*"): Rule("room_condition", "room", Severity.watch, "Check {name}'s room",
                                  "Room conditions are not ideal for sleep ({value}).", "Check the room.", "room"),
    ("device_health", "camera_blocked"): Rule("camera_blocked", "device", Severity.urgent, "Room camera is blocked",
                                              "The nursery phone can't see anything. NOEMA can't watch {name} right now.",
                                              "Check the room phone's camera.", "device"),
    ("device_health", "battery_low"): Rule("battery_low", "device", Severity.watch, "Room phone battery low",
                                           "The nursery phone's battery is at {battery}.", "Plug in the room phone.", "device"),
    ("device_health", "unplugged"): Rule("unplugged", "device", Severity.watch, "Room phone unplugged",
                                         "The nursery phone is running on battery.", "Plug in the room phone.", "device"),
    ("device_health", "overheating"): Rule("overheating", "device", Severity.watch, "Room phone is hot",
                                           "The nursery phone is overheating ({temp}).", "Move it out of the sun or remove its case.", "device"),
    ("device_health", "storage_low"): Rule("storage_low", "device", Severity.watch, "Room phone storage low",
                                           "Rewind may stop recording soon.", "Free some space on the room phone.", "device"),
}


async def on_envelope(session: AsyncSession, env: Envelope) -> list[AlertEnvelope]:
    if isinstance(env, DetectionEnvelope):
        return await _on_detection(session, env)
    if isinstance(env, ReadingEnvelope):
        return await _on_reading(session, env)
    return []


async def _baby_name(session: AsyncSession, baby_id) -> str:
    baby = await session.get(m.Baby, baby_id)
    return baby.name if baby else "Baby"


async def _recently_alerted(session: AsyncSession, baby_id, key: str, ts: datetime, window: timedelta) -> bool:
    """True if an alert with this key was raised within `window` and is not resolved."""
    since = _to_utc(ts) - window
    row = await session.execute(
        select(m.Alert.id).where(
            m.Alert.baby_id == baby_id, m.Alert.category.like(f"%:{key}"),
            m.Alert.ts >= since, m.Alert.status != "resolved",
        ).limit(1)
    )
    return row.first() is not None


def _make(env: Envelope, rule_key: str, category: str, severity: Severity, title: str, message: str,
          reasons: list[AlertReason], conf: Confidence, action: str, source_ids,
          snapshot_id=None, clip_id=None) -> AlertEnvelope:
    if conf.level == ConfidenceLevel.low:
        severity = _downgrade(severity)
        message += " NOEMA isn't sure about this."
    return AlertEnvelope(
        baby_id=env.baby_id, device_id=env.device_id, source=Source.engine, ts=env.ts,
        payload=Alert(
            severity=severity, category=f"{category}:{rule_key}", title=title, message=message,
            reasons=reasons, confidence=conf, recommended_action=action, source_event_ids=list(source_ids),
            snapshot_id=snapshot_id, clip_id=clip_id,
        ),
    )


async def _on_detection(session: AsyncSession, env: DetectionEnvelope) -> list[AlertEnvelope]:
    p = env.payload
    name = await _baby_name(session, env.baby_id)

    if p.kind == "cry":
        if p.phase != "start" or await _recently_alerted(session, env.baby_id, "cry_started", env.ts, COOLDOWN["cry_started"]):
            return []
        reasons = [AlertReason(signal="crying", observed="started just now", weight=1.0)]
        if p.reason_hint and p.reason_hint.label != "unknown":
            reasons.append(AlertReason(signal="likely reason", observed=f"{p.reason_hint.label.value} "
                                       f"({round(p.reason_hint.confidence * 100)}% sure)", weight=0.3))
        return [_make(env, "cry_started", "crying", Severity.watch, f"{name} started crying",
                      f"{name} started crying.", reasons, confidence_of(p.confidence),
                      f"NOEMA will tell you if {name} keeps crying.", [env.id],
                      snapshot_id=p.snapshot_id, clip_id=p.clip_id)]

    sub = getattr(p, "what", None) or getattr(p, "transition", None) or getattr(p, "label", None) or "*"
    rule = DETECTION_RULES.get((p.kind, sub)) or DETECTION_RULES.get((p.kind, "*"))
    if rule is None:
        return []
    if p.kind == "zone" and p.zone_kind != "danger":
        return []
    if await _recently_alerted(session, env.baby_id, rule.key, env.ts, COOLDOWN[rule.cooldown]):
        return []

    fields = {
        "name": name,
        "zone": getattr(p, "zone_name", ""),
        "label": str(getattr(p, "label", "")).replace("_", " "),
        "alone": f"{round((getattr(p, 'alone_seconds', 0) or 0) / 60)} min" if getattr(p, "alone_seconds", None) else "a while",
        "battery": f"{round(p.battery_pct)}%" if getattr(p, "battery_pct", None) is not None else "a low level",
        "temp": f"{round(p.temperature_c)}°C" if getattr(p, "temperature_c", None) is not None else "hot",
        "value": f"{round(p.value)} {p.unit}" if getattr(p, "value", None) is not None else "",
    }
    observed = rule.message.format(**fields)
    return [_make(env, rule.key, rule.category, rule.severity, rule.title.format(**fields), observed,
                  [AlertReason(signal=p.kind.replace("_", " "), observed=observed, weight=1.0)],
                  confidence_of(p.confidence), rule.action.format(**fields), [env.id],
                  snapshot_id=p.snapshot_id, clip_id=p.clip_id)]


async def _on_reading(session: AsyncSession, env: ReadingEnvelope) -> list[AlertEnvelope]:
    p = env.payload
    if p.cry_seconds < 10:
        return []
    start = _to_utc(p.window_start) - timedelta(minutes=4)
    rows = (await session.execute(
        select(m.Reading).where(
            m.Reading.baby_id == env.baby_id, m.Reading.device_id == env.device_id,
            m.Reading.ts >= start, m.Reading.ts <= _to_utc(p.window_start),
        )
    )).scalars().all()
    crying_minutes = sum(1 for r in rows if r.cry_seconds >= 10)
    if crying_minutes < 3:
        return []
    if await _recently_alerted(session, env.baby_id, "cry_persistent", env.ts, COOLDOWN["cry_persistent"]):
        return []

    name = await _baby_name(session, env.baby_id)
    total_min = sum(r.cry_seconds for r in rows) / 60
    adult = sum(r.adult_present for r in rows) / len(rows)
    quality = min(r.audio_quality for r in rows)
    reasons = [AlertReason(signal="crying", observed=f"{total_min:.0f} of the last {len(rows)} minutes", weight=0.7)]
    message = f"{name} has been crying for about {max(1, round(total_min))} minutes"
    severity = Severity.urgent
    if adult < 0.2:
        reasons.append(AlertReason(signal="adult in room", observed=f"no one has been with {name}", weight=0.3))
        message += " and no one seems to be in the room"
    message += "."
    return [_make(env, "cry_persistent", "crying", severity, f"{name} keeps crying", message, reasons,
                  confidence_of(0.6 + 0.35 * quality), f"Please check on {name}.", [])]
