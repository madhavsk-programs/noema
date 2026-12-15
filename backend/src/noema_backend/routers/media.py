"""Snapshots, clips, Rewind, per-baby settings and the privacy view.

Video stays on the room phone. Only these leave it:
  * snapshots (small JPEGs per event)       if the parents turned `snapshots` on
  * event clips (the minute around urgent alerts) if `event_clips` is on
  * Rewind minutes                           only when a family member asks for them
Uploads are deleted automatically (see `retention_loop`).
"""

from __future__ import annotations

import asyncio
import json
import logging
import uuid
from datetime import datetime, timedelta, timezone
from pathlib import Path

from fastapi import APIRouter, Depends, File, Form, HTTPException, Request, UploadFile, status
from fastapi.responses import FileResponse
from pydantic import AwareDatetime, BaseModel, ValidationError
from sqlalchemy import delete, func, select, update
from sqlalchemy.ext.asyncio import AsyncSession

from noema_contract.models import ClipEnvelope, ClipInfo, CommandEnvelope, DeviceSettings, SetSettings, Source, Zone

from ..config import get_settings
from ..db import get_database
from ..deps import Access, baby_access, current_device, get_session
from ..ingest import to_utc
from ..models import Alert, Baby, Clip, Device, Event
from ..roles import Perm

router = APIRouter(prefix="/v1", tags=["media & settings"])
log = logging.getLogger(__name__)

CONTENT_TYPES = {"video/mp4": ".mp4", "image/jpeg": ".jpg"}


def clips_dir() -> Path:
    return Path(get_settings().data_dir) / "clips"


def baby_settings(baby: Baby) -> DeviceSettings:
    return DeviceSettings.model_validate(baby.settings or {})


# ------------------------------------------------------------------ room phone side


@router.get("/device/me")
async def device_me(device: Device = Depends(current_device), session: AsyncSession = Depends(get_session)):
    """What a room phone needs at start-up: its zones and the family's privacy settings."""
    baby = await session.get(Baby, device.baby_id)
    return {"device_id": str(device.id), "baby_id": str(device.baby_id), "baby_name": baby.name, "name": device.name,
            "room": device.room, "zones": device.zones or [], "settings": baby_settings(baby).model_dump()}


class ZonesIn(BaseModel):
    zones: list[Zone]


@router.put("/device/zones")
async def device_zones(body: ZonesIn, device: Device = Depends(current_device), session: AsyncSession = Depends(get_session)):
    """Zones drawn on the room phone's own screen (the camera view)."""
    device.zones = [z.model_dump(mode="json") for z in body.zones]
    await session.commit()
    return {"zones": device.zones}


