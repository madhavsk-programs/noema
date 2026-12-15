"""Account-bound Remote MCP Connections and Access Policy engine.

Mirrors Rowe's Connections architecture:
- Three access modes:
  1. `public`  — secret high-entropy capability URL (`/mcp/c/{endpoint_slug}`)
  2. `token`   — static Bearer token (`Authorization: Bearer noema_mcp_...`)
  3. `oauth`   — scoped OAuth 2.0 Bearer JWT (`/mcp/c/{connection_id}`)
- Scopes: `all`, `summary_only`, `health_only`, `care_only`
- Permissions: `read_only`, `read_write`
- Optional single-baby lock (`baby_id`) on top of the user's NOEMA role permissions.
"""

from __future__ import annotations

import hmac
import uuid
from dataclasses import dataclass
from datetime import datetime, timezone
from typing import Literal

from fastapi import APIRouter, Depends, HTTPException, Request, status
from fastapi.responses import JSONResponse
from pydantic import BaseModel, Field
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from . import models as m
from .config import get_settings
from .deps import current_user, get_session, membership_role
from .security import decode_mcp_token, new_opaque_token, sha256_hex

SCOPE_ALL = "all"
SCOPE_SUMMARY_ONLY = "summary_only"
SCOPE_HEALTH_ONLY = "health_only"
SCOPE_CARE_ONLY = "care_only"

PERM_READ_ONLY = "read_only"
PERM_READ_WRITE = "read_write"

ACCESS_PUBLIC = "public"
ACCESS_TOKEN = "token"
ACCESS_OAUTH = "oauth"

router = APIRouter(prefix="/v1/mcp", tags=["mcp-connections"])


def request_origin(request: Request) -> str:
    """Resolve the public HTTPS origin, respecting NOEMA_PUBLIC_URL and tunnel/proxy headers."""
    configured = get_settings().public_url
    if configured:
        return configured.rstrip("/")
    fwd_proto = request.headers.get("x-forwarded-proto")
    fwd_host = request.headers.get("x-forwarded-host")
    host = (fwd_host.split(",")[0].strip() if fwd_host else request.headers.get("host") or request.url.netloc)
    if fwd_proto:
        scheme = fwd_proto.split(",")[0].strip()
    elif host.startswith("localhost") or host.startswith("127.0.0.1") or host.startswith("testserver"):
        scheme = request.url.scheme or "http"
    else:
        scheme = "https"
    return f"{scheme}://{host}"


@dataclass
class AccessPolicy:
    user: m.User
    connection: m.McpConnection | None = None
    baby_id: uuid.UUID | None = None
    scope: str = SCOPE_ALL
    read_only: bool = False

    def can_write(self) -> bool:
        return not self.read_only

    def can_read_monitoring(self) -> bool:
        return self.scope in (SCOPE_ALL, SCOPE_SUMMARY_ONLY)

    def can_read_care(self) -> bool:
        return self.scope in (SCOPE_ALL, SCOPE_CARE_ONLY)

    def can_read_health(self) -> bool:
        return self.scope in (SCOPE_ALL, SCOPE_HEALTH_ONLY)

    def allows_baby(self, baby_id: uuid.UUID) -> bool:
        return self.baby_id is None or self.baby_id == baby_id


def full_user_policy(user: m.User) -> AccessPolicy:
    return AccessPolicy(user=user, connection=None, baby_id=None, scope=SCOPE_ALL, read_only=False)


def policy_from_connection(user: m.User, conn: m.McpConnection) -> AccessPolicy:
    return AccessPolicy(
        user=user,
        connection=conn,
        baby_id=conn.baby_id,
        scope=conn.scope or SCOPE_ALL,
        read_only=(conn.permission == PERM_READ_ONLY),
    )


def compute_connection_url(origin: str, conn: m.McpConnection) -> str:
    base = origin.rstrip("/")
    if conn.access_mode == ACCESS_PUBLIC:
        return f"{base}/mcp/c/{conn.endpoint_slug}"
    return f"{base}/mcp/c/{conn.id}"


def _serialize_connection(origin: str, conn: m.McpConnection) -> dict:
    return {
        "id": str(conn.id),
        "name": conn.name,
        "baby_id": str(conn.baby_id) if conn.baby_id else None,
        "scope": conn.scope,
        "permission": conn.permission,
        "access_mode": conn.access_mode,
        "token_prefix": conn.token_prefix or None,
        "endpoint_url": compute_connection_url(origin, conn),
        "created_at": conn.created_at.isoformat(),
    }


