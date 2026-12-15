"""OAuth 2.0 Discovery, Dynamic Client Registration & PKCE (S256) for Remote MCP.

Mirrors Rowe's `mcp_oauth.go` so ChatGPT Web, Claude Web, Gemini, and other
Remote MCP clients can authenticate NOEMA users securely:
- `GET /.well-known/oauth-protected-resource` (RFC 9728)
- `GET /.well-known/oauth-authorization-server` (RFC 8414)
- `POST /oauth/register` (RFC 7591 Dynamic Client Registration)
- `GET/POST /oauth/authorize` (Login & consent page + PKCE S256)
- `POST /oauth/token` (`authorization_code`, `client_credentials`, `refresh_token`)
"""

from __future__ import annotations

import base64
import hashlib
import hmac
import html
import time
import uuid
from dataclasses import dataclass
from datetime import datetime, timedelta, timezone
from urllib.parse import parse_qsl, unquote, urlencode, urlparse, urlunparse

from fastapi import APIRouter, Depends, Request, status
from fastapi.responses import HTMLResponse, JSONResponse, RedirectResponse
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from . import models as m
from .config import get_settings
from .deps import get_session
from .mcp_connections import ACCESS_OAUTH, request_origin
from .security import (
    create_mcp_access_token,
    new_opaque_token,
    sha256_hex,
    verify_password,
)

router = APIRouter(tags=["mcp-oauth"])


@dataclass
class _OAuthClient:
    client_id: str
    client_name: str
    redirect_uris: list[str]
    created_at: int


@dataclass
class _OAuthCode:
    code: str
    client_id: str
    user_id: uuid.UUID
    email: str
    redirect_uri: str
    code_challenge: str
    code_challenge_method: str
    scope: str
    expires_at: float


# In-memory short-lived DCR clients & 5-minute auth codes (matches RoweServer's design).
_clients: dict[str, _OAuthClient] = {}
_codes: dict[str, _OAuthCode] = {}


def _prune_expired_codes() -> None:
    now = time.time()
    for code in [k for k, v in _codes.items() if v.expires_at < now]:
        _codes.pop(code, None)


def _oauth_error(code: str, description: str, http_status: int = status.HTTP_400_BAD_REQUEST) -> JSONResponse:
    return JSONResponse({"error": code, "error_description": description}, status_code=http_status)


def _extract_basic_credentials(request: Request) -> tuple[str, str] | None:
    auth = request.headers.get("authorization", "")
    if not auth.startswith("Basic "):
        return None
    try:
        raw = base64.b64decode(auth.removeprefix("Basic ").strip()).decode("utf-8")
        client_id, client_secret = raw.split(":", 1)
        return unquote(client_id), unquote(client_secret)
    except Exception:
        return None


async def _lookup_oauth_connection(session: AsyncSession, client_id: str) -> m.McpConnection | None:
    cid = client_id.strip()
    if not cid:
        return None
    try:
        conn_uuid = uuid.UUID(cid)
    except ValueError:
        return None
    row = await session.execute(
        select(m.McpConnection).where(
            m.McpConnection.id == conn_uuid,
            m.McpConnection.revoked_at.is_(None),
            m.McpConnection.access_mode == ACCESS_OAUTH,
        )
    )
    return row.scalar_one_or_none()


def _verify_connection_secret(conn: m.McpConnection, secret: str) -> bool:
    if not conn.secret_hash or not secret:
        return False
    return hmac.compare_digest(sha256_hex(secret), conn.secret_hash)


async def _lookup_client_name(session: AsyncSession, client_id: str) -> str:
    if client_id in _clients and _clients[client_id].client_name:
        return _clients[client_id].client_name
    conn = await _lookup_oauth_connection(session, client_id)
    if conn and conn.name:
        return conn.name
    return "MCP Client"


async def _issue_tokens(session: AsyncSession, user: m.User, scope: str) -> JSONResponse:
    settings = get_settings()
    access_token = create_mcp_access_token(user.id, user.email, ttl_seconds=settings.mcp_access_ttl_seconds)
    raw_refresh = new_opaque_token()
    now = datetime.now(timezone.utc)
    refresh_row = m.McpRefreshSession(
        user_id=user.id,
        token_hash=sha256_hex(raw_refresh),
        scope=scope or "noema:read noema:write",
        expires_at=now + timedelta(days=settings.mcp_refresh_days),
    )
    session.add(refresh_row)
    await session.commit()
    return JSONResponse(
        {
            "access_token": access_token,
            "token_type": "Bearer",
            "expires_in": settings.mcp_access_ttl_seconds,
            "refresh_token": raw_refresh,
            "scope": scope or "noema:read noema:write",
        },
        headers={"Cache-Control": "no-store"},
    )


