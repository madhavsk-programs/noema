"""NOEMA event contract, version 1.

Every message that moves between the room phone, the backend, the family app,
the doctor dashboard and NOEMA-Reasoner is an *envelope*:

    {
      "schema_version": "1.0",
      "id": "<uuid>",            # unique; resending the same id is safe (deduplicated)
      "type": "reading" | "detection" | "heartbeat" | "care_log"
              | "alert" | "alert_update" | "command" | "signal" | "clip",
      "baby_id": "<uuid>",
      "device_id": "<uuid>" | null,
      "source": "room" | "family" | "doctor" | "engine" | "backend",
      "ts": "<ISO-8601 with timezone>",
      "payload": { ... depends on type ... }
    }

All timestamps carry a timezone. Fractions are 0..1. Coordinates in zones are
normalised to the camera frame (0..1, origin top-left).
"""

from __future__ import annotations

from datetime import datetime
from enum import StrEnum
from typing import Annotated, Literal, Union
from uuid import UUID, uuid4

from pydantic import AwareDatetime, BaseModel, ConfigDict, Field, TypeAdapter

SCHEMA_VERSION = "1.0"

Fraction = Annotated[float, Field(ge=0.0, le=1.0)]


class _Model(BaseModel):
    model_config = ConfigDict(extra="forbid")


# ---------------------------------------------------------------- shared enums


class Source(StrEnum):
    room = "room"
    family = "family"
    doctor = "doctor"
    engine = "engine"
    backend = "backend"


class SleepState(StrEnum):
    asleep = "asleep"
    stirring = "stirring"
    awake = "awake"
    unknown = "unknown"


class Severity(StrEnum):
    info = "info"            # timeline only
    watch = "watch"          # quiet notification
    urgent = "urgent"        # loud notification, escalates if unanswered
    emergency = "emergency"  # full escalation chain immediately


class ConfidenceLevel(StrEnum):
    low = "low"
    medium = "medium"
    high = "high"


class Quality(_Model):
    """How trustworthy the signals in a window are."""

    video: Fraction = Field(description="0 = unusable video, 1 = clear view")
    audio: Fraction = Field(description="0 = unusable audio, 1 = clean audio")
    camera_blocked: bool = False


# --------------------------------------------------------------------- reading


class Reading(_Model):
    """One-minute summary of every signal, produced continuously by the room phone."""

    window_start: AwareDatetime
    window_seconds: int = Field(default=60, ge=1, le=3600)
    cry_seconds: float = Field(ge=0, description="seconds of crying in the window")
    cry_intensity: Fraction | None = None
    cough_count: int = Field(default=0, ge=0)
    movement: Fraction = Field(description="mean motion energy of the baby")
    sleep_state: SleepState
    baby_in_view: Fraction = Field(description="share of the window the baby was visible")
    baby_in_cot: Fraction | None = Field(default=None, description="share of the window inside the cot zone")
    adult_present: Fraction = Field(description="share of the window an adult was in the room")
    noise_db: float | None = None
    light_lux: float | None = None
    breathing_rpm: float | None = Field(default=None, ge=0, description="breaths per minute, only while asleep")
    pain_score: float | None = Field(default=None, ge=0, le=10)
    quality: Quality


# ------------------------------------------------------------------ detections


class _Detection(_Model):
    confidence: Fraction
    clip_id: UUID | None = None
    snapshot_id: UUID | None = None


class CryReason(StrEnum):
    hungry = "hungry"
    tired = "tired"
    discomfort = "discomfort"
    pain = "pain"
    attention = "attention"
    unknown = "unknown"


class CryReasonHint(_Model):
    label: CryReason
    confidence: Fraction


class CryDetection(_Detection):
    kind: Literal["cry"] = "cry"
    phase: Literal["start", "end"]
    duration_s: float | None = Field(default=None, ge=0, description="set on phase=end")
    intensity: Fraction | None = None
    reason_hint: CryReasonHint | None = None
    pitch_hz: float | None = Field(default=None, ge=0, description="median fundamental frequency of the cry")


