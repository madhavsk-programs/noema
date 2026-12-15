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
    AlertUpdate,
    AlertUpdateEnvelope,
    CareLogEnvelope,
    CommandEnvelope,
    DeviceSettings,
    PlaySound,
    Confidence,
    ConfidenceLevel,
    DetectionEnvelope,
    Envelope,
    ReadingEnvelope,
    Severity,
    Source,
)

from . import models as m
from .timing import Waits
from . import patterns
from .baseline import get_baseline
from .context import cry_context

COOLDOWN = Waits({
    "cry_started": timedelta(minutes=10),
    "cry_persistent": timedelta(minutes=10),
    "safety": timedelta(minutes=2),
    "device": timedelta(minutes=30),
    "room": timedelta(minutes=60),
    "pain": timedelta(minutes=15),
    "pattern": timedelta(minutes=30),
    "fussy_usual": timedelta(minutes=60),
    "soothe": timedelta(minutes=20),
})

VISUAL_KINDS = {"zone", "presence", "hazard_object", "unknown_adult", "body"}
SOUND_KINDS = {"cry", "cough", "dangerous_sound"}

# A detection that means an earlier alert is over -> that alert is resolved automatically.
RESOLVES: dict[tuple[str, str], str] = {
    ("presence", "back_in_view"): "out_of_view",
    ("presence", "in_cot"): "out_of_cot",
    ("presence", "adult_returned"): "baby_alone",
    ("device_health", "camera_ok"): "camera_blocked",
    ("zone", "exit"): "zone_enter",
    ("body", "face_visible"): "face_covered",
}

