"""Storing envelopes and fanning them out. Room phones, apps, the engine and the
demo seeder all go through here, so every path behaves the same."""

from __future__ import annotations

import logging
import uuid
from dataclasses import dataclass, field
from datetime import datetime, timezone

from sqlalchemy import select, update
from sqlalchemy.ext.asyncio import AsyncSession

from noema_contract.models import (
    ALLOWED_SOURCES,
    AlertEnvelope,
    AlertUpdateEnvelope,
    CareLogEnvelope,
    CommandEnvelope,
    DetectionEnvelope,
    Envelope,
    HeartbeatEnvelope,
    ReadingEnvelope,
    SetZones,
    Severity,
)

from . import engine
from .hub import Hub
from .models import Alert, AlertAction, CareLog, Device, Event, Membership, PushToken, Reading
from .notify import Notifier, PushMessage
from .roles import Perm

log = logging.getLogger(__name__)


class IngestError(ValueError):
    pass


def to_utc(dt: datetime) -> datetime:
    """Stored times are UTC. SQLite returns them without tzinfo, so treat naive as UTC."""
    if dt.tzinfo is None:
        return dt.replace(tzinfo=timezone.utc)
    return dt.astimezone(timezone.utc)


# Which app permission is needed to receive each envelope type live.
LIVE_PERM: dict[str, Perm] = {
    "reading": Perm.view_readings,
    "detection": Perm.view_timeline,
    "heartbeat": Perm.view_live,
    "care_log": Perm.view_care_logs,
    "alert": Perm.view_alerts,
    "alert_update": Perm.view_alerts,
}

_STATUS_FOR_ACTION = {
    "with_baby": "acknowledged",
    "dismissed": "resolved",
    "resolved": "resolved",
    "escalated": "escalated",
}


def check_source(env: Envelope) -> None:
    allowed = ALLOWED_SOURCES[env.type]
    if env.source not in allowed:
        raise IngestError(f"source '{env.source}' may not send '{env.type}'")


async def _exists(session: AsyncSession, model, key) -> bool:
    return await session.get(model, key) is not None


async def store(session: AsyncSession, env: Envelope) -> bool:
    """Add one envelope to the session (no commit). Returns False if it was a duplicate.

    Commands are not stored here; see `forward_command`.
    """
    match env:
        case ReadingEnvelope():
            p = env.payload
            key = (env.baby_id, env.device_id, to_utc(p.window_start))
            if env.device_id is None:
                raise IngestError("reading needs device_id")
            if await _exists(session, Reading, key):
                return False
            session.add(Reading(
                baby_id=env.baby_id, device_id=env.device_id, ts=to_utc(p.window_start),
                window_seconds=p.window_seconds, cry_seconds=p.cry_seconds, cry_intensity=p.cry_intensity,
                cough_count=p.cough_count, movement=p.movement, sleep_state=p.sleep_state.value,
                baby_in_view=p.baby_in_view, baby_in_cot=p.baby_in_cot, adult_present=p.adult_present,
                noise_db=p.noise_db, light_lux=p.light_lux, breathing_rpm=p.breathing_rpm,
                pain_score=p.pain_score, video_quality=p.quality.video, audio_quality=p.quality.audio,
                camera_blocked=p.quality.camera_blocked,
            ))
            return True

        case DetectionEnvelope():
            if await _exists(session, Event, env.id):
                return False
            session.add(Event(
                id=env.id, baby_id=env.baby_id, device_id=env.device_id, ts=to_utc(env.ts),
                kind=env.payload.kind, confidence=env.payload.confidence,
                payload=env.payload.model_dump(mode="json"),
            ))
            return True

        case HeartbeatEnvelope():
            if env.device_id is None:
                raise IngestError("heartbeat needs device_id")
            await session.execute(
                update(Device).where(Device.id == env.device_id)
                .values(last_heartbeat=env.payload.model_dump(mode="json"), last_seen_at=to_utc(env.ts))
            )
            return True

        case CareLogEnvelope():
            if await _exists(session, CareLog, env.id):
                return False
            session.add(CareLog(
                id=env.id, baby_id=env.baby_id, ts=to_utc(env.payload.occurred_at), kind=env.payload.kind,
                payload=env.payload.model_dump(mode="json"), logged_by=env.payload.logged_by,
            ))
            return True

        case AlertEnvelope():
            a = env.payload
            if await _exists(session, Alert, a.alert_id):
                return False
            session.add(Alert(
                id=a.alert_id, baby_id=env.baby_id, ts=to_utc(env.ts), severity=a.severity.value,
                category=a.category, title=a.title, message=a.message,
                reasons=[r.model_dump(mode="json") for r in a.reasons],
                confidence_level=a.confidence.level.value, confidence_score=a.confidence.score,
                recommended_action=a.recommended_action,
                source_event_ids=[str(i) for i in a.source_event_ids],
                snapshot_id=a.snapshot_id, clip_id=a.clip_id,
                status=a.status.value, escalation_level=a.escalation_level, updated_at=to_utc(env.ts),
            ))
            return True

        case AlertUpdateEnvelope():
            u = env.payload
            if await _exists(session, AlertAction, env.id):
                return False
            alert = await session.get(Alert, u.alert_id)
            if alert is None or alert.baby_id != env.baby_id:
                raise IngestError("unknown alert")
            session.add(AlertAction(
                id=env.id, alert_id=u.alert_id, action=u.action, by_user_id=u.by_user_id,
                note=u.note, ts=to_utc(env.ts),
            ))
            new_status = _STATUS_FOR_ACTION.get(u.action)
            if new_status:
                alert.status = new_status
                alert.updated_at = to_utc(env.ts)
                if u.action == "escalated":
                    alert.escalation_level += 1
            return True

        case CommandEnvelope():
            raise IngestError("commands are forwarded, not stored")

    raise IngestError(f"unsupported envelope type {env.type}")  # pragma: no cover


