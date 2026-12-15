"""Database tables. Works on SQLite (local dev) and PostgreSQL + TimescaleDB."""

from __future__ import annotations

import uuid
from datetime import date, datetime, timezone
from enum import StrEnum

from sqlalchemy import (
    JSON,
    Boolean,
    Date,
    DateTime,
    Float,
    ForeignKey,
    Index,
    Integer,
    String,
    Text,
    UniqueConstraint,
    Uuid,
)
from sqlalchemy.orm import DeclarativeBase, Mapped, mapped_column


def utcnow() -> datetime:
    return datetime.now(timezone.utc)


class Base(DeclarativeBase):
    type_annotation_map = {datetime: DateTime(timezone=True), dict: JSON, list: JSON}


class Role(StrEnum):
    parent = "parent"
    grandparent = "grandparent"
    caregiver = "caregiver"
    doctor = "doctor"


class User(Base):
    __tablename__ = "users"
    id: Mapped[uuid.UUID] = mapped_column(Uuid, primary_key=True, default=uuid.uuid4)
    name: Mapped[str] = mapped_column(String(120))
    email: Mapped[str] = mapped_column(String(254), unique=True, index=True)
    password_hash: Mapped[str] = mapped_column(String(300))
    language: Mapped[str] = mapped_column(String(10), default="en")
    created_at: Mapped[datetime] = mapped_column(default=utcnow)


class Baby(Base):
    __tablename__ = "babies"
    id: Mapped[uuid.UUID] = mapped_column(Uuid, primary_key=True, default=uuid.uuid4)
    name: Mapped[str] = mapped_column(String(120))
    date_of_birth: Mapped[date] = mapped_column(Date)
    sex: Mapped[str | None] = mapped_column(String(10))
    blood_group: Mapped[str | None] = mapped_column(String(5))
    allergies: Mapped[list] = mapped_column(default=list)
    # Emergency card: conditions, doctor_name, doctor_phone, hospital, contacts [{name, phone}]
    health: Mapped[dict] = mapped_column(JSON, default=dict)
    settings: Mapped[dict] = mapped_column(JSON, default=dict)  # contract DeviceSettings
    created_at: Mapped[datetime] = mapped_column(default=utcnow)


class Membership(Base):
    __tablename__ = "memberships"
    __table_args__ = (UniqueConstraint("user_id", "baby_id"),)
    id: Mapped[uuid.UUID] = mapped_column(Uuid, primary_key=True, default=uuid.uuid4)
    user_id: Mapped[uuid.UUID] = mapped_column(ForeignKey("users.id", ondelete="CASCADE"), index=True)
    baby_id: Mapped[uuid.UUID] = mapped_column(ForeignKey("babies.id", ondelete="CASCADE"), index=True)
    role: Mapped[str] = mapped_column(String(20))
    escalation_order: Mapped[int] = mapped_column(Integer, default=0)
    prefs: Mapped[dict] = mapped_column(JSON, default=dict)  # this person's alert settings (quiet hours, ...)
    created_at: Mapped[datetime] = mapped_column(default=utcnow)


class Device(Base):
    __tablename__ = "devices"
    id: Mapped[uuid.UUID] = mapped_column(Uuid, primary_key=True, default=uuid.uuid4)
    baby_id: Mapped[uuid.UUID] = mapped_column(ForeignKey("babies.id", ondelete="CASCADE"), index=True)
    name: Mapped[str] = mapped_column(String(120))
    room: Mapped[str] = mapped_column(String(60), default="Nursery")
    token_hash: Mapped[str] = mapped_column(String(64), unique=True)
    zones: Mapped[list] = mapped_column(default=list)
    last_heartbeat: Mapped[dict | None] = mapped_column(JSON, nullable=True)
    last_seen_at: Mapped[datetime | None] = mapped_column(nullable=True)
    created_at: Mapped[datetime] = mapped_column(default=utcnow)