class CoughDetection(_Detection):
    kind: Literal["cough"] = "cough"
    count: int = Field(default=1, ge=1)


class ZoneDetection(_Detection):
    kind: Literal["zone"] = "zone"
    zone_id: str
    zone_name: str
    zone_kind: Literal["danger", "cot"]
    transition: Literal["enter", "exit"]


class PresenceDetection(_Detection):
    kind: Literal["presence"] = "presence"
    what: Literal[
        "out_of_view", "back_in_view",
        "out_of_cot", "in_cot",
        "baby_alone", "adult_returned",
    ]
    alone_seconds: float | None = Field(default=None, ge=0, description="set on baby_alone")


class UnknownAdultDetection(_Detection):
    kind: Literal["unknown_adult"] = "unknown_adult"
    best_match_score: Fraction | None = Field(default=None, description="similarity to the closest registered face")


class HazardObjectDetection(_Detection):
    kind: Literal["hazard_object"] = "hazard_object"
    label: str = Field(description="e.g. knife, scissors, plastic_bag, coin, medicine")
    distance: Fraction | None = Field(default=None, description="normalised distance to the baby")


class DangerousSoundDetection(_Detection):
    kind: Literal["dangerous_sound"] = "dangerous_sound"
    label: Literal["smoke_alarm", "glass_break", "bang", "scream", "siren", "other"]
    loudness_db: float | None = None


class BodyDetection(_Detection):
    kind: Literal["body"] = "body"
    what: Literal[
        "sleep_start", "wake",
        "face_covered", "face_visible", "face_down",
        "breathing_irregular", "no_motion",
        "smile", "pain_signs",
    ]
    breathing_rpm: float | None = None
    pain_score: float | None = Field(default=None, ge=0, le=10)
    signs: dict[str, float] = Field(default_factory=dict,
                                    description="pain_signs breakdown, each 0..2: face, cry, activity (FLACC-inspired)")


class RoomConditionDetection(_Detection):
    kind: Literal["room_condition"] = "room_condition"
    what: Literal["too_noisy", "too_bright", "too_dark", "too_hot", "too_cold", "too_humid"]
    value: float
    unit: str


class DeviceHealthDetection(_Detection):
    kind: Literal["device_health"] = "device_health"
    what: Literal[
        "camera_blocked", "camera_ok",
        "battery_low", "unplugged", "charging",
        "overheating", "storage_low", "mic_muted",
    ]
    battery_pct: float | None = Field(default=None, ge=0, le=100)
    temperature_c: float | None = None
    storage_free_mb: float | None = None


Detection = Annotated[
    Union[
        CryDetection,
        CoughDetection,
        ZoneDetection,
        PresenceDetection,
        UnknownAdultDetection,
        HazardObjectDetection,
        DangerousSoundDetection,
        BodyDetection,
        RoomConditionDetection,
        DeviceHealthDetection,
    ],
    Field(discriminator="kind"),
]


# ------------------------------------------------------------------- heartbeat


class Heartbeat(_Model):
    """Room-phone status, sent every 30 s."""

    battery_pct: float = Field(ge=0, le=100)
    charging: bool
    temperature_c: float | None = None
    storage_free_mb: float | None = None
    fps: float | None = Field(default=None, ge=0)
    camera_ok: bool = True
    mic_ok: bool = True
    rewind_minutes: float | None = Field(default=None, ge=0, description="minutes of Rewind recording available")
    rewind_from: AwareDatetime | None = Field(default=None, description="start of the oldest Rewind minute on the phone")
    video_source: Literal["camera", "file"] = "camera"
    video_files: list[str] = Field(default_factory=list, description="recorded videos the phone can analyse instead of the camera")
    frames_analysed: int | None = Field(default=None, ge=0, description="camera frames analysed on the phone since start")
    bytes_sent: int | None = Field(default=None, ge=0, description="bytes of event data sent to the backend since start")
    app_version: str | None = None
    model_versions: dict[str, str] = Field(default_factory=dict)