def _render_authorize_page(
    *,
    client_id: str,
    client_name: str,
    redirect_uri: str,
    state: str,
    code_challenge: str,
    code_challenge_method: str,
    scope: str,
    email: str = "",
    error: str = "",
) -> HTMLResponse:
    e = html.escape
    err_block = f'<div class="err">{e(error)}</div>' if error else ""
    body = f"""<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="utf-8" />
<meta name="viewport" content="width=device-width,initial-scale=1" />
<title>Connect {e(client_name)} to NOEMA</title>
<style>
  body {{ margin:0; min-height:100vh; display:flex; align-items:center; justify-content:center;
         background:#0b0c0f; color:#f5f5f7; font-family:-apple-system,BlinkMacSystemFont,"SF Pro Text",sans-serif; }}
  .card {{ width:100%; max-width:380px; padding:28px; border-radius:20px;
          background:rgba(28,30,36,0.92); border:1px solid rgba(255,255,255,0.10);
          box-shadow:0 24px 64px rgba(0,0,0,0.45); }}
  h1 {{ margin:0 0 8px; font-size:20px; font-weight:650; }}
  p {{ margin:0 0 20px; font-size:13.5px; color:#a1a6b3; line-height:1.45; }}
  label {{ display:block; font-size:12.5px; font-weight:500; color:#c8cdd8; margin-bottom:6px; }}
  input[type=email], input[type=password] {{
    width:100%; box-sizing:border-box; padding:11px 13px; margin-bottom:14px; border-radius:11px;
    border:1px solid rgba(255,255,255,0.14); background:rgba(255,255,255,0.06); color:#fff; font-size:14px;
  }}
  button {{ width:100%; padding:12px; border:none; border-radius:12px; background:#f5f5f7; color:#0b0c0f;
           font-size:14.5px; font-weight:600; cursor:pointer; }}
  button:hover {{ opacity:0.92; }}
  .err {{ margin-bottom:14px; padding:10px 12px; border-radius:10px; background:rgba(239,68,68,0.16);
         color:#fca5a5; font-size:13px; border:1px solid rgba(239,68,68,0.30); }}
  .note {{ margin-top:14px; font-size:11.5px; color:#7d8392; text-align:center; }}
</style>
</head>
<body>
  <div class="card">
    <h1>Connect {e(client_name)} to NOEMA</h1>
    <p>Sign in with your NOEMA account to let <strong>{e(client_name)}</strong> access your baby monitoring data according to your NOEMA role.</p>
    {err_block}
    <form method="POST" action="/oauth/authorize">
      <input type="hidden" name="client_id" value="{e(client_id)}" />
      <input type="hidden" name="redirect_uri" value="{e(redirect_uri)}" />
      <input type="hidden" name="state" value="{e(state)}" />
      <input type="hidden" name="code_challenge" value="{e(code_challenge)}" />
      <input type="hidden" name="code_challenge_method" value="{e(code_challenge_method)}" />
      <input type="hidden" name="scope" value="{e(scope)}" />
      <label for="email">NOEMA Email</label>
      <input id="email" name="email" type="email" value="{e(email)}" required autocomplete="username" />
      <label for="password">Password</label>
      <input id="password" name="password" type="password" required autocomplete="current-password" />
      <button type="submit">Authorize Access</button>
    </form>
    <div class="note">Role-enforced via NOEMA Backend · Revoke anytime</div>
  </div>
</body>
</html>"""
    return HTMLResponse(body, headers={"Cache-Control": "no-store"})


# --------------------------------------------------------------- Discovery


@router.get("/.well-known/oauth-protected-resource")
@router.get("/.well-known/oauth-protected-resource/{rest:path}")
async def protected_resource_metadata(request: Request, rest: str = ""):
    origin = request_origin(request)
    resource_path = f"/{rest.lstrip('/')}" if rest.strip("/") else "/mcp"
    return {
        "resource": origin + resource_path,
        "authorization_servers": [origin],
        "bearer_methods_supported": ["header"],
        "scopes_supported": ["noema:read", "noema:write"],
        "resource_name": "NOEMA Baby Monitor MCP",
    }


@router.get("/.well-known/oauth-authorization-server")
async def authorization_server_metadata(request: Request):
    origin = request_origin(request)
    return {
        "issuer": origin,
        "authorization_endpoint": origin + "/oauth/authorize",
        "token_endpoint": origin + "/oauth/token",
        "registration_endpoint": origin + "/oauth/register",
        "response_types_supported": ["code"],
        "grant_types_supported": ["authorization_code", "refresh_token", "client_credentials"],
        "code_challenge_methods_supported": ["S256"],
        "token_endpoint_auth_methods_supported": ["none", "client_secret_post", "client_secret_basic"],
        "scopes_supported": ["noema:read", "noema:write"],
    }


