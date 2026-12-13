from __future__ import annotations

import uuid

from fastapi import APIRouter, Depends, HTTPException, status
from pydantic import BaseModel, Field
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from ..deps import current_user, get_session
from ..models import PushToken, User
from ..security import create_user_token, hash_password, verify_password

router = APIRouter(prefix="/v1", tags=["auth"])


class RegisterIn(BaseModel):
    name: str = Field(min_length=1, max_length=120)
    email: str = Field(min_length=3, max_length=254)
    password: str = Field(min_length=8, max_length=200)
    language: str = "en"


class LoginIn(BaseModel):
    email: str
    password: str


class TokenOut(BaseModel):
    token: str
    user_id: uuid.UUID


class MeOut(BaseModel):
    id: uuid.UUID
    name: str
    email: str
    language: str


class PushTokenIn(BaseModel):
    token: str = Field(min_length=10, max_length=300)
    platform: str = "android"


@router.post("/auth/register", response_model=TokenOut, status_code=201)
async def register(body: RegisterIn, session: AsyncSession = Depends(get_session)):
    email = body.email.strip().lower()
    if (await session.execute(select(User).where(User.email == email))).scalar_one_or_none():
        raise HTTPException(status.HTTP_409_CONFLICT, "email already registered")
    user = User(name=body.name, email=email, password_hash=hash_password(body.password), language=body.language)
    session.add(user)
    await session.commit()
    return TokenOut(token=create_user_token(user.id), user_id=user.id)


@router.post("/auth/login", response_model=TokenOut)
async def login(body: LoginIn, session: AsyncSession = Depends(get_session)):
    user = (await session.execute(select(User).where(User.email == body.email.strip().lower()))).scalar_one_or_none()
    if user is None or not verify_password(body.password, user.password_hash):
        raise HTTPException(status.HTTP_401_UNAUTHORIZED, "wrong email or password")
    return TokenOut(token=create_user_token(user.id), user_id=user.id)


@router.get("/me", response_model=MeOut)
async def me(user: User = Depends(current_user)):
    return MeOut(id=user.id, name=user.name, email=user.email, language=user.language)


@router.post("/me/push-tokens", status_code=204)
async def add_push_token(
    body: PushTokenIn, user: User = Depends(current_user), session: AsyncSession = Depends(get_session)
):
    existing = await session.get(PushToken, body.token)
    if existing:
        existing.user_id = user.id
        existing.platform = body.platform
    else:
        session.add(PushToken(token=body.token, user_id=user.id, platform=body.platform))
    await session.commit()


