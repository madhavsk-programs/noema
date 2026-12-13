"""Live connections.

/ws/device?token=<device token>
    Room phone. Sends envelopes (one object or a list); receives `command` and `signal`
    envelopes. Its `signal` envelopes (WebRTC answer / ICE) are relayed to viewing apps.
    Each message is answered with {"ack": [ids], "duplicates": [ids]} or {"error": "..."}.

/ws/app?token=<user token>&baby_id=<uuid>
    Family app / doctor dashboard. Receives every new envelope for the baby that the
    user's role may see. May send care_log, alert_update, command and signal envelopes, answered
    with {"ok": {...}} or {"error": "..."}.
"""

from __future__ import annotations

import logging
import uuid

from fastapi import APIRouter, HTTPException, WebSocket, WebSocketDisconnect
from pydantic import ValidationError

from noema_contract.models import EnvelopeAdapter, EnvelopeListAdapter, SignalEnvelope, Source

from ..db import get_database
from ..deps import device_from_token, membership_role, user_from_token
from ..hub import AppConn
from ..ingest import Fanout, IngestError, ingest
from ..roles import Perm
from .data import handle_app_envelope

router = APIRouter(tags=["live"])
log = logging.getLogger(__name__)

POLICY_VIOLATION = 1008


def _fanout(ws: WebSocket) -> Fanout:
    return Fanout(hub=ws.app.state.hub, notifier=ws.app.state.notifier)


@router.websocket("/ws/device")
async def device_socket(ws: WebSocket, token: str):
    db = get_database()
    async with db.sessionmaker() as session:
        device = await device_from_token(session, token)
    if device is None:
        await ws.close(code=POLICY_VIOLATION)
        return
    await ws.accept()
    hub = ws.app.state.hub
    await hub.add_device(device.baby_id, device.id, ws)
    try:
        while True:
            raw = await ws.receive_text()
            try:
                stripped = raw.lstrip()
                envs = (EnvelopeListAdapter.validate_json(raw) if stripped.startswith("[")
                        else [EnvelopeAdapter.validate_json(raw)])
            except ValidationError as e:
                await ws.send_json({"error": "invalid envelope", "details": e.errors(include_url=False)[:5]})
                continue
            acked, dupes = [], []
            try:
                async with db.sessionmaker() as session:
                    for env in envs:
                        if env.baby_id != device.baby_id or env.device_id != device.id or env.source != Source.room:
                            raise IngestError("envelope does not belong to this device")
                        if isinstance(env, SignalEnvelope):  # live video set-up: relay, don't store
                            await hub.broadcast(device.baby_id, env.model_dump(mode="json"), Perm.view_live)
                            acked.append(str(env.id))
                            continue
                        (acked if await ingest(session, env, _fanout(ws)) else dupes).append(str(env.id))
            except IngestError as e:
                await ws.send_json({"error": str(e), "ack": acked, "duplicates": dupes})
                continue
            await ws.send_json({"ack": acked, "duplicates": dupes})
    except WebSocketDisconnect:
        pass
    finally:
        await hub.remove_device(device.baby_id, device.id, ws)


@router.websocket("/ws/app")
async def app_socket(ws: WebSocket, token: str, baby_id: uuid.UUID):
    db = get_database()
    async with db.sessionmaker() as session:
        user = await user_from_token(session, token)
        role = await membership_role(session, user.id, baby_id) if user else None
    if user is None or role is None:
        await ws.close(code=POLICY_VIOLATION)
        return
    await ws.accept()
    hub = ws.app.state.hub
    conn = AppConn(ws=ws, user_id=user.id, role=role)
    await hub.add_app(baby_id, conn)
    await ws.send_json({"hello": {"baby_id": str(baby_id), "role": role,
                                  "devices_online": [str(d) for d in hub.online_devices(baby_id)]}})
    try:
        while True:
            raw = await ws.receive_text()
            try:
                env = EnvelopeAdapter.validate_json(raw)
            except ValidationError as e:
                await ws.send_json({"error": "invalid envelope", "details": e.errors(include_url=False)[:5]})
                continue
            if env.baby_id != baby_id:
                await ws.send_json({"error": "baby_id does not match this connection"})
                continue
            try:
                async with db.sessionmaker() as session:
                    result = await handle_app_envelope(env, role, user.id, session, _fanout(ws))
                await ws.send_json({"ok": result.model_dump(), "id": str(env.id)})
            except HTTPException as e:
                await ws.send_json({"error": e.detail, "id": str(env.id)})
    except WebSocketDisconnect:
        pass
    finally:
        await hub.remove_app(baby_id, conn)
