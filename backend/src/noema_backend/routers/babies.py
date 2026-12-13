from __future__ import annotations

import uuid
from datetime import date, datetime, timedelta, timezone

from fastapi import APIRouter, Depends, HTTPException, Request, status
from pydantic import BaseModel, Field
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from ..config import get_settings
from ..deps import Access, baby_access, current_user, get_session
from ..ingest import to_utc
from ..models import Baby, Device, Membership, PairingCode, Role, User
from ..roles import PERMISSIONS, Perm
from ..security import new_device_token, new_pairing_code

router = APIRouter(prefix="/v1", tags=["babies & devices"])


class BabyIn(BaseModel):
    name: str = Field(min_length=1, max_length=120)
    date_of_birth: date
    sex: str | None = None
    blood_group: str | None = None
    allergies: list[str] = Field(default_factory=list)


class BabyOut(BaseModel):
    id: uuid.UUID
    name: str
    date_of_birth: date
    sex: str | None
    blood_group: str | None
    allergies: list[str]
    my_role: str
    my_permissions: list[str]


class MemberIn(BaseModel):
    email: str
    role: Role
    escalation_order: int = 0


class MemberOut(BaseModel):
    user_id: uuid.UUID
    name: str
    email: str
    role: str
    escalation_order: int


class PairingCodeOut(BaseModel):
    code: str
    expires_at: datetime
    qr_payload: str


class PairIn(BaseModel):
    code: str
    name: str = "Room phone"
    room: str = "Nursery"


class PairOut(BaseModel):
    device_id: uuid.UUID
    baby_id: uuid.UUID
    device_token: str


class DeviceOut(BaseModel):
    id: uuid.UUID
    name: str
    room: str
    zones: list
    last_seen_at: datetime | None
    last_heartbeat: dict | None
    online: bool


def _baby_out(b: Baby, role: str) -> BabyOut:
    return BabyOut(
        id=b.id, name=b.name, date_of_birth=b.date_of_birth, sex=b.sex, blood_group=b.blood_group,
        allergies=b.allergies or [], my_role=role, my_permissions=sorted(p.value for p in PERMISSIONS[role]),
    )


@router.post("/babies", response_model=BabyOut, status_code=201)
async def create_baby(body: BabyIn, user: User = Depends(current_user), session: AsyncSession = Depends(get_session)):
    baby = Baby(**body.model_dump())
    session.add(baby)
    await session.flush()
    session.add(Membership(user_id=user.id, baby_id=baby.id, role=Role.parent.value, escalation_order=1))
    await session.commit()
    return _baby_out(baby, Role.parent.value)


@router.get("/babies", response_model=list[BabyOut])
async def my_babies(user: User = Depends(current_user), session: AsyncSession = Depends(get_session)):
    rows = await session.execute(
        select(Baby, Membership.role).join(Membership, Membership.baby_id == Baby.id).where(Membership.user_id == user.id)
    )
    return [_baby_out(b, role) for b, role in rows.all()]


@router.get("/babies/{baby_id}", response_model=BabyOut)
async def get_baby(access: Access = Depends(baby_access), session: AsyncSession = Depends(get_session)):
    return _baby_out(await session.get(Baby, access.baby_id), access.role)


@router.get("/babies/{baby_id}/members", response_model=list[MemberOut])
async def list_members(access: Access = Depends(baby_access), session: AsyncSession = Depends(get_session)):
    rows = await session.execute(
        select(User, Membership).join(Membership, Membership.user_id == User.id)
        .where(Membership.baby_id == access.baby_id).order_by(Membership.escalation_order)
    )
    return [MemberOut(user_id=u.id, name=u.name, email=u.email, role=m.role, escalation_order=m.escalation_order)
            for u, m in rows.all()]


@router.post("/babies/{baby_id}/members", response_model=MemberOut, status_code=201)
async def add_member(body: MemberIn, access: Access = Depends(baby_access), session: AsyncSession = Depends(get_session)):
    access.require(Perm.manage_members)
    user = (await session.execute(select(User).where(User.email == body.email.strip().lower()))).scalar_one_or_none()
    if user is None:
        raise HTTPException(status.HTTP_404_NOT_FOUND, "no NOEMA account with that email yet")
    existing = (await session.execute(
        select(Membership).where(Membership.user_id == user.id, Membership.baby_id == access.baby_id)
    )).scalar_one_or_none()
    if existing:
        existing.role, existing.escalation_order = body.role.value, body.escalation_order
    else:
        session.add(Membership(user_id=user.id, baby_id=access.baby_id, role=body.role.value,
                               escalation_order=body.escalation_order))
    await session.commit()
    return MemberOut(user_id=user.id, name=user.name, email=user.email, role=body.role.value,
                     escalation_order=body.escalation_order)


# ---------------------------------------------------------------- room phones


@router.post("/babies/{baby_id}/pairing-codes", response_model=PairingCodeOut, status_code=201)
async def create_pairing_code(access: Access = Depends(baby_access), session: AsyncSession = Depends(get_session)):
    access.require(Perm.manage_devices)
    code = new_pairing_code()
    expires = datetime.now(timezone.utc) + timedelta(minutes=get_settings().pairing_code_minutes)
    session.add(PairingCode(code=code, baby_id=access.baby_id, created_by=access.user.id, expires_at=expires))
    await session.commit()
    return PairingCodeOut(code=code, expires_at=expires, qr_payload=f"noema://pair?code={code}")


@router.post("/devices/pair", response_model=PairOut, status_code=201)
async def pair_device(body: PairIn, session: AsyncSession = Depends(get_session)):
    pc = await session.get(PairingCode, body.code.strip().upper())
    now = datetime.now(timezone.utc)
    if pc is None or pc.used_at is not None or to_utc(pc.expires_at) < now:
        raise HTTPException(status.HTTP_400_BAD_REQUEST, "pairing code is invalid or expired")
    token, token_hash = new_device_token()
    device = Device(baby_id=pc.baby_id, name=body.name, room=body.room, token_hash=token_hash)
    session.add(device)
    pc.used_at = now
    await session.commit()
    return PairOut(device_id=device.id, baby_id=device.baby_id, device_token=token)


@router.get("/babies/{baby_id}/devices", response_model=list[DeviceOut])
async def list_devices(
    request: Request, access: Access = Depends(baby_access), session: AsyncSession = Depends(get_session)
):
    access.require(Perm.view_live)
    online = set(request.app.state.hub.online_devices(access.baby_id))
    rows = (await session.execute(select(Device).where(Device.baby_id == access.baby_id))).scalars().all()
    return [DeviceOut(id=d.id, name=d.name, room=d.room, zones=d.zones or [], last_seen_at=d.last_seen_at,
                      last_heartbeat=d.last_heartbeat, online=d.id in online) for d in rows]