PAIN_SIGN_WORDS = {
    "face": "brow lowered, eyes squeezed or mouth stretched",
    "cry": "strong, continuous crying",
    "activity": "restless, tense movement",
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
    ("body", "breathing_irregular"): Rule("breathing_irregular", "safety", Severity.urgent,
                                          "{name}'s breathing pattern looks unusual",
                                          "Chest movement during sleep was irregular ({rpm}). Camera estimates can be wrong.",
                                          "Check on {name}.", "safety"),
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


async def on_envelope(session: AsyncSession, env: Envelope) -> list[AlertEnvelope | AlertUpdateEnvelope | CommandEnvelope]:
    if isinstance(env, DetectionEnvelope):
        out = await _on_detection(session, env)
    elif isinstance(env, ReadingEnvelope):
        out = await _on_reading(session, env)
    elif isinstance(env, CareLogEnvelope):
        from . import health, medicines, routine

        out = routine.care_log_alerts(env, await _baby_name(session, env.baby_id))
        out += await routine.resolve_missed(session, env)
        out += await health.care_log_alerts(session, env)
        out += await medicines.on_care_log(session, env)
    else:
        return []
    for e in out:
        if isinstance(e, AlertEnvelope):
            await _apply_feedback(session, e)
    return out


async def _settings(session: AsyncSession, baby_id) -> DeviceSettings:
    baby = await session.get(m.Baby, baby_id)
    return DeviceSettings.model_validate((baby.settings if baby else None) or {})


async def _quality(session: AsyncSession, env: DetectionEnvelope) -> float:
    """How well the room phone could see/hear in the last minutes (0..1). Poor -> less confident."""
    kind = env.payload.kind
    if kind not in VISUAL_KINDS and kind not in SOUND_KINDS:
        return 1.0
    row = (await session.execute(
        select(m.Reading.video_quality, m.Reading.audio_quality, m.Reading.camera_blocked).where(
            m.Reading.baby_id == env.baby_id, m.Reading.device_id == env.device_id,
            m.Reading.ts >= _to_utc(env.ts) - timedelta(minutes=3),
        ).order_by(m.Reading.ts.desc()).limit(1)
    )).first()
    if row is None:
        return 1.0
    video, audio, blocked = row
    q = audio if kind in SOUND_KINDS else (0.1 if blocked else video)
    return max(0.3, min(1.0, q / 0.8))


async def _apply_feedback(session: AsyncSession, alert: AlertEnvelope) -> None:
    """Learn from 👍/👎: if this kind of alert was marked not useful (net 2+ times in 14 days),
    send it more quietly from now on. Emergencies are never quietened."""
    a = alert.payload
    if a.severity in (Severity.emergency, Severity.info):
        return
    since = _to_utc(alert.ts) - timedelta(days=14)
    rows = (await session.execute(
        select(m.AlertAction.action).join(m.Alert, m.Alert.id == m.AlertAction.alert_id).where(
            m.Alert.baby_id == alert.baby_id, m.Alert.category == a.category, m.AlertAction.ts >= since,
            m.AlertAction.action.in_(["feedback_useful", "feedback_not_useful"]),
        )
    )).scalars().all()
    net = rows.count("feedback_not_useful") - rows.count("feedback_useful")
    if net >= 2:
        a.severity = _downgrade(a.severity) if a.severity != Severity.watch else Severity.info
        a.reasons.append(AlertReason(signal="your feedback",
                                     observed=f"marked not useful {rows.count('feedback_not_useful')} times, so this is quieter now",
                                     weight=0.0))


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
    q = await _quality(session, env)

    if p.kind == "cry":
        if p.phase != "start" or await _recently_alerted(session, env.baby_id, "cry_started", env.ts, COOLDOWN["cry_started"]):
            return []
        reasons = [AlertReason(signal="crying", observed="started just now", weight=1.0)]
        if p.reason_hint and p.reason_hint.label != "unknown":
            reasons.append(AlertReason(signal="sound of the cry", observed=f"{p.reason_hint.label.value} "
                                       f"({round(p.reason_hint.confidence * 100)}% sure)", weight=0.3))
        context, maybe = await _context_reasons(session, env)
        reasons += context
        # With a personal baseline, a single cry is only noted; the pattern rule decides if it's unusual.
        baseline_ready = (await get_baseline(session, env.baby_id, env.ts)).ready
        return [_make(env, "cry_started", "crying", Severity.info if baseline_ready else Severity.watch,
                      f"{name} started crying",
                      f"{name} started crying.{maybe}", reasons, confidence_of(p.confidence * q),
                      f"NOEMA will tell you if {name} keeps crying.", [env.id],
                      snapshot_id=p.snapshot_id, clip_id=p.clip_id)]

    sub = getattr(p, "what", None) or getattr(p, "transition", None) or getattr(p, "label", None) or "*"
    if (resolves := RESOLVES.get((p.kind, sub))) is not None:
        return await _resolve(session, env, resolves)
    if p.kind == "body" and sub == "pain_signs":
        return await _pain(session, env, name, q)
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
        "rpm": f"about {round(p.breathing_rpm)} breaths a minute" if getattr(p, "breathing_rpm", None) else "unclear",
    }
    observed = rule.message.format(**fields)
    return [_make(env, rule.key, rule.category, rule.severity, rule.title.format(**fields), observed,
                  [AlertReason(signal=p.kind.replace("_", " "), observed=observed, weight=1.0)],
                  confidence_of(p.confidence * q), rule.action.format(**fields), [env.id],
                  snapshot_id=p.snapshot_id, clip_id=p.clip_id)]


async def _on_reading(session: AsyncSession, env: ReadingEnvelope) -> list:
    # A reading is about its own minute: judge it (cool-downs, alert times) on that clock,
    # not on when it arrived (an offline room phone may deliver it late).
    env = env.model_copy(update={"ts": _to_utc(env.payload.window_start) + timedelta(minutes=1)})
    name = await _baby_name(session, env.baby_id)
    out: list = []
    assessment, pattern_alert = await patterns.evaluate(session, env, name)
    if pattern_alert and not await _recently_alerted(session, env.baby_id, "unusual", env.ts, COOLDOWN["pattern"]):
        context, maybe = await _context_reasons(session, env)
        pattern_alert.payload.reasons += context
        if maybe and not pattern_alert.payload.title.startswith("Unsure"):
            pattern_alert.payload.message = pattern_alert.payload.message.replace(" Please check", maybe + " Please check", 1)
        out.append(pattern_alert)
    if env.payload.cry_seconds >= 10:
        out += await _persistent(session, env, name, assessment)
    out += await _soothe(session, env, name)
    return out