class PairingCode(Base):
    __tablename__ = "pairing_codes"
    code: Mapped[str] = mapped_column(String(12), primary_key=True)
    baby_id: Mapped[uuid.UUID] = mapped_column(ForeignKey("babies.id", ondelete="CASCADE"))
    created_by: Mapped[uuid.UUID] = mapped_column(ForeignKey("users.id"))
    expires_at: Mapped[datetime]
    used_at: Mapped[datetime | None] = mapped_column(nullable=True)


class PushToken(Base):
    __tablename__ = "push_tokens"
    token: Mapped[str] = mapped_column(String(300), primary_key=True)
    user_id: Mapped[uuid.UUID] = mapped_column(ForeignKey("users.id", ondelete="CASCADE"), index=True)
    platform: Mapped[str] = mapped_column(String(20), default="android")
    created_at: Mapped[datetime] = mapped_column(default=utcnow)


class Reading(Base):
    """One-minute signal summary. Becomes a TimescaleDB hypertable on Postgres."""

    __tablename__ = "readings"
    baby_id: Mapped[uuid.UUID] = mapped_column(Uuid, primary_key=True)
    device_id: Mapped[uuid.UUID] = mapped_column(Uuid, primary_key=True)
    ts: Mapped[datetime] = mapped_column(primary_key=True)  # window_start
    window_seconds: Mapped[int] = mapped_column(Integer, default=60)
    cry_seconds: Mapped[float] = mapped_column(Float)
    cry_intensity: Mapped[float | None] = mapped_column(Float)
    cough_count: Mapped[int] = mapped_column(Integer, default=0)
    movement: Mapped[float] = mapped_column(Float)
    sleep_state: Mapped[str] = mapped_column(String(10))
    baby_in_view: Mapped[float] = mapped_column(Float)
    baby_in_cot: Mapped[float | None] = mapped_column(Float)
    adult_present: Mapped[float] = mapped_column(Float)
    noise_db: Mapped[float | None] = mapped_column(Float)
    light_lux: Mapped[float | None] = mapped_column(Float)
    breathing_rpm: Mapped[float | None] = mapped_column(Float)
    pain_score: Mapped[float | None] = mapped_column(Float)
    video_quality: Mapped[float] = mapped_column(Float)
    audio_quality: Mapped[float] = mapped_column(Float)
    camera_blocked: Mapped[bool] = mapped_column(Boolean, default=False)


class Event(Base):
    """A detection from a room phone (cry, zone, presence, device health, ...)."""

    __tablename__ = "events"
    __table_args__ = (Index("ix_events_baby_ts", "baby_id", "ts"),)
    id: Mapped[uuid.UUID] = mapped_column(Uuid, primary_key=True)  # envelope id
    baby_id: Mapped[uuid.UUID] = mapped_column(Uuid)
    device_id: Mapped[uuid.UUID | None] = mapped_column(Uuid)
    ts: Mapped[datetime]
    kind: Mapped[str] = mapped_column(String(30))
    confidence: Mapped[float] = mapped_column(Float)
    payload: Mapped[dict] = mapped_column(JSON)
    received_at: Mapped[datetime] = mapped_column(default=utcnow)


class CareLog(Base):
    __tablename__ = "care_logs"
    __table_args__ = (Index("ix_care_logs_baby_ts", "baby_id", "ts"),)
    id: Mapped[uuid.UUID] = mapped_column(Uuid, primary_key=True)  # envelope id
    baby_id: Mapped[uuid.UUID] = mapped_column(Uuid)
    ts: Mapped[datetime]  # occurred_at
    kind: Mapped[str] = mapped_column(String(20))
    payload: Mapped[dict] = mapped_column(JSON)
    logged_by: Mapped[uuid.UUID | None] = mapped_column(Uuid)
    created_at: Mapped[datetime] = mapped_column(default=utcnow)