# --------------------------------------------------- Dynamic Registration


@router.post("/oauth/register", status_code=status.HTTP_201_CREATED)
async def register_client(request: Request):
    try:
        payload = await request.json()
    except Exception:
        return JSONResponse({"error": "invalid client registration payload"}, status_code=status.HTTP_400_BAD_REQUEST)
    redirect_uris = payload.get("redirect_uris") or []
    if not isinstance(redirect_uris, list) or not redirect_uris:
        return JSONResponse({"error": "redirect_uris is required"}, status_code=status.HTTP_400_BAD_REQUEST)
    client_name = str(payload.get("client_name") or "").strip() or "MCP Client"
    client_id = "noema_mcp_" + uuid.uuid4().hex
    now_ts = int(time.time())
    _clients[client_id] = _OAuthClient(
        client_id=client_id,
        client_name=client_name,
        redirect_uris=[str(u) for u in redirect_uris],
        created_at=now_ts,
    )
    return JSONResponse(
        {
            "client_id": client_id,
            "client_name": client_name,
            "redirect_uris": redirect_uris,
            "grant_types": ["authorization_code", "refresh_token"],
            "response_types": ["code"],
            "token_endpoint_auth_method": "none",
            "client_id_issued_at": now_ts,
        },
        status_code=status.HTTP_201_CREATED,
    )


# -------------------------------------------------------------- Authorize


@router.get("/oauth/authorize")
async def authorize_get(request: Request, session: AsyncSession = Depends(get_session)):
    q = request.query_params
    redirect_uri = q.get("redirect_uri", "")
    if not redirect_uri:
        return JSONResponse({"error": "redirect_uri is required"}, status_code=status.HTTP_400_BAD_REQUEST)
    client_id = q.get("client_id", "")
    client_name = await _lookup_client_name(session, client_id)
    return _render_authorize_page(
        client_id=client_id,
        client_name=client_name,
        redirect_uri=redirect_uri,
        state=q.get("state", ""),
        code_challenge=q.get("code_challenge", ""),
        code_challenge_method=q.get("code_challenge_method", ""),
        scope=q.get("scope", ""),
    )


@router.post("/oauth/authorize")
async def authorize_post(request: Request, session: AsyncSession = Depends(get_session)):
    form = await request.form()
    client_id = str(form.get("client_id", ""))
    redirect_uri = str(form.get("redirect_uri", ""))
    state = str(form.get("state", ""))
    code_challenge = str(form.get("code_challenge", ""))
    code_challenge_method = str(form.get("code_challenge_method", ""))
    scope = str(form.get("scope", ""))
    email = str(form.get("email", "")).strip().lower()
    password = str(form.get("password", ""))

    if not redirect_uri:
        return JSONResponse({"error": "redirect_uri is required"}, status_code=status.HTTP_400_BAD_REQUEST)

    client_name = await _lookup_client_name(session, client_id)
    user = (await session.execute(select(m.User).where(m.User.email == email))).scalar_one_or_none()
    if user is None or not verify_password(password, user.password_hash):
        return _render_authorize_page(
            client_id=client_id,
            client_name=client_name,
            redirect_uri=redirect_uri,
            state=state,
            code_challenge=code_challenge,
            code_challenge_method=code_challenge_method,
            scope=scope,
            email=email,
            error="Invalid NOEMA email or password.",
        )

    _prune_expired_codes()
    code = new_opaque_token()
    _codes[code] = _OAuthCode(
        code=code,
        client_id=client_id,
        user_id=user.id,
        email=user.email,
        redirect_uri=redirect_uri,
        code_challenge=code_challenge,
        code_challenge_method=code_challenge_method,
        scope=scope,
        expires_at=time.time() + 300,
    )

    parsed = urlparse(redirect_uri)
    params = dict(parse_qsl(parsed.query, keep_blank_values=True))
    params["code"] = code
    if state:
        params["state"] = state
    target = urlunparse(parsed._replace(query=urlencode(params)))
    return RedirectResponse(url=target, status_code=status.HTTP_302_FOUND)


# ------------------------------------------------------------------ Token