async def _persistent(session: AsyncSession, env: ReadingEnvelope, name: str, assessment) -> list[AlertEnvelope]:
    """Crying in 3 of the last 5 minutes. Before a baseline exists this always alerts. With a
    baseline: unattended crying still alerts; crying with an adult around that is usual for
    this baby at this hour is only noted on the timeline ("fussy, as usual")."""
    p = env.payload
    start = _to_utc(p.window_start) - timedelta(minutes=4)
    rows = (await session.execute(
        select(m.Reading).where(
            m.Reading.baby_id == env.baby_id, m.Reading.device_id == env.device_id,
            m.Reading.ts >= start, m.Reading.ts <= _to_utc(p.window_start),
        )
    )).scalars().all()
    if sum(1 for r in rows if r.cry_seconds >= 10) < 3:
        return []
    total_min = sum(r.cry_seconds for r in rows) / 60
    adult = sum(r.adult_present for r in rows) / len(rows)
    quality = min(r.audio_quality for r in rows)
    baseline_ready = assessment is not None
    if baseline_ready and adult >= 0.2:
        if assessment.cry_expected and not await _recently_alerted(session, env.baby_id, "fussy_usual", env.ts,
                                                                  COOLDOWN["fussy_usual"]):
            usual = f"{assessment.usual_cry:.1f} min/hour" if assessment.usual_cry is not None else "usual"
            return [_make(env, "fussy_usual", "crying", Severity.info, f"{name} is fussy, as usual at this time",
                          f"{name} has been fussing with someone nearby. That's normal for {name} around now.",
                          [AlertReason(signal="crying", observed=f"{total_min:.0f} of the last {len(rows)} minutes",
                                       usual=usual, weight=0.5)],
                          confidence_of(0.6 + 0.35 * quality), "No action needed.", [])]
        return []
    if await _recently_alerted(session, env.baby_id, "cry_persistent", env.ts, COOLDOWN["cry_persistent"]):
        return []
    reasons = [AlertReason(signal="crying", observed=f"{total_min:.0f} of the last {len(rows)} minutes", weight=0.7)]
    message = f"{name} has been crying for about {max(1, round(total_min))} minutes"
    if adult < 0.2:
        reasons.append(AlertReason(signal="adult in room", observed=f"no one has been with {name}", weight=0.3))
        message += " and no one seems to be in the room"
    message += "."
    context, maybe = await _context_reasons(session, env)
    reasons += context
    message += maybe
    return [_make(env, "cry_persistent", "crying", Severity.urgent, f"{name} keeps crying", message, reasons,
                  confidence_of(0.6 + 0.35 * quality), f"Please check on {name}.", [])]


async def _soothe(session: AsyncSession, env: ReadingEnvelope, name: str) -> list:
    """Auto-soothe (if the parents turned it on): when the baby cries alone for 2+ minutes,
    play the chosen sound on the room phone, then report whether the baby settled."""
    s = await _settings(session, env.baby_id)
    now = _to_utc(env.payload.window_start)
    rows = (await session.execute(
        select(m.Reading).where(m.Reading.baby_id == env.baby_id, m.Reading.device_id == env.device_id,
                                m.Reading.ts > now - timedelta(minutes=3), m.Reading.ts <= now).order_by(m.Reading.ts)
    )).scalars().all()
    sound = s.soothe_sound.replace("_", " ") if s.soothe_sound != "parent_voice" else "a parent's voice"
    started = (await session.execute(
        select(m.Alert).where(m.Alert.baby_id == env.baby_id, m.Alert.category == "soothe:started",
                              m.Alert.ts >= now - timedelta(minutes=8)).order_by(m.Alert.ts.desc()).limit(1)
    )).scalar_one_or_none()
    if started is not None:
        done = (await session.execute(
            select(m.Alert.id).where(m.Alert.baby_id == env.baby_id, m.Alert.category == "soothe:result",
                                     m.Alert.ts >= _to_utc(started.ts)).limit(1)
        )).first()
        if done is None:
            elapsed = (now - _to_utc(started.ts)).total_seconds() / 60
            quiet = len(rows) >= 2 and all(r.cry_seconds < 5 for r in rows[-2:])
            if quiet and elapsed >= 1:
                return [_make(env, "result", "soothe", Severity.info, f"{name} settled after the {sound}",
                              f"{name} stopped crying about {max(1, round(elapsed))} min after NOEMA played {sound}.",
                              [AlertReason(signal="soothing", observed="worked", weight=1.0)],
                              confidence_of(0.8), "No action needed.", [])]
            if elapsed >= 6:
                return [_make(env, "result", "soothe", Severity.watch, f"{name} is still crying after the {sound}",
                              f"Soothing didn't settle {name}. Someone should go in.",
                              [AlertReason(signal="soothing", observed="did not work", weight=1.0)],
                              confidence_of(0.8), f"Please go to {name}.", [])]
        return []
    if not s.auto_soothe or len(rows) < 2:
        return []
    crying = sum(1 for r in rows if r.cry_seconds >= 10)
    alone = sum(r.adult_present for r in rows) / len(rows) < 0.2
    if crying < 2 or not alone or await _recently_alerted(session, env.baby_id, "started", env.ts, COOLDOWN["soothe"]):
        return []
    cmd = CommandEnvelope(baby_id=env.baby_id, device_id=env.device_id, source=Source.engine, ts=env.ts,
                          payload=PlaySound(sound=s.soothe_sound, duration_s=300, volume=0.5))
    note = _make(env, "started", "soothe", Severity.info, f"Played {sound} for {name}",
                 f"{name} was crying with no one in the room, so NOEMA played {sound}.",
                 [AlertReason(signal="crying alone", observed=f"{crying} of the last {len(rows)} minutes", weight=1.0)],
                 confidence_of(0.8), "NOEMA will tell you if it doesn't help.", [])
    return [cmd, note]