class Alert(Base):
    __tablename__ = "alerts"
    __table_args__ = (Index("ix_alerts_baby_ts", "baby_id", "ts"),)
    id: Mapped[uuid.UUID] = mapped_column(Uuid, primary_key=True)  # alert_id
    baby_id: Mapped[uuid.UUID] = mapped_column(Uuid)
    ts: Mapped[datetime]
    severity: Mapped[str] = mapped_column(String(12))
    category: Mapped[str] = mapped_column(String(30))
    title: Mapped[str] = mapped_column(String(200))
    message: Mapped[str] = mapped_column(Text)
    reasons: Mapped[list] = mapped_column(default=list)
    confidence_level: Mapped[str] = mapped_column(String(10))
    confidence_score: Mapped[float] = mapped_column(Float)
    recommended_action: Mapped[str | None] = mapped_column(Text)
    source_event_ids: Mapped[list] = mapped_column(default=list)
    snapshot_id: Mapped[uuid.UUID | None] = mapped_column(Uuid, nullable=True)
    clip_id: Mapped[uuid.UUID | None] = mapped_column(Uuid, nullable=True)
    status: Mapped[str] = mapped_column(String(15), default="open")
    escalation_level: Mapped[int] = mapped_column(Integer, default=0)
    followup_at: Mapped[datetime | None] = mapped_column(nullable=True)  # "not settling" check done
    updated_at: Mapped[datetime] = mapped_column(default=utcnow)


class AlertAction(Base):
    """History of what people did with an alert (acknowledged, feedback, ...)."""

    __tablename__ = "alert_actions"
    id: Mapped[uuid.UUID] = mapped_column(Uuid, primary_key=True)  # envelope id
    alert_id: Mapped[uuid.UUID] = mapped_column(ForeignKey("alerts.id", ondelete="CASCADE"), index=True)
    action: Mapped[str] = mapped_column(String(30))
    by_user_id: Mapped[uuid.UUID | None] = mapped_column(Uuid)
    note: Mapped[str | None] = mapped_column(Text)
    ts: Mapped[datetime]


class Clip(Base):
    """A snapshot, event clip or Rewind minute uploaded by a room phone (file under data_dir/clips)."""

    __tablename__ = "clips"
    __table_args__ = (Index("ix_clips_baby_ts", "baby_id", "ts"),)
    id: Mapped[uuid.UUID] = mapped_column(Uuid, primary_key=True)
    baby_id: Mapped[uuid.UUID] = mapped_column(Uuid)
    device_id: Mapped[uuid.UUID] = mapped_column(Uuid)
    event_id: Mapped[uuid.UUID | None] = mapped_column(Uuid, nullable=True)
    request_id: Mapped[str | None] = mapped_column(String(64), nullable=True)
    ts: Mapped[datetime]  # start of the clip
    duration_s: Mapped[float] = mapped_column(Float, default=0)
    kind: Mapped[str] = mapped_column(String(15))  # snapshot | event | rewind | memory
    content_type: Mapped[str] = mapped_column(String(40))
    size_bytes: Mapped[int] = mapped_column(Integer)
    path: Mapped[str] = mapped_column(Text)
    created_at: Mapped[datetime] = mapped_column(default=utcnow)


class RoutineItem(Base):
    """A step in the baby's day, set by the parents (e.g. 14:00 Bottle 150 ml)."""

    __tablename__ = "routine_items"
    id: Mapped[uuid.UUID] = mapped_column(Uuid, primary_key=True, default=uuid.uuid4)
    baby_id: Mapped[uuid.UUID] = mapped_column(ForeignKey("babies.id", ondelete="CASCADE"), index=True)
    time_of_day: Mapped[str] = mapped_column(String(5))          # "14:00", local time
    kind: Mapped[str] = mapped_column(String(15))                # feed | diaper | nap | medicine | bath | play | custom
    title: Mapped[str] = mapped_column(String(120))
    details: Mapped[str | None] = mapped_column(Text)            # e.g. "150 ml formula", "5 ml Calpol"
    days: Mapped[list] = mapped_column(default=list)             # 0=Mon .. 6=Sun; empty = every day
    active: Mapped[bool] = mapped_column(Boolean, default=True)
    created_at: Mapped[datetime] = mapped_column(default=utcnow)


