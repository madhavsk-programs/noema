"""Sending envelopes in (room phones and apps) and reading history out."""

from __future__ import annotations

import uuid
from datetime import datetime, timedelta, timezone
from typing import Literal

from fastapi import APIRouter, Depends, HTTPException, Query, status
from pydantic import AwareDatetime, BaseModel
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from noema_contract.models import (
    AlertUpdateEnvelope,
    CareLogEnvelope,
    CommandEnvelope,
    Envelope,
    SignalEnvelope,
    Source,
)

from ..deps import Access, baby_access, current_device, get_fanout, get_session
from ..ingest import Fanout, IngestError, check_source, forward_command, ingest, to_utc
from ..models import Alert, CareLog, Device, Event, Reading
from ..roles import Perm, role_sees_alert

router = APIRouter(prefix="/v1", tags=["data"])


class IngestResult(BaseModel):
    accepted: int
    duplicates: int


class CommandResult(BaseModel):
    delivered_to_devices: int


# --------------------------------------------------------------------- in


@router.post("/device/envelopes", response_model=IngestResult)
async def device_envelopes(
    envelopes: list[Envelope],
    device: Device = Depends(current_device),
    session: AsyncSession = Depends(get_session),
    fan: Fanout = Depends(get_fanout),
):
    """Room phone sends readings, detections and heartbeats (also used to flush its offline buffer)."""
    accepted = dupes = 0
    for env in envelopes:
        if env.baby_id != device.baby_id or env.device_id != device.id or env.source != Source.room:
            raise HTTPException(status.HTTP_403_FORBIDDEN, "envelope does not belong to this device")
        try:
            if await ingest(session, env, fan):
                accepted += 1
            else:
                dupes += 1
        except IngestError as e:
            raise HTTPException(status.HTTP_422_UNPROCESSABLE_ENTITY, str(e)) from e
    return IngestResult(accepted=accepted, duplicates=dupes)


@router.post("/babies/{baby_id}/envelopes", response_model=IngestResult | CommandResult)
async def app_envelope(
    env: Envelope,
    access: Access = Depends(baby_access),
    session: AsyncSession = Depends(get_session),
    fan: Fanout = Depends(get_fanout),
):
    """Apps send care logs, alert acknowledgements/feedback and commands for the room phone."""
    if env.baby_id != access.baby_id:
        raise HTTPException(status.HTTP_400_BAD_REQUEST, "baby_id does not match the URL")
    return await handle_app_envelope(env, access.role, access.user.id, session, fan)


async def handle_app_envelope(env, role: str, user_id: uuid.UUID, session: AsyncSession, fan: Fanout):
    """Shared by REST and the app WebSocket."""
    from ..roles import has_perm

    def need(perm: Perm):
        if not has_perm(role, perm):
            raise HTTPException(status.HTTP_403_FORBIDDEN, f"role '{role}' cannot {perm.value}")

    try:
        match env:
            case CommandEnvelope() if env.payload.action == "rewind_request":
                need(Perm.view_live)  # watching the past is viewing, like live video...
                need(Perm.view_timeline)  # ...and history, which stays with the family (not the nanny)
                return CommandResult(delivered_to_devices=await forward_command(session, env, fan.hub))
            case CommandEnvelope():
                need(Perm.send_commands)
                return CommandResult(delivered_to_devices=await forward_command(session, env, fan.hub))
            case SignalEnvelope():
                need(Perm.view_live)
                if env.device_id is None:
                    raise HTTPException(status.HTTP_400_BAD_REQUEST, "signal needs the room phone's device_id")
                check_source(env)
                sent = await fan.hub.send_to_devices(env.baby_id, env.model_dump(mode="json"), env.device_id)
                return CommandResult(delivered_to_devices=sent)
            case CareLogEnvelope():
                need(Perm.write_care_logs)
                env.payload.logged_by = user_id
            case AlertUpdateEnvelope():
                need(Perm.ack_alerts)
                env.payload.by_user_id = user_id
            case _:
                raise HTTPException(status.HTTP_403_FORBIDDEN, f"apps cannot send '{env.type}'")
        new = await ingest(session, env, fan)
    except IngestError as e:
        raise HTTPException(status.HTTP_422_UNPROCESSABLE_ENTITY, str(e)) from e
    return IngestResult(accepted=int(new), duplicates=int(not new))


# -------------------------------------------------------------------- out


def _window(start: datetime | None, end: datetime | None, default_hours: int = 24) -> tuple[datetime, datetime]:
    end = to_utc(end) if end else datetime.now(timezone.utc)
    start = to_utc(start) if start else end - timedelta(hours=default_hours)
    if start >= end:
        raise HTTPException(status.HTTP_400_BAD_REQUEST, "start must be before end")
    return start, end