def _generate_secret(access_mode: str) -> tuple[str, str, str]:
    if access_mode == ACCESS_PUBLIC:
        return "", "", ""
    prefix = "noema_mcp_" if access_mode == ACCESS_TOKEN else "noema_cs_"
    plain = prefix + new_opaque_token()
    return plain, sha256_hex(plain), plain[:16]


async def lookup_connection_by_key(session: AsyncSession, conn_key: str) -> m.McpConnection | None:
    key = conn_key.strip()
    if not key:
        return None
    row = await session.execute(
        select(m.McpConnection).where(m.McpConnection.endpoint_slug == key, m.McpConnection.revoked_at.is_(None))
    )
    conn = row.scalar_one_or_none()
    if conn is not None:
        return conn
    try:
        conn_uuid = uuid.UUID(key)
    except ValueError:
        return None
    row = await session.execute(
        select(m.McpConnection).where(m.McpConnection.id == conn_uuid, m.McpConnection.revoked_at.is_(None))
    )
    return row.scalar_one_or_none()


async def resolve_connection(
    session: AsyncSession,
    request: Request,
    conn_key: str,
) -> tuple[AccessPolicy | None, JSONResponse | None]:
    """Authenticate an incoming request to `/mcp/c/{conn_key}`."""
    conn = await lookup_connection_by_key(session, conn_key)
    if conn is None:
        return None, JSONResponse({"error": "connection not found or revoked"}, status_code=status.HTTP_404_NOT_FOUND)

    user = await session.get(m.User, conn.user_id)
    if user is None:
        return None, JSONResponse({"error": "connection owner not found"}, status_code=status.HTTP_404_NOT_FOUND)

    origin = request_origin(request)
    auth = request.headers.get("authorization", "")

    if conn.access_mode == ACCESS_PUBLIC:
        if not hmac.compare_digest(conn_key.strip(), conn.endpoint_slug):
            return None, JSONResponse(
                {"error": "public connection requires its secret capability URL"},
                status_code=status.HTTP_401_UNAUTHORIZED,
            )
        return policy_from_connection(user, conn), None

    if conn.access_mode == ACCESS_TOKEN:
        if not auth.startswith("Bearer "):
            return None, JSONResponse(
                {"error": "missing Bearer connection token (Authorization: Bearer <token>)"},
                status_code=status.HTTP_401_UNAUTHORIZED,
                headers={"WWW-Authenticate": 'Bearer realm="NOEMA Connection Token"'},
            )
        raw_token = auth.removeprefix("Bearer ").strip()
        if not conn.secret_hash or not hmac.compare_digest(sha256_hex(raw_token), conn.secret_hash):
            return None, JSONResponse(
                {"error": "invalid or rotated connection token"},
                status_code=status.HTTP_401_UNAUTHORIZED,
                headers={"WWW-Authenticate": 'Bearer error="invalid_token", realm="NOEMA Connection Token"'},
            )
        return policy_from_connection(user, conn), None

    # Default: ACCESS_OAUTH
    meta_url = f"{origin}/.well-known/oauth-protected-resource{request.url.path}"
    if not auth.startswith("Bearer "):
        return None, JSONResponse(
            {"error": "missing OAuth Bearer token"},
            status_code=status.HTTP_401_UNAUTHORIZED,
            headers={"WWW-Authenticate": f'Bearer resource_metadata="{meta_url}"'},
        )
    raw_token = auth.removeprefix("Bearer ").strip()
    user_id = decode_mcp_token(raw_token)
    if user_id is None:
        return None, JSONResponse(
            {"error": "invalid or expired OAuth token"},
            status_code=status.HTTP_401_UNAUTHORIZED,
            headers={"WWW-Authenticate": f'Bearer error="invalid_token", resource_metadata="{meta_url}"'},
        )
    if user_id != conn.user_id:
        return None, JSONResponse(
            {"error": "token account does not match connection owner"},
            status_code=status.HTTP_403_FORBIDDEN,
        )
    return policy_from_connection(user, conn), None


# ------------------------------------------------------------------ CRUD API