# ------------------------------------------------------------------- care logs


class _CareLog(_Model):
    occurred_at: AwareDatetime = Field(description="when it happened (may be earlier than the envelope ts)")
    logged_by: UUID | None = Field(default=None, description="user id; set by the backend from the login")
    note: str | None = None
    photo_id: UUID | None = None


class FeedLog(_CareLog):
    kind: Literal["feed"] = "feed"
    method: Literal["breast", "bottle", "solids"]
    side: Literal["left", "right", "both"] | None = None
    duration_min: float | None = Field(default=None, ge=0)
    amount_ml: float | None = Field(default=None, ge=0)
    food: str | None = None


class StoolColor(StrEnum):
    yellow = "yellow"
    green = "green"
    brown = "brown"
    black = "black"
    red = "red"
    white = "white"
    other = "other"


class DiaperLog(_CareLog):
    kind: Literal["diaper"] = "diaper"
    wet: bool
    dirty: bool
    stool_color: StoolColor | None = None


class SleepLog(_CareLog):
    kind: Literal["sleep"] = "sleep"
    phase: Literal["start", "end"]


class MedicineLog(_CareLog):
    kind: Literal["medicine"] = "medicine"
    medicine_name: str
    medicine_id: UUID | None = None
    dose_id: UUID | None = Field(default=None, description="the scheduled dose this answers (dose schedule id)")
    amount: float | None = Field(default=None, ge=0)
    unit: str | None = None
    status: Literal["given", "skipped", "refused"] = "given"


class TemperatureLog(_CareLog):
    kind: Literal["temperature"] = "temperature"
    celsius: float = Field(ge=30, le=45)
    method: Literal["forehead", "armpit", "ear", "rectal", "other"] = "armpit"


class SymptomLog(_CareLog):
    kind: Literal["symptom"] = "symptom"
    symptom: Literal["vomit", "loose_motion", "rash", "runny_nose", "cough", "fever", "breathing", "not_feeding", "other"]


class GrowthLog(_CareLog):
    kind: Literal["growth"] = "growth"
    weight_kg: float | None = Field(default=None, gt=0)
    height_cm: float | None = Field(default=None, gt=0)
    head_cm: float | None = Field(default=None, gt=0)


class ActivityLog(_CareLog):
    kind: Literal["activity"] = "activity"
    activity: Literal["bath", "play", "outdoor", "tummy_time", "other"]
    duration_min: float | None = Field(default=None, ge=0)


CareLog = Annotated[
    Union[FeedLog, DiaperLog, SleepLog, MedicineLog, TemperatureLog, SymptomLog, GrowthLog, ActivityLog],
    Field(discriminator="kind"),
]


# ---------------------------------------------------------------------- alerts


class AlertReason(_Model):
    """One signal that contributed to an alert, e.g. crying 8 min/h vs usual 4."""

    signal: str = Field(description="e.g. crying, movement, nap, zone, medicine")
    observed: str = Field(description="what was seen, human readable, e.g. '8 min/hour'")
    usual: str | None = Field(default=None, description="this baby's normal, e.g. 'up to 4 min/hour'")
    weight: Fraction = Field(default=0.5, description="how much this signal contributed")


class Confidence(_Model):
    level: ConfidenceLevel
    score: Fraction


class AlertStatus(StrEnum):
    open = "open"
    acknowledged = "acknowledged"
    escalated = "escalated"
    resolved = "resolved"