@router.post("/device/clips", status_code=201)
async def upload_clip(
    request: Request,
    meta: str = Form(..., description="JSON: clip_id, kind, start, duration_s, event_id?, request_id?"),
    file: UploadFile = File(...),
    device: Device = Depends(current_device),
    session: AsyncSession = Depends(get_session),
):
    try:
        info = ClipInfo.model_validate({**json.loads(meta), "content_type": file.content_type or "", "size_bytes": 0})
    except (ValueError, ValidationError) as e:
        raise HTTPException(status.HTTP_422_UNPROCESSABLE_ENTITY, f"bad clip metadata: {e}") from e
    ext = CONTENT_TYPES.get(info.content_type)
    if ext is None:
        raise HTTPException(status.HTTP_415_UNSUPPORTED_MEDIA_TYPE, "only video/mp4 and image/jpeg")

    baby = await session.get(Baby, device.baby_id)
    s = baby_settings(baby)
    if info.kind in ("snapshot", "memory") and not s.snapshots:
        raise HTTPException(status.HTTP_403_FORBIDDEN, "snapshots are turned off by the parents")
    if info.kind == "event" and not s.event_clips:
        raise HTTPException(status.HTTP_403_FORBIDDEN, "event clips are turned off by the parents")
    if await session.get(Clip, info.clip_id):
        return {"clip_id": str(info.clip_id), "duplicate": True}

    folder = clips_dir() / str(device.baby_id)
    folder.mkdir(parents=True, exist_ok=True)
    path = folder / f"{info.clip_id}{ext}"
    limit = get_settings().max_upload_mb * 1024 * 1024
    size = 0
    with path.open("wb") as out:
        while chunk := await file.read(1024 * 256):
            size += len(chunk)
            if size > limit:
                out.close()
                path.unlink(missing_ok=True)
                raise HTTPException(status.HTTP_413_REQUEST_ENTITY_TOO_LARGE, "file too large")
            out.write(chunk)
    info.size_bytes = size

    session.add(Clip(
        id=info.clip_id, baby_id=device.baby_id, device_id=device.id, event_id=info.event_id,
        request_id=info.request_id, ts=to_utc(info.start), duration_s=info.duration_s, kind=info.kind,
        content_type=info.content_type, size_bytes=size, path=str(path),
    ))
    # Link snapshots / event clips to the alert raised for that event.
    if info.event_id and info.kind in ("snapshot", "event"):
        column = Alert.snapshot_id if info.kind == "snapshot" else Alert.clip_id
        alerts = (await session.execute(select(Alert).where(Alert.baby_id == device.baby_id))).scalars()
        for a in alerts:
            if str(info.event_id) in (a.source_event_ids or []):
                setattr(a, column.key, info.clip_id)
    await session.commit()

    env = ClipEnvelope(baby_id=device.baby_id, device_id=device.id, source=Source.backend,
                       ts=datetime.now(timezone.utc), payload=info)
    perm = Perm.view_timeline if info.kind == "snapshot" else Perm.view_live
    await request.app.state.hub.broadcast(device.baby_id, env.model_dump(mode="json"), perm)
    return {"clip_id": str(info.clip_id), "size_bytes": size}


# ------------------------------------------------------------------ family side


def _clip_out(c: Clip) -> dict:
    return {"clip_id": str(c.id), "device_id": str(c.device_id), "kind": c.kind, "start": to_utc(c.ts).isoformat(),
            "duration_s": c.duration_s, "content_type": c.content_type, "size_bytes": c.size_bytes,
            "event_id": str(c.event_id) if c.event_id else None, "request_id": c.request_id,
            "url": f"/v1/babies/{c.baby_id}/clips/{c.id}/file"}


def _can_see(access: Access, kind: str) -> bool:
    from ..roles import has_perm

    return has_perm(access.role, Perm.view_live) or (kind == "snapshot" and has_perm(access.role, Perm.view_timeline))


@router.get("/babies/{baby_id}/clips")
async def list_clips(
    kind: str | None = None,
    start: AwareDatetime | None = None,
    end: AwareDatetime | None = None,
    request_id: str | None = None,
    access: Access = Depends(baby_access),
    session: AsyncSession = Depends(get_session),
):
    end = to_utc(end) if end else datetime.now(timezone.utc) + timedelta(minutes=5)
    start = to_utc(start) if start else end - timedelta(hours=24)
    q = select(Clip).where(Clip.baby_id == access.baby_id, Clip.ts >= start, Clip.ts < end)
    if kind:
        q = q.where(Clip.kind == kind)
    if request_id:
        q = q.where(Clip.request_id == request_id)
    rows = (await session.execute(q.order_by(Clip.ts))).scalars().all()
    return [_clip_out(c) for c in rows if _can_see(access, c.kind)]


@router.get("/babies/{baby_id}/clips/{clip_id}/file")
async def clip_file(clip_id: uuid.UUID, access: Access = Depends(baby_access), session: AsyncSession = Depends(get_session)):
    c = await session.get(Clip, clip_id)
    if c is None or c.baby_id != access.baby_id or not _can_see(access, c.kind) or not Path(c.path).exists():
        raise HTTPException(status.HTTP_404_NOT_FOUND, "clip not found")
    return FileResponse(c.path, media_type=c.content_type, headers={"Cache-Control": "private, max-age=3600"})