class ConnectionCreateIn(BaseModel):
    name: str = Field(min_length=1, max_length=120)
    baby_id: uuid.UUID | None = None
    scope: Literal["all", "summary_only", "health_only", "care_only"] = "all"
    permission: Literal["read_only", "read_write"] = "read_only"
    access_mode: Literal["public", "token", "oauth"] = "token"


class ConnectionUpdateIn(BaseModel):
    name: str | None = Field(default=None, min_length=1, max_length=120)
    baby_id: uuid.UUID | None = None
    scope: Literal["all", "summary_only", "health_only", "care_only"] | None = None
    permission: Literal["read_only", "read_write"] | None = None
    access_mode: Literal["public", "token", "oauth"] | None = None
    rotate_secret: bool = False


@router.get("/connections")
async def list_connections(
    request: Request,
    user: m.User = Depends(current_user),
    session: AsyncSession = Depends(get_session),
):
    rows = (
        await session.execute(
            select(m.McpConnection)
            .where(m.McpConnection.user_id == user.id, m.McpConnection.revoked_at.is_(None))
            .order_by(m.McpConnection.created_at.desc())
        )
    ).scalars().all()
    origin = request_origin(request)
    return {"connections": [_serialize_connection(origin, c) for c in rows]}


@router.post("/connections", status_code=status.HTTP_201_CREATED)
async def create_connection(
    body: ConnectionCreateIn,
    request: Request,
    user: m.User = Depends(current_user),
    session: AsyncSession = Depends(get_session),
):
    if body.baby_id is not None:
        role = await membership_role(session, user.id, body.baby_id)
        if role is None:
            raise HTTPException(status.HTTP_404_NOT_FOUND, "baby not found")

    plain_secret, secret_hash, token_prefix = _generate_secret(body.access_mode)
    conn = m.McpConnection(
        user_id=user.id,
        baby_id=body.baby_id,
        name=body.name.strip(),
        scope=body.scope,
        permission=body.permission,
        access_mode=body.access_mode,
        endpoint_slug=new_opaque_token(),
        token_prefix=token_prefix,
        secret_hash=secret_hash,
    )
    session.add(conn)
    await session.commit()
    await session.refresh(conn)
    origin = request_origin(request)
    return {
        "connection": _serialize_connection(origin, conn),
        "secret_token": plain_secret or None,
    }


@router.put("/connections/{conn_id}")
async def update_connection(
    conn_id: uuid.UUID,
    body: ConnectionUpdateIn,
    request: Request,
    user: m.User = Depends(current_user),
    session: AsyncSession = Depends(get_session),
):
    conn = await session.get(m.McpConnection, conn_id)
    if conn is None or conn.user_id != user.id or conn.revoked_at is not None:
        raise HTTPException(status.HTTP_404_NOT_FOUND, "connection not found")

    if body.baby_id is not None:
        role = await membership_role(session, user.id, body.baby_id)
        if role is None:
            raise HTTPException(status.HTTP_404_NOT_FOUND, "baby not found")
        conn.baby_id = body.baby_id
    if body.name is not None:
        conn.name = body.name.strip()
    if body.scope is not None:
        conn.scope = body.scope
    if body.permission is not None:
        conn.permission = body.permission

    mode_changed = body.access_mode is not None and body.access_mode != conn.access_mode
    if body.access_mode is not None:
        conn.access_mode = body.access_mode

    plain_secret = ""
    if conn.access_mode == ACCESS_PUBLIC:
        if body.rotate_secret or mode_changed:
            conn.endpoint_slug = new_opaque_token()
        conn.secret_hash = ""
        conn.token_prefix = ""
    elif body.rotate_secret or mode_changed or not conn.secret_hash:
        plain_secret, conn.secret_hash, conn.token_prefix = _generate_secret(conn.access_mode)

    await session.commit()
    await session.refresh(conn)
    origin = request_origin(request)
    return {
        "connection": _serialize_connection(origin, conn),
        "secret_token": plain_secret or None,
    }


@router.delete("/connections/{conn_id}")
async def delete_connection(
    conn_id: uuid.UUID,
    user: m.User = Depends(current_user),
    session: AsyncSession = Depends(get_session),
):
    conn = await session.get(m.McpConnection, conn_id)
    if conn is None or conn.user_id != user.id or conn.revoked_at is not None:
        raise HTTPException(status.HTTP_404_NOT_FOUND, "connection not found")
    conn.revoked_at = datetime.now(timezone.utc)
    await session.commit()
    return {"ok": True}