class RoutinePrompt(Base):
    """When a routine step was announced / reported missed on a given day (so it happens once)."""

    __tablename__ = "routine_prompts"
    item_id: Mapped[uuid.UUID] = mapped_column(ForeignKey("routine_items.id", ondelete="CASCADE"), primary_key=True)
    day: Mapped[date] = mapped_column(Date, primary_key=True)
    prompted_at: Mapped[datetime | None] = mapped_column(nullable=True)
    missed_at: Mapped[datetime | None] = mapped_column(nullable=True)


class Medicine(Base):
    __tablename__ = "medicines"
    id: Mapped[uuid.UUID] = mapped_column(Uuid, primary_key=True, default=uuid.uuid4)
    baby_id: Mapped[uuid.UUID] = mapped_column(ForeignKey("babies.id", ondelete="CASCADE"), index=True)
    name: Mapped[str] = mapped_column(String(200))
    ingredient: Mapped[str | None] = mapped_column(String(100))  # generic name, e.g. paracetamol
    strength: Mapped[str | None] = mapped_column(String(100))  # "120 mg/5 ml", "400 IU/ml"
    form: Mapped[str | None] = mapped_column(String(50))  # syrup, drops, tablet ...
    measure: Mapped[str | None] = mapped_column(String(20))  # syringe | dropper | spoon | cup | tablet
    instructions: Mapped[str | None] = mapped_column(Text)
    as_needed: Mapped[bool] = mapped_column(default=False)  # SOS / PRN: no fixed times
    as_needed_amount: Mapped[float | None] = mapped_column(Float)
    as_needed_unit: Mapped[str | None] = mapped_column(String(20))
    min_hours_between: Mapped[float | None] = mapped_column(Float)
    max_per_day: Mapped[int | None] = mapped_column(Integer)
    status: Mapped[str] = mapped_column(String(20), default="pending_review")  # pending_review | approved | stopped
    source: Mapped[str] = mapped_column(String(20), default="manual")  # manual | prescription_scan
    prescription_id: Mapped[uuid.UUID | None] = mapped_column(Uuid)
    unclear: Mapped[list] = mapped_column(JSON, default=list)  # fields the scan could not read: [{field, note}]
    check: Mapped[list] = mapped_column(JSON, default=list)  # dose-check findings
    approved_by: Mapped[uuid.UUID | None] = mapped_column(Uuid)
    created_at: Mapped[datetime] = mapped_column(default=utcnow)


class DoseSchedule(Base):
    __tablename__ = "dose_schedules"
    id: Mapped[uuid.UUID] = mapped_column(Uuid, primary_key=True, default=uuid.uuid4)
    medicine_id: Mapped[uuid.UUID] = mapped_column(ForeignKey("medicines.id", ondelete="CASCADE"), index=True)
    time_of_day: Mapped[str] = mapped_column(String(5))  # "09:00"
    amount: Mapped[float] = mapped_column(Float)
    unit: Mapped[str] = mapped_column(String(20))
    start_date: Mapped[date] = mapped_column(Date)
    end_date: Mapped[date | None] = mapped_column(Date)


class Prescription(Base):
    __tablename__ = "prescriptions"
    id: Mapped[uuid.UUID] = mapped_column(Uuid, primary_key=True, default=uuid.uuid4)
    baby_id: Mapped[uuid.UUID] = mapped_column(ForeignKey("babies.id", ondelete="CASCADE"), index=True)
    photo_id: Mapped[uuid.UUID | None] = mapped_column(Uuid)
    doctor: Mapped[str | None] = mapped_column(String(200))
    written_on: Mapped[str | None] = mapped_column(String(40))
    raw: Mapped[dict] = mapped_column(JSON, default=dict)  # what the reader returned
    created_by: Mapped[uuid.UUID | None] = mapped_column(Uuid)
    created_at: Mapped[datetime] = mapped_column(default=utcnow)