@router.get("/babies/{baby_id}/settings")
async def get_baby_settings(access: Access = Depends(baby_access), session: AsyncSession = Depends(get_session)):
    return baby_settings(await session.get(Baby, access.baby_id)).model_dump()


@router.put("/babies/{baby_id}/settings")
async def put_baby_settings(
    body: DeviceSettings, request: Request,
    access: Access = Depends(baby_access), session: AsyncSession = Depends(get_session),
):
    access.require(Perm.manage_devices)
    baby = await session.get(Baby, access.baby_id)
    baby.settings = body.model_dump()
    await session.commit()
    cmd = CommandEnvelope(baby_id=access.baby_id, source=Source.family, ts=datetime.now(timezone.utc),
                          payload=SetSettings(settings=body))
    sent = await request.app.state.hub.send_to_devices(access.baby_id, cmd.model_dump(mode="json"))
    return {**body.model_dump(), "delivered_to_devices": sent}


@router.get("/babies/{baby_id}/privacy")
async def privacy(access: Access = Depends(baby_access), session: AsyncSession = Depends(get_session)):
    """What left the room phones in the last 24 hours, for the parents' privacy view."""
    access.require(Perm.view_live)
    since = datetime.now(timezone.utc) - timedelta(hours=24)
    events = (await session.execute(
        select(func.count()).select_from(Event).where(Event.baby_id == access.baby_id, Event.received_at >= since)
    )).scalar_one()
    uploads = (await session.execute(
        select(Clip.kind, func.count(), func.coalesce(func.sum(Clip.size_bytes), 0))
        .where(Clip.baby_id == access.baby_id, Clip.created_at >= since).group_by(Clip.kind)
    )).all()
    devices = (await session.execute(select(Device).where(Device.baby_id == access.baby_id))).scalars().all()
    return {
        "since": since.isoformat(),
        "events_received": events,
        "readings_per_device_per_day": 24 * 60,
        "uploads": {k: {"count": n, "bytes": int(b)} for k, n, b in uploads},
        "devices": [{
            "device_id": str(d.id), "name": d.name, "room": d.room,
            "frames_analysed": (d.last_heartbeat or {}).get("frames_analysed"),
            "bytes_sent": (d.last_heartbeat or {}).get("bytes_sent"),
            "video_uploaded_bytes": sum(int(b) for k, _, b in uploads if k in ("event", "rewind")),
        } for d in devices],
    }


# ------------------------------------------------------------------ retention


async def delete_expired(now: datetime | None = None) -> int:
    s = get_settings()
    now = now or datetime.now(timezone.utc)
    limits = {
        "rewind": now - timedelta(hours=s.keep_rewind_hours),
        "event": now - timedelta(days=s.keep_event_clip_days),
        "snapshot": now - timedelta(days=s.keep_snapshot_days),
        "memory": now - timedelta(days=365),
    }
    removed = 0
    async with get_database().sessionmaker() as session:
        for kind, before in limits.items():
            rows = (await session.execute(select(Clip).where(Clip.kind == kind, Clip.created_at < before))).scalars().all()
            for c in rows:
                Path(c.path).unlink(missing_ok=True)
            if rows:
                await session.execute(delete(Clip).where(Clip.id.in_([c.id for c in rows])))
                await session.execute(update(Alert).where(Alert.clip_id.in_([c.id for c in rows])).values(clip_id=None))
                removed += len(rows)
        await session.commit()
    return removed


async def retention_loop() -> None:
    while True:
        try:
            n = await delete_expired()
            if n:
                log.info("retention: deleted %d expired uploads", n)
        except Exception:
            log.exception("retention failed")
        await asyncio.sleep(3600)