async def _context_reasons(session: AsyncSession, env: Envelope) -> tuple[list[AlertReason], str]:
    """Care-log context for crying, as alert reasons plus a short 'Maybe ...' sentence."""
    hints = await cry_context(session, env.baby_id, env.ts)
    reasons = [AlertReason(signal=f"maybe {h.label}", observed=h.observed, usual=h.usual,
                           weight=round(min(1.0, 0.3 * h.score), 2)) for h in hints]
    maybe = f" Maybe {hints[0].label}: {hints[0].observed}." if hints else ""
    return reasons, maybe


async def _resolve(session: AsyncSession, env: DetectionEnvelope, key: str) -> list[AlertUpdateEnvelope]:
    """Close open alerts of this kind from the last 2 hours: the situation is over."""
    since = _to_utc(env.ts) - timedelta(hours=2)
    rows = (await session.execute(
        select(m.Alert.id).where(
            m.Alert.baby_id == env.baby_id, m.Alert.category.like(f"%:{key}"), m.Alert.ts >= since,
            m.Alert.status.in_(["open", "escalated"]),
        )
    )).scalars().all()
    return [AlertUpdateEnvelope(baby_id=env.baby_id, source=Source.engine, ts=env.ts,
                                payload=AlertUpdate(alert_id=a, action="resolved",
                                                    note=f"resolved automatically: {env.payload.kind}"))
            for a in rows]


async def _pain(session: AsyncSession, env: DetectionEnvelope, name: str, q: float = 1.0) -> list[AlertEnvelope]:
    """FLACC-inspired pain-like signs (face, cry, activity, each 0..2) -> an explained alert.
    Wording is careful: signs often seen with pain or discomfort, not a diagnosis."""
    p = env.payload
    score = p.pain_score or 0
    if score < 5 or await _recently_alerted(session, env.baby_id, "pain_signs", env.ts, COOLDOWN["pain"]):
        return []
    reasons = [AlertReason(signal=sign, observed=f"{PAIN_SIGN_WORDS.get(sign, sign)} ({value:g}/2)",
                           weight=round(value / 2, 2))
               for sign, value in sorted(p.signs.items(), key=lambda kv: -kv[1]) if value > 0]
    reasons.insert(0, AlertReason(signal="pain-like signs", observed=f"{score:.0f} out of 10", weight=1.0))
    severity = Severity.urgent if score >= 7 else Severity.watch
    message = (f"{name} is showing signs often seen with pain or discomfort ({score:.0f}/10). "
               "If they don't settle after comforting, call your doctor.")
    return [_make(env, "pain_signs", "health", severity, f"Pain-like signs in {name}", message, reasons,
                  confidence_of(p.confidence * q), f"Comfort {name} and check for a cause (fever, gas, a tight diaper).",
                  [env.id], snapshot_id=p.snapshot_id, clip_id=p.clip_id)]
