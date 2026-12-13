from __future__ import annotations

import uuid
from collections.abc import AsyncIterator
from dataclasses import dataclass

from fastapi import Depends, HTTPException, Request, status
from fastapi.security import HTTPAuthorizationCredentials, HTTPBearer
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from .db import get_database
from .ingest import Fanout
from .models import Device, Membership, User
from .roles import Perm, has_perm
from .security import decode_user_token, hash_device_token

bearer = HTTPBearer(auto_error=False)


async def get_session() -> AsyncIterator[AsyncSession]:
    async for s in get_database().session():
        yield s


def get_fanout(request: Request) -> Fanout:
    return Fanout(hub=request.app.state.hub, notifier=request.app.state.notifier)


def _token(creds: HTTPAuthorizationCredentials | None) -> str:
    if creds is None:
        raise HTTPException(status.HTTP_401_UNAUTHORIZED, "missing token")
    return creds.credentials


async def user_from_token(session: AsyncSession, token: str) -> User | None:
    user_id = decode_user_token(token)
    return await session.get(User, user_id) if user_id else None


async def device_from_token(session: AsyncSession, token: str) -> Device | None:
    row = await session.execute(select(Device).where(Device.token_hash == hash_device_token(token)))
    return row.scalar_one_or_none()


async def current_user(
    creds: HTTPAuthorizationCredentials | None = Depends(bearer),
    session: AsyncSession = Depends(get_session),
) -> User:
    user = await user_from_token(session, _token(creds))
    if user is None:
        raise HTTPException(status.HTTP_401_UNAUTHORIZED, "invalid token")
    return user


async def current_device(
    creds: HTTPAuthorizationCredentials | None = Depends(bearer),
    session: AsyncSession = Depends(get_session),
) -> Device:
    device = await device_from_token(session, _token(creds))
    if device is None:
        raise HTTPException(status.HTTP_401_UNAUTHORIZED, "invalid device token")
    return device


async def membership_role(session: AsyncSession, user_id: uuid.UUID, baby_id: uuid.UUID) -> str | None:
    row = await session.execute(
        select(Membership.role).where(Membership.user_id == user_id, Membership.baby_id == baby_id)
    )
    return row.scalar_one_or_none()


@dataclass
class Access:
    user: User
    baby_id: uuid.UUID
    role: str

    def require(self, perm: Perm) -> None:
        if not has_perm(self.role, perm):
            raise HTTPException(status.HTTP_403_FORBIDDEN, f"role '{self.role}' cannot {perm.value}")


async def baby_access(
    baby_id: uuid.UUID,
    user: User = Depends(current_user),
    session: AsyncSession = Depends(get_session),
) -> Access:
    role = await membership_role(session, user.id, baby_id)
    if role is None:
        raise HTTPException(status.HTTP_404_NOT_FOUND, "baby not found")
    return Access(user=user, baby_id=baby_id, role=role)