@router.post("/oauth/token")
async def oauth_token(request: Request, session: AsyncSession = Depends(get_session)):
    content_type = request.headers.get("content-type", "").lower()
    if "application/json" in content_type:
        try:
            body = await request.json()
        except Exception:
            return _oauth_error("invalid_request", "invalid JSON payload")
    else:
        form = await request.form()
        body = {k: str(v) for k, v in form.items()}

    grant_type = str(body.get("grant_type") or "")
    code = str(body.get("code") or "")
    redirect_uri = str(body.get("redirect_uri") or "")
    code_verifier = str(body.get("code_verifier") or "")
    refresh_token = str(body.get("refresh_token") or "")
    client_id = str(body.get("client_id") or "")
    client_secret = str(body.get("client_secret") or "")
    scope = str(body.get("scope") or "")

    basic = _extract_basic_credentials(request)
    if basic is not None:
        if not client_id:
            client_id = basic[0]
        if not client_secret:
            client_secret = basic[1]

    if grant_type == "authorization_code":
        if not code:
            return _oauth_error("invalid_request", "code is required")
        rec = _codes.pop(code, None)
        if rec is None or rec.expires_at < time.time():
            return _oauth_error("invalid_grant", "authorization code invalid or expired")
        if rec.redirect_uri and redirect_uri and rec.redirect_uri != redirect_uri:
            return _oauth_error("invalid_grant", "redirect_uri mismatch")
        if rec.client_id and client_id and rec.client_id != client_id:
            return _oauth_error("invalid_client", "client_id mismatch", status.HTTP_401_UNAUTHORIZED)

        effective_client_id = rec.client_id or client_id
        conn = await _lookup_oauth_connection(session, effective_client_id)
        if conn is not None:
            if conn.user_id != rec.user_id:
                return _oauth_error("access_denied", "account does not match connection owner", status.HTTP_403_FORBIDDEN)
            if conn.secret_hash:
                if client_secret:
                    if not _verify_connection_secret(conn, client_secret):
                        return _oauth_error("invalid_client", "invalid client_secret", status.HTTP_401_UNAUTHORIZED)
                elif not rec.code_challenge:
                    return _oauth_error("invalid_client", "client_secret is required", status.HTTP_401_UNAUTHORIZED)

        if rec.code_challenge:
            if not code_verifier:
                return _oauth_error("invalid_grant", "code_verifier is required")
            digest = hashlib.sha256(code_verifier.encode("ascii")).digest()
            computed = base64.urlsafe_b64encode(digest).rstrip(b"=").decode("ascii")
            if not hmac.compare_digest(computed, rec.code_challenge):
                return _oauth_error("invalid_grant", "PKCE verification failed")

        user = await session.get(m.User, rec.user_id)
        if user is None:
            return _oauth_error("access_denied", "user not found", status.HTTP_403_FORBIDDEN)
        return await _issue_tokens(session, user, rec.scope)

    if grant_type == "client_credentials":
        if not client_id or not client_secret:
            return _oauth_error("invalid_client", "client_id and client_secret are required", status.HTTP_401_UNAUTHORIZED)
        conn = await _lookup_oauth_connection(session, client_id)
        if conn is None or not _verify_connection_secret(conn, client_secret):
            return _oauth_error("invalid_client", "invalid client_id or client_secret", status.HTTP_401_UNAUTHORIZED)
        user = await session.get(m.User, conn.user_id)
        if user is None:
            return _oauth_error("access_denied", "user not found", status.HTTP_403_FORBIDDEN)
        return await _issue_tokens(session, user, scope)

    if grant_type == "refresh_token":
        if not refresh_token:
            return _oauth_error("invalid_request", "refresh_token is required")
        if client_id and client_secret:
            conn = await _lookup_oauth_connection(session, client_id)
            if conn is not None and conn.secret_hash and not _verify_connection_secret(conn, client_secret):
                return _oauth_error("invalid_client", "invalid client_secret", status.HTTP_401_UNAUTHORIZED)

        token_hash = sha256_hex(refresh_token)
        sess = (
            await session.execute(select(m.McpRefreshSession).where(m.McpRefreshSession.token_hash == token_hash))
        ).scalar_one_or_none()
        now = datetime.now(timezone.utc)
        if sess is None:
            return _oauth_error("invalid_grant", "refresh token invalid or expired")
        exp = sess.expires_at if sess.expires_at.tzinfo else sess.expires_at.replace(tzinfo=timezone.utc)
        if exp < now:
            await session.delete(sess)
            await session.commit()
            return _oauth_error("invalid_grant", "refresh token invalid or expired")

        user_id = sess.user_id
        saved_scope = sess.scope
        await session.delete(sess)
        await session.commit()

        user = await session.get(m.User, user_id)
        if user is None:
            return _oauth_error("access_denied", "user not found", status.HTTP_403_FORBIDDEN)
        return await _issue_tokens(session, user, saved_scope)

    return _oauth_error(
        "unsupported_grant_type",
        "grant_type must be authorization_code, client_credentials, or refresh_token",
    )
