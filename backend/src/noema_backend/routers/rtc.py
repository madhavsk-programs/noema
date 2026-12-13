"""ICE server list for live video (WebRTC), for both the viewing app and the room phone."""

from __future__ import annotations

from fastapi import APIRouter, Depends

from ..config import get_settings
from ..deps import current_device, current_user
from ..models import Device, User

router = APIRouter(prefix="/v1", tags=["live"])


def ice_servers() -> dict:
    s = get_settings()
    servers: list[dict] = [{"urls": s.stun_urls}]
    if s.turn_url:
        servers.append({"urls": [s.turn_url], "username": s.turn_username, "credential": s.turn_credential})
    return {"ice_servers": servers}


@router.get("/rtc-config")
async def rtc_config_for_user(_: User = Depends(current_user)):
    return ice_servers()


@router.get("/device/rtc-config")
async def rtc_config_for_device(_: Device = Depends(current_device)):
    return ice_servers()