class Alert(_Model):
    alert_id: UUID = Field(default_factory=uuid4)
    severity: Severity
    category: str = Field(description="e.g. crying, safety, sleep, health, medicine, device")
    title: str
    message: str
    reasons: list[AlertReason] = Field(default_factory=list)
    confidence: Confidence
    recommended_action: str | None = None
    source_event_ids: list[UUID] = Field(default_factory=list)
    snapshot_id: UUID | None = None
    clip_id: UUID | None = None
    status: AlertStatus = AlertStatus.open
    escalation_level: int = Field(default=0, ge=0)


class AlertUpdate(_Model):
    alert_id: UUID
    action: Literal[
        "with_baby", "dismissed", "escalated", "resolved",
        "feedback_useful", "feedback_not_useful",
    ]
    by_user_id: UUID | None = None
    note: str | None = None


# -------------------------------------------------------------------- commands


class Point(_Model):
    x: Fraction
    y: Fraction


class Zone(_Model):
    zone_id: str
    name: str
    kind: Literal["danger", "cot"]
    polygon: list[Point] = Field(min_length=3)


class PlaySound(_Model):
    action: Literal["play_sound"] = "play_sound"
    sound: Literal["lullaby", "white_noise", "shush", "parent_voice", "custom"]
    asset_id: str | None = None
    volume: Fraction = 0.6
    duration_s: float | None = Field(default=None, gt=0)


class StopSound(_Model):
    action: Literal["stop_sound"] = "stop_sound"


class NightLight(_Model):
    action: Literal["night_light"] = "night_light"
    on: bool
    brightness: Fraction = 0.2


class TakeSnapshot(_Model):
    action: Literal["snapshot"] = "snapshot"


class SetZones(_Model):
    action: Literal["set_zones"] = "set_zones"
    zones: list[Zone]


class DeviceSettings(_Model):
    """Privacy and recording choices, set by parents and pushed to every room phone."""

    snapshots: bool = Field(default=True, description="send a small photo with each event (timeline thumbnails)")
    event_clips: bool = Field(default=False, description="upload the video minute around urgent/emergency events")
    rewind_hours: float = Field(default=4, ge=0, le=4, description="hours of Rewind kept on the phone; 0 = off")
    alone_minutes: float = Field(default=5, ge=0.5, le=60, description="awake with no adult for this long -> baby_alone")
    auto_soothe: bool = Field(default=False, description="play a soothing sound when the baby cries with no one there")
    soothe_sound: Literal["lullaby", "white_noise", "shush", "parent_voice"] = "lullaby"
    escalation_seconds: int = Field(default=120, ge=20, le=900,
                                    description="unanswered urgent alerts go to the next person after this long")
    noisy_room: bool = Field(default=False, description="loud surroundings (a venue, a party): crying must be clearly "
                                                        "louder than the room and more certain before it counts")


class SetSettings(_Model):
    action: Literal["set_settings"] = "set_settings"
    settings: DeviceSettings


class RewindRequest(_Model):
    """Ask a room phone to upload the Rewind minutes between start and end (max 10 minutes)."""

    action: Literal["rewind_request"] = "rewind_request"
    request_id: str = Field(min_length=4, max_length=64)
    start: AwareDatetime
    end: AwareDatetime


class UseVideoSource(_Model):
    """Switch the room phone between the real camera and a recorded video (demo / testing)."""

    action: Literal["use_video_source"] = "use_video_source"
    source: Literal["camera", "file"]
    file_name: str | None = None


Command = Annotated[
    Union[PlaySound, StopSound, NightLight, TakeSnapshot, SetZones, SetSettings, RewindRequest, UseVideoSource],
    Field(discriminator="action"),
]


# ------------------------------------------------------------------------ clip


class ClipInfo(_Model):
    """A photo or video uploaded by a room phone (snapshot, event clip or Rewind minute).
    Announced by the backend once stored; fetch it from GET /v1/clips/{clip_id}/file."""

    clip_id: UUID
    kind: Literal["snapshot", "event", "rewind", "memory"]
    start: AwareDatetime
    duration_s: float = Field(default=0, ge=0)
    content_type: str
    size_bytes: int = Field(ge=0)
    event_id: UUID | None = None
    request_id: str | None = None


