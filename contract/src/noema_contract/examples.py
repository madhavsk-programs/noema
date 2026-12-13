"""One worked example of every envelope type, used for docs, tests and app developers."""

from __future__ import annotations

from datetime import datetime, timedelta, timezone
from uuid import UUID

from .models import (
    Alert,
    AlertEnvelope,
    AlertReason,
    AlertUpdate,
    AlertUpdateEnvelope,
    CareLogEnvelope,
    CommandEnvelope,
    Confidence,
    ConfidenceLevel,
    CryDetection,
    CryReason,
    CryReasonHint,
    DetectionEnvelope,
    FeedLog,
    Heartbeat,
    HeartbeatEnvelope,
    Point,
    Quality,
    Reading,
    ReadingEnvelope,
    SetZones,
    Signal,
    SignalEnvelope,
    Severity,
    SleepState,
    Source,
    Zone,
    ZoneDetection,
)

IST = timezone(timedelta(hours=5, minutes=30))
BABY = UUID("00000000-0000-4000-8000-0000000000a1")
DEVICE = UUID("00000000-0000-4000-8000-0000000000d1")
PARENT = UUID("00000000-0000-4000-8000-0000000000b1")
T0 = datetime(2026, 12, 13, 14, 0, tzinfo=IST)


def _id(n: int) -> UUID:
    return UUID(f"00000000-0000-4000-8000-{n:012d}")


def all_examples() -> dict[str, object]:
    cry_start = DetectionEnvelope(
        id=_id(2), baby_id=BABY, device_id=DEVICE, source=Source.room, ts=T0 + timedelta(minutes=1),
        payload=CryDetection(
            phase="start", confidence=0.93, intensity=0.7,
            reason_hint=CryReasonHint(label=CryReason.tired, confidence=0.55),
        ),
    )
    return {
        "reading": ReadingEnvelope(
            id=_id(1), baby_id=BABY, device_id=DEVICE, source=Source.room, ts=T0 + timedelta(minutes=1),
            payload=Reading(
                window_start=T0, cry_seconds=34, cry_intensity=0.7, cough_count=0,
                movement=0.62, sleep_state=SleepState.awake, baby_in_view=0.95,
                baby_in_cot=1.0, adult_present=0.0, noise_db=68, light_lux=180,
                quality=Quality(video=0.9, audio=0.95),
            ),
        ),
        "detection_cry": cry_start,
        "detection_zone": DetectionEnvelope(
            id=_id(3), baby_id=BABY, device_id=DEVICE, source=Source.room, ts=T0 + timedelta(minutes=5),
            payload=ZoneDetection(
                confidence=0.88, zone_id="z-bed-edge", zone_name="Bed edge",
                zone_kind="danger", transition="enter",
            ),
        ),
        "heartbeat": HeartbeatEnvelope(
            id=_id(4), baby_id=BABY, device_id=DEVICE, source=Source.room, ts=T0,
            payload=Heartbeat(
                battery_pct=84, charging=True, temperature_c=36.5, storage_free_mb=5200,
                fps=8.0, rewind_minutes=212, app_version="0.1.0",
                model_versions={"yolo": "yolo11n-int8", "cry": "yamnet-1"},
            ),
        ),
        "care_log_feed": CareLogEnvelope(
            id=_id(5), baby_id=BABY, source=Source.family, ts=T0 + timedelta(minutes=20),
            payload=FeedLog(occurred_at=T0 + timedelta(minutes=15), method="bottle", amount_ml=150, logged_by=PARENT),
        ),
        "alert": AlertEnvelope(
            id=_id(6), baby_id=BABY, source=Source.engine, ts=T0 + timedelta(minutes=12),
            payload=Alert(
                alert_id=_id(60), severity=Severity.urgent, category="crying",
                title="Unusual crying for Aarav",
                message="Crying about twice his usual since 2 pm, moving more, nap missed. Please check on him.",
                reasons=[
                    AlertReason(signal="crying", observed="8 min/hour", usual="up to 4 min/hour", weight=0.6),
                    AlertReason(signal="movement", observed="2x usual", usual="calm after lunch", weight=0.25),
                    AlertReason(signal="nap", observed="missed 1 pm nap", usual="naps 1-2:30 pm", weight=0.15),
                ],
                confidence=Confidence(level=ConfidenceLevel.medium, score=0.68),
                recommended_action="Check on him now.",
                source_event_ids=[cry_start.id],
            ),
        ),
        "alert_update": AlertUpdateEnvelope(
            id=_id(7), baby_id=BABY, source=Source.family, ts=T0 + timedelta(minutes=13),
            payload=AlertUpdate(alert_id=_id(60), action="with_baby", by_user_id=PARENT),
        ),
        "signal_offer": SignalEnvelope(
            id=_id(9), baby_id=BABY, device_id=DEVICE, source=Source.family, ts=T0,
            payload=Signal(session_id="live-7f3a", kind="offer", talk_back=True,
                           sdp="v=0\r\no=- 4611731400430051336 2 IN IP4 127.0.0.1\r\n..."),
        ),
        "command_set_zones": CommandEnvelope(
            id=_id(8), baby_id=BABY, device_id=DEVICE, source=Source.family, ts=T0,
            payload=SetZones(zones=[
                Zone(zone_id="z-bed-edge", name="Bed edge", kind="danger",
                     polygon=[Point(x=0.70, y=0.40), Point(x=0.95, y=0.40), Point(x=0.95, y=0.90), Point(x=0.70, y=0.90)]),
            ]),
        ),
    }