@dataclass
class Fanout:
    hub: Hub
    notifier: Notifier
    pushed: list[str] = field(default_factory=list)


async def ingest(session: AsyncSession, env: Envelope, fan: Fanout) -> bool:
    """Validate the sender, store, commit, send live to apps, run the engine. Returns False on duplicate."""
    check_source(env)
    is_new = await store(session, env)
    await session.commit()
    if not is_new:
        return False

    await fan.hub.broadcast(env.baby_id, env.model_dump(mode="json"), LIVE_PERM[env.type])

    if env.type != "alert":
        for alert_env in await engine.on_envelope(session, env):
            await ingest(session, alert_env, fan)
    else:
        await push_alert(session, env, fan)
    return True


async def push_alert(session: AsyncSession, env: AlertEnvelope, fan: Fanout) -> None:
    a = env.payload
    if a.severity == Severity.info:
        return
    rows = await session.execute(
        select(PushToken.token)
        .join(Membership, Membership.user_id == PushToken.user_id)
        .where(Membership.baby_id == env.baby_id)
    )
    tokens = [t for (t,) in rows.all()]
    await fan.notifier.send(PushMessage(
        tokens=tokens, title=a.title, body=a.message,
        data={"alert_id": str(a.alert_id), "baby_id": str(env.baby_id), "severity": a.severity.value},
        urgent=a.severity in (Severity.urgent, Severity.emergency),
    ))
    fan.pushed.append(str(a.alert_id))


async def forward_command(session: AsyncSession, env: CommandEnvelope, hub: Hub) -> int:
    """Send a command to the baby's room phones (one, if device_id is set). set_zones is also saved."""
    check_source(env)
    if isinstance(env.payload, SetZones):
        q = select(Device).where(Device.baby_id == env.baby_id)
        if env.device_id:
            q = q.where(Device.id == env.device_id)
        for dev in (await session.execute(q)).scalars():
            dev.zones = [z.model_dump(mode="json") for z in env.payload.zones]
        await session.commit()
    return await hub.send_to_devices(env.baby_id, env.model_dump(mode="json"), env.device_id)


def new_id() -> uuid.UUID:
    return uuid.uuid4()