class Photo(Base):
    """Photos people take in the family app: dose proof, symptoms, prescriptions, certificates."""

    __tablename__ = "photos"
    id: Mapped[uuid.UUID] = mapped_column(Uuid, primary_key=True, default=uuid.uuid4)
    baby_id: Mapped[uuid.UUID] = mapped_column(ForeignKey("babies.id", ondelete="CASCADE"), index=True)
    kind: Mapped[str] = mapped_column(String(20))  # dose | symptom | prescription | vaccine | milestone | other
    content_type: Mapped[str] = mapped_column(String(40))
    size_bytes: Mapped[int] = mapped_column(Integer)
    path: Mapped[str] = mapped_column(String(300))
    created_by: Mapped[uuid.UUID | None] = mapped_column(Uuid)
    created_at: Mapped[datetime] = mapped_column(default=utcnow)


class VaccineRecord(Base):
    __tablename__ = "vaccine_records"
    __table_args__ = (UniqueConstraint("baby_id", "code"),)
    id: Mapped[uuid.UUID] = mapped_column(Uuid, primary_key=True, default=uuid.uuid4)
    baby_id: Mapped[uuid.UUID] = mapped_column(ForeignKey("babies.id", ondelete="CASCADE"), index=True)
    code: Mapped[str] = mapped_column(String(30))
    given_on: Mapped[date] = mapped_column(Date)
    photo_id: Mapped[uuid.UUID | None] = mapped_column(Uuid)
    note: Mapped[str | None] = mapped_column(Text)
    logged_by: Mapped[uuid.UUID | None] = mapped_column(Uuid)


class MilestoneRecord(Base):
    __tablename__ = "milestone_records"
    __table_args__ = (UniqueConstraint("baby_id", "code"),)
    id: Mapped[uuid.UUID] = mapped_column(Uuid, primary_key=True, default=uuid.uuid4)
    baby_id: Mapped[uuid.UUID] = mapped_column(ForeignKey("babies.id", ondelete="CASCADE"), index=True)
    code: Mapped[str] = mapped_column(String(40))
    achieved_on: Mapped[date] = mapped_column(Date)
    photo_id: Mapped[uuid.UUID | None] = mapped_column(Uuid)
    clip_id: Mapped[uuid.UUID | None] = mapped_column(Uuid)
    note: Mapped[str | None] = mapped_column(Text)


class Reminder(Base):
    """A reminder or alert that must happen once (dose prompts, missed doses, vaccine reminders)."""

    __tablename__ = "reminders"
    baby_id: Mapped[uuid.UUID] = mapped_column(Uuid, primary_key=True)
    key: Mapped[str] = mapped_column(String(120), primary_key=True)
    created_at: Mapped[datetime] = mapped_column(default=utcnow)


class AlertText(Base):
    """An alert's wording in one language, written by NOEMA-Reasoner (or the templates)."""

    __tablename__ = "alert_texts"
    alert_id: Mapped[uuid.UUID] = mapped_column(Uuid, primary_key=True)
    lang: Mapped[str] = mapped_column(String(5), primary_key=True)
    title: Mapped[str] = mapped_column(String(300))
    message: Mapped[str] = mapped_column(Text)
    source: Mapped[str] = mapped_column(String(20))  # reasoner | gemini | template
    created_at: Mapped[datetime] = mapped_column(default=utcnow)


class Story(Base):
    """A day's story in one language (past days are kept; today's is refreshed)."""

    __tablename__ = "stories"
    baby_id: Mapped[uuid.UUID] = mapped_column(Uuid, primary_key=True)
    day: Mapped[date] = mapped_column(Date, primary_key=True)
    lang: Mapped[str] = mapped_column(String(5), primary_key=True)
    text: Mapped[str] = mapped_column(Text)
    source: Mapped[str] = mapped_column(String(20))
    facts: Mapped[dict] = mapped_column(JSON, default=dict)
    created_at: Mapped[datetime] = mapped_column(default=utcnow)


