"""In-memory WebSocket hub: who is connected for each baby.

Single process is enough for the hackathon. For several backend processes, swap this
for Redis pub/sub behind the same methods.
"""

from __future__ import annotations

import asyncio
import logging
import uuid
from dataclasses import dataclass, field

from fastapi import WebSocket

from .roles import Perm, has_perm, role_sees_alert

log = logging.getLogger(__name__)


@dataclass(eq=False)
class AppConn:
    ws: WebSocket
    user_id: uuid.UUID
    role: str


@dataclass
class _BabyRoom:
    apps: set[AppConn] = field(default_factory=set)
    devices: dict[uuid.UUID, WebSocket] = field(default_factory=dict)


class Hub:
    def __init__(self) -> None:
        self._rooms: dict[uuid.UUID, _BabyRoom] = {}
        self._lock = asyncio.Lock()

    def _room(self, baby_id: uuid.UUID) -> _BabyRoom:
        return self._rooms.setdefault(baby_id, _BabyRoom())

    async def add_app(self, baby_id: uuid.UUID, conn: AppConn) -> None:
        async with self._lock:
            self._room(baby_id).apps.add(conn)

    async def remove_app(self, baby_id: uuid.UUID, conn: AppConn) -> None:
        async with self._lock:
            self._room(baby_id).apps.discard(conn)

    async def add_device(self, baby_id: uuid.UUID, device_id: uuid.UUID, ws: WebSocket) -> None:
        async with self._lock:
            self._room(baby_id).devices[device_id] = ws

    async def remove_device(self, baby_id: uuid.UUID, device_id: uuid.UUID, ws: WebSocket) -> None:
        async with self._lock:
            room = self._room(baby_id)
            if room.devices.get(device_id) is ws:
                del room.devices[device_id]

    def online_devices(self, baby_id: uuid.UUID) -> list[uuid.UUID]:
        return list(self._room(baby_id).devices)

    async def broadcast(self, baby_id: uuid.UUID, message: dict, perm: Perm | None = None, allow=None) -> int:
        """Send to every app connection for this baby whose role has `perm` (or passes `allow(role)`)."""
        sent = 0
        for conn in list(self._room(baby_id).apps):
            if perm is not None and not has_perm(conn.role, perm):
                continue
            if allow is not None and not allow(conn.role):
                continue
            if message.get("type") == "alert" and not role_sees_alert(conn.role, (message.get("payload") or {}).get("category")):
                continue
            try:
                await conn.ws.send_json(message)
                sent += 1
            except Exception:  # connection went away; its handler cleans up
                log.debug("app send failed", exc_info=True)
        return sent

    async def send_to_devices(self, baby_id: uuid.UUID, message: dict, device_id: uuid.UUID | None = None) -> int:
        sent = 0
        for dev_id, ws in list(self._room(baby_id).devices.items()):
            if device_id is not None and dev_id != device_id:
                continue
            try:
                await ws.send_json(message)
                sent += 1
            except Exception:
                log.debug("device send failed", exc_info=True)
        return sent