def _iso(dt: datetime) -> str:
    return to_utc(dt).isoformat()


@router.get("/babies/{baby_id}/readings")
async def readings(
    start: AwareDatetime | None = None,
    end: AwareDatetime | None = None,
    access: Access = Depends(baby_access),
    session: AsyncSession = Depends(get_session),
):
    access.require(Perm.view_readings)
    start, end = _window(start, end)
    rows = (await session.execute(
        select(Reading).where(Reading.baby_id == access.baby_id, Reading.ts >= start, Reading.ts < end)
        .order_by(Reading.ts)
    )).scalars().all()
    cols = [c.name for c in Reading.__table__.columns if c.name != "baby_id"]
    return [{c: (_iso(getattr(r, c)) if c == "ts" else getattr(r, c)) for c in cols} for r in rows]


@router.get("/babies/{baby_id}/timeline")
async def timeline(
    start: AwareDatetime | None = None,
    end: AwareDatetime | None = None,
    limit: int = Query(200, ge=1, le=2000),
    access: Access = Depends(baby_access),
    session: AsyncSession = Depends(get_session),
):
    """Detections, care logs and alerts merged, newest first."""
    access.require(Perm.view_timeline)
    start, end = _window(start, end)
    items: list[dict] = []
    for e in (await session.execute(
        select(Event).where(Event.baby_id == access.baby_id, Event.ts >= start, Event.ts < end)
        .order_by(Event.ts.desc()).limit(limit)
    )).scalars():
        items.append({"type": "detection", "id": str(e.id), "ts": _iso(e.ts), "kind": e.kind,
                      "device_id": str(e.device_id) if e.device_id else None, "payload": e.payload})
    for c in (await session.execute(
        select(CareLog).where(CareLog.baby_id == access.baby_id, CareLog.ts >= start, CareLog.ts < end)
        .order_by(CareLog.ts.desc()).limit(limit)
    )).scalars():
        items.append({"type": "care_log", "id": str(c.id), "ts": _iso(c.ts), "kind": c.kind, "payload": c.payload})
    for a in (await session.execute(
        select(Alert).where(Alert.baby_id == access.baby_id, Alert.ts >= start, Alert.ts < end)
        .order_by(Alert.ts.desc()).limit(limit)
    )).scalars():
        items.append({"type": "alert", "id": str(a.id), "ts": _iso(a.ts), "kind": a.category, "payload": _alert(a)})
    items.sort(key=lambda i: i["ts"], reverse=True)
    return items[:limit]


@router.get("/babies/{baby_id}/care-logs")
async def care_logs(
    start: AwareDatetime | None = None,
    end: AwareDatetime | None = None,
    kind: str | None = None,
    access: Access = Depends(baby_access),
    session: AsyncSession = Depends(get_session),
):
    access.require(Perm.view_care_logs)
    start, end = _window(start, end)
    q = select(CareLog).where(CareLog.baby_id == access.baby_id, CareLog.ts >= start, CareLog.ts < end)
    if kind:
        q = q.where(CareLog.kind == kind)
    rows = (await session.execute(q.order_by(CareLog.ts.desc()))).scalars().all()
    return [{"id": str(c.id), "ts": _iso(c.ts), "kind": c.kind, "payload": c.payload} for c in rows]


def _alert(a: Alert) -> dict:
    return {
        "alert_id": str(a.id), "ts": _iso(a.ts), "severity": a.severity, "category": a.category,
        "title": a.title, "message": a.message, "reasons": a.reasons,
        "confidence": {"level": a.confidence_level, "score": a.confidence_score},
        "recommended_action": a.recommended_action, "source_event_ids": a.source_event_ids,
        "snapshot_id": str(a.snapshot_id) if a.snapshot_id else None,
        "clip_id": str(a.clip_id) if a.clip_id else None,
        "status": a.status, "escalation_level": a.escalation_level, "updated_at": _iso(a.updated_at),
    }


@router.get("/babies/{baby_id}/alerts")
async def alerts(
    status_: Literal["open", "acknowledged", "escalated", "resolved"] | None = Query(None, alias="status"),
    start: AwareDatetime | None = None,
    end: AwareDatetime | None = None,
    access: Access = Depends(baby_access),
    session: AsyncSession = Depends(get_session),
):
    access.require(Perm.view_alerts)
    start, end = _window(start, end, default_hours=24 * 7)
    q = select(Alert).where(Alert.baby_id == access.baby_id, Alert.ts >= start, Alert.ts < end)
    if status_:
        q = q.where(Alert.status == status_)
    rows = (await session.execute(q.order_by(Alert.ts.desc()))).scalars()
    return [_alert(a) for a in rows if role_sees_alert(access.role, a.category)]