# ---------------------------------------------------------------------- signal


class IceCandidate(_Model):
    candidate: str
    sdp_mid: str | None = None
    sdp_mline_index: int | None = None


class Signal(_Model):
    """WebRTC set-up for live video / talk back, relayed (not stored) by the backend.

    The viewing app sends `offer` to one room phone (envelope device_id = that phone);
    the room phone replies `answer`; both send `ice` candidates; either sends `hangup`.
    Video and audio then flow phone-to-phone, never through the backend.
    """

    session_id: str = Field(min_length=4, max_length=64)
    kind: Literal["offer", "answer", "ice", "hangup"]
    sdp: str | None = None
    candidate: IceCandidate | None = None
    talk_back: bool = False


# ------------------------------------------------------------------- envelopes


class _Envelope(_Model):
    schema_version: Literal["1.0"] = SCHEMA_VERSION
    id: UUID = Field(default_factory=uuid4)
    baby_id: UUID
    device_id: UUID | None = None
    source: Source
    ts: AwareDatetime


class ReadingEnvelope(_Envelope):
    type: Literal["reading"] = "reading"
    payload: Reading


class DetectionEnvelope(_Envelope):
    type: Literal["detection"] = "detection"
    payload: Detection


class HeartbeatEnvelope(_Envelope):
    type: Literal["heartbeat"] = "heartbeat"
    payload: Heartbeat


class CareLogEnvelope(_Envelope):
    type: Literal["care_log"] = "care_log"
    payload: CareLog


class AlertEnvelope(_Envelope):
    type: Literal["alert"] = "alert"
    payload: Alert


class AlertUpdateEnvelope(_Envelope):
    type: Literal["alert_update"] = "alert_update"
    payload: AlertUpdate


class CommandEnvelope(_Envelope):
    type: Literal["command"] = "command"
    payload: Command


class ClipEnvelope(_Envelope):
    type: Literal["clip"] = "clip"
    payload: ClipInfo


class SignalEnvelope(_Envelope):
    type: Literal["signal"] = "signal"
    payload: Signal


Envelope = Annotated[
    Union[
        ReadingEnvelope,
        DetectionEnvelope,
        HeartbeatEnvelope,
        CareLogEnvelope,
        AlertEnvelope,
        AlertUpdateEnvelope,
        CommandEnvelope,
        SignalEnvelope,
        ClipEnvelope,
    ],
    Field(discriminator="type"),
]

EnvelopeAdapter: TypeAdapter[Envelope] = TypeAdapter(Envelope)
EnvelopeListAdapter: TypeAdapter[list[Envelope]] = TypeAdapter(list[Envelope])


def parse_envelope(data: dict | str | bytes) -> Envelope:
    """Validate a dict or JSON text into a typed envelope (raises pydantic.ValidationError)."""
    if isinstance(data, (str, bytes)):
        return EnvelopeAdapter.validate_json(data)
    return EnvelopeAdapter.validate_python(data)


def dump_envelope(env: _Envelope) -> dict:
    """JSON-ready dict of an envelope."""
    return env.model_dump(mode="json")


# Which sources may send which envelope types. The backend enforces this.
ALLOWED_SOURCES: dict[str, set[Source]] = {
    "reading": {Source.room},
    "detection": {Source.room},
    "heartbeat": {Source.room},
    "care_log": {Source.family, Source.doctor},
    "alert": {Source.engine},
    "alert_update": {Source.family, Source.doctor, Source.engine},
    "command": {Source.family, Source.engine},  # engine: auto-soothe
    "signal": {Source.room, Source.family},
    "clip": {Source.backend},
}


def now_utc() -> datetime:
    from datetime import timezone

    return datetime.now(timezone.utc)