class VoiceAsset(Base):
    """Audio the room phone can play or a family member can hear: a parent's recording,
    a soothing clip in the parent's (cloned) voice, or a voice note and its translation."""

    __tablename__ = "voice_assets"
    id: Mapped[uuid.UUID] = mapped_column(Uuid, primary_key=True, default=uuid.uuid4)
    baby_id: Mapped[uuid.UUID] = mapped_column(ForeignKey("babies.id", ondelete="CASCADE"), index=True)
    kind: Mapped[str] = mapped_column(String(20))  # recording | soothe | note | note_translated
    title: Mapped[str | None] = mapped_column(String(200))
    text: Mapped[str | None] = mapped_column(Text)
    lang: Mapped[str | None] = mapped_column(String(5))
    content_type: Mapped[str] = mapped_column(String(40))
    path: Mapped[str] = mapped_column(String(300))
    size_bytes: Mapped[int] = mapped_column(Integer)
    created_by: Mapped[uuid.UUID | None] = mapped_column(Uuid)
    created_at: Mapped[datetime] = mapped_column(default=utcnow)


class VoiceNote(Base):
    """A spoken message between family members, translated into the listener's language."""

    __tablename__ = "voice_notes"
    id: Mapped[uuid.UUID] = mapped_column(Uuid, primary_key=True, default=uuid.uuid4)
    baby_id: Mapped[uuid.UUID] = mapped_column(ForeignKey("babies.id", ondelete="CASCADE"), index=True)
    sender_id: Mapped[uuid.UUID] = mapped_column(Uuid)
    to: Mapped[str] = mapped_column(String(20))  # caregivers | parents | family
    audio_id: Mapped[uuid.UUID] = mapped_column(Uuid)  # the sender's recording (VoiceAsset)
    transcript: Mapped[str | None] = mapped_column(Text)
    spoken_lang: Mapped[str | None] = mapped_column(String(5))
    translations: Mapped[dict] = mapped_column(JSON, default=dict)  # lang -> {text, audio_id}
    created_at: Mapped[datetime] = mapped_column(default=utcnow)


class McpConnection(Base):
    """Account-bound Remote MCP connection (Public slug, Static Bearer Token, or Scoped OAuth)."""

    __tablename__ = "mcp_connections"
    id: Mapped[uuid.UUID] = mapped_column(Uuid, primary_key=True, default=uuid.uuid4)
    user_id: Mapped[uuid.UUID] = mapped_column(ForeignKey("users.id", ondelete="CASCADE"), index=True)
    baby_id: Mapped[uuid.UUID | None] = mapped_column(ForeignKey("babies.id", ondelete="CASCADE"), nullable=True, index=True)
    name: Mapped[str] = mapped_column(String(120))
    scope: Mapped[str] = mapped_column(String(30), default="all")  # all | summary_only | health_only | care_only
    permission: Mapped[str] = mapped_column(String(20), default="read_only")  # read_only | read_write
    access_mode: Mapped[str] = mapped_column(String(20), default="token")  # public | token | oauth
    endpoint_slug: Mapped[str] = mapped_column(String(80), unique=True, index=True)
    token_prefix: Mapped[str] = mapped_column(String(24), default="")
    secret_hash: Mapped[str] = mapped_column(String(64), default="")
    created_at: Mapped[datetime] = mapped_column(default=utcnow)
    revoked_at: Mapped[datetime | None] = mapped_column(nullable=True)


class McpRefreshSession(Base):
    """Persisted OAuth 2.0 refresh token session for Remote MCP clients."""

    __tablename__ = "mcp_refresh_sessions"
    id: Mapped[uuid.UUID] = mapped_column(Uuid, primary_key=True, default=uuid.uuid4)
    user_id: Mapped[uuid.UUID] = mapped_column(ForeignKey("users.id", ondelete="CASCADE"), index=True)
    token_hash: Mapped[str] = mapped_column(String(64), unique=True, index=True)
    scope: Mapped[str] = mapped_column(String(120), default="noema:read noema:write")
    expires_at: Mapped[datetime]
    created_at: Mapped[datetime] = mapped_column(default=utcnow)
