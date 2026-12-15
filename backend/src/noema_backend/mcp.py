"""Model Context Protocol (MCP 2025-03-26) Streamable HTTP server for NOEMA.

Mirrors Rowe's `mcp_handler.go` directly on FastAPI:
- `POST / GET / DELETE / OPTIONS /mcp`            — OAuth Bearer JWT (full user account, role-enforced)
- `POST / GET / DELETE / OPTIONS /mcp/c/{conn_key}` — Account-bound Connection (Public slug, Static Bearer Token, or Scoped OAuth)

Every tool enforces BOTH the connection's `AccessPolicy` (scope, read_only, optional baby lock)
AND the user's NOEMA `roles.py` permissions (`Perm.*` and `role_sees_alert`).
"""

from __future__ import annotations

import asyncio
import json
import uuid
from datetime import date, datetime, timedelta, timezone
from typing import Any

from fastapi import APIRouter, Depends, Request, Response, status
from fastapi.responses import JSONResponse, StreamingResponse
from pydantic import ValidationError
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from noema_contract.models import AlertUpdateEnvelope, CareLogEnvelope, Source

from . import models as m
from .baseline import tz
from .context import cry_context, months_old
from .deps import Access, get_fanout, get_session, membership_role
from .doctor import daily_trends
from .home import home as get_home_endpoint
from .ingest import Fanout, IngestError, ingest, to_utc
from .mcp_connections import (
    AccessPolicy,
    full_user_policy,
    request_origin,
    resolve_connection,
)
from .medicines import doses_today
from .reasoning import ask_facts, day_facts
from .roles import Perm, has_perm, role_sees_alert
from .routine import today_status as routine_today_status
from .security import decode_mcp_token
from .vaccines import status_list as vaccine_status_list

router = APIRouter(tags=["mcp"])

PROTOCOL_VERSION = "2025-03-26"
SERVER_NAME = "NOEMA Baby Monitor"
SERVER_VERSION = "1.0.0"


# --------------------------------------------------------------- Auth helpers


async def _authenticate_oauth(session: AsyncSession, request: Request) -> tuple[m.User | None, JSONResponse | None]:
    origin = request_origin(request)
    meta_url = f"{origin}/.well-known/oauth-protected-resource"
    auth = request.headers.get("authorization", "")
    if not auth.startswith("Bearer "):
        return None, JSONResponse(
            {"error": "missing Bearer token"},
            status_code=status.HTTP_401_UNAUTHORIZED,
            headers={"WWW-Authenticate": f'Bearer resource_metadata="{meta_url}"'},
        )
    token = auth.removeprefix("Bearer ").strip()
    user_id = decode_mcp_token(token)
    if user_id is None:
        return None, JSONResponse(
            {"error": "invalid or expired token"},
            status_code=status.HTTP_401_UNAUTHORIZED,
            headers={"WWW-Authenticate": f'Bearer error="invalid_token", resource_metadata="{meta_url}"'},
        )
    user = await session.get(m.User, user_id)
    if user is None:
        return None, JSONResponse(
            {"error": "user not found"},
            status_code=status.HTTP_401_UNAUTHORIZED,
            headers={"WWW-Authenticate": f'Bearer error="invalid_token", resource_metadata="{meta_url}"'},
        )
    return user, None


# ------------------------------------------------------------ HTTP Endpoints


@router.api_route("/mcp", methods=["GET", "POST", "DELETE", "OPTIONS"])
async def mcp_root(
    request: Request,
    session: AsyncSession = Depends(get_session),
    fan: Fanout = Depends(get_fanout),
):
    if request.method == "OPTIONS":
        return Response(status_code=status.HTTP_204_NO_CONTENT)
    user, err = await _authenticate_oauth(session, request)
    if err is not None or user is None:
        return err
    return await _handle_with_policy(request, session, fan, full_user_policy(user))


@router.api_route("/mcp/c/{conn_key}", methods=["GET", "POST", "DELETE", "OPTIONS"])
async def mcp_connection(
    conn_key: str,
    request: Request,
    session: AsyncSession = Depends(get_session),
    fan: Fanout = Depends(get_fanout),
):
    if request.method == "OPTIONS":
        return Response(status_code=status.HTTP_204_NO_CONTENT)
    policy, err = await resolve_connection(session, request, conn_key)
    if err is not None or policy is None:
        return err
    return await _handle_with_policy(request, session, fan, policy)


async def _handle_with_policy(
    request: Request,
    session: AsyncSession,
    fan: Fanout,
    policy: AccessPolicy,
) -> Response:
    if request.method == "DELETE":
        return Response(status_code=status.HTTP_204_NO_CONTENT)

    if request.method == "GET":
        async def _sse_stream():
            yield ": mcp-connected\n\n"
            try:
                while True:
                    await asyncio.sleep(15)
                    if await request.is_disconnected():
                        break
                    yield ": ping\n\n"
            except asyncio.CancelledError:
                return

        return StreamingResponse(
            _sse_stream(),
            media_type="text/event-stream",
            headers={
                "Cache-Control": "no-cache, no-transform",
                "X-Accel-Buffering": "no",
            },
        )

    if request.method != "POST":
        return Response(status_code=status.HTTP_405_METHOD_NOT_ALLOWED)

    try:
        rpc = await request.json()
    except Exception:
        return JSONResponse(
            {"jsonrpc": "2.0", "error": {"code": -32700, "message": "parse error"}},
            status_code=status.HTTP_400_BAD_REQUEST,
        )

    if not isinstance(rpc, dict) or not rpc.get("method"):
        return JSONResponse(
            {"jsonrpc": "2.0", "id": rpc.get("id") if isinstance(rpc, dict) else None,
             "error": {"code": -32600, "message": "invalid request"}},
            status_code=status.HTTP_400_BAD_REQUEST,
        )

    return await _dispatch_rpc(request, session, fan, policy, rpc)


# ----------------------------------------------------------- JSON-RPC Dispatch


async def _dispatch_rpc(
    request: Request,
    session: AsyncSession,
    fan: Fanout,
    policy: AccessPolicy,
    rpc: dict[str, Any],
) -> Response:
    session_id = request.headers.get("mcp-session-id") or uuid.uuid4().hex
    headers = {"Mcp-Session-Id": session_id}
    method = str(rpc.get("method", ""))
    req_id = rpc.get("id")
    params = rpc.get("params") or {}

    if method == "initialize":
        return JSONResponse(
            {
                "jsonrpc": "2.0",
                "id": req_id,
                "result": {
                    "protocolVersion": PROTOCOL_VERSION,
                    "capabilities": {
                        "tools": {"listChanged": False},
                        "resources": {"subscribe": False, "listChanged": False},
                    },
                    "serverInfo": {"name": SERVER_NAME, "version": SERVER_VERSION},
                    "instructions": _build_instructions(policy),
                },
            },
            headers=headers,
        )

    if method == "notifications/initialized":
        return Response(status_code=status.HTTP_202_ACCEPTED, headers=headers)

    if method == "ping":
        return JSONResponse({"jsonrpc": "2.0", "id": req_id, "result": {}}, headers=headers)

    if method == "tools/list":
        return JSONResponse(
            {"jsonrpc": "2.0", "id": req_id, "result": {"tools": _tool_definitions_for_policy(policy)}},
            headers=headers,
        )

    if method == "resources/list":
        return JSONResponse(
            {
                "jsonrpc": "2.0",
                "id": req_id,
                "result": {
                    "resources": [
                        {
                            "uri": "noema://docs/agent-guide",
                            "name": "NOEMA Agent Guide",
                            "description": "How to query baby state, alerts, care logs, medicines, and trends safely.",
                            "mimeType": "text/markdown",
                        },
                        {
                            "uri": "noema://workspace/overview",
                            "name": "NOEMA Workspace Overview",
                            "description": "Active caller permissions, scope, server time, and accessible babies.",
                            "mimeType": "application/json",
                        },
                    ]
                },
            },
            headers=headers,
        )

    if method == "resources/read":
        uri = str(params.get("uri") or "").strip()
        if not uri:
            return JSONResponse(
                {"jsonrpc": "2.0", "id": req_id, "error": {"code": -32602, "message": "uri is required"}},
                headers=headers,
            )
        if uri == "noema://docs/agent-guide":
            text = _build_agent_guide(policy)
            mime = "text/markdown"
        elif uri == "noema://workspace/overview":
            text = await _build_workspace_overview_json(session, policy)
            mime = "application/json"
        else:
            return JSONResponse(
                {"jsonrpc": "2.0", "id": req_id, "error": {"code": -32602, "message": f"unknown resource URI: {uri}"}},
                headers=headers,
            )
        return JSONResponse(
            {
                "jsonrpc": "2.0",
                "id": req_id,
                "result": {"contents": [{"uri": uri, "mimeType": mime, "text": text}]},
            },
            headers=headers,
        )

    if method == "tools/call":
        name = str(params.get("name") or "").strip()
        args = params.get("arguments") or {}
        if not name or not isinstance(args, dict):
            return JSONResponse(
                {"jsonrpc": "2.0", "id": req_id, "error": {"code": -32602, "message": "invalid tools/call params"}},
                headers=headers,
            )
        text, is_err = await _execute_tool(session, fan, policy, name, args)
        return JSONResponse(
            {
                "jsonrpc": "2.0",
                "id": req_id,
                "result": {
                    "content": [{"type": "text", "text": text}],
                    "isError": is_err,
                },
            },
            headers=headers,
        )

    return JSONResponse(
        {"jsonrpc": "2.0", "id": req_id, "error": {"code": -32601, "message": f"method not found: {method}"}},
        headers=headers,
    )


# ------------------------------------------------ Instructions & Tool Catalog


def _build_instructions(policy: AccessPolicy) -> str:
    mode = "Read-Only" if policy.read_only else "Read & Write"
    baby_note = f" Locked to baby {policy.baby_id}." if policy.baby_id else ""
    return (
        f"You are connected to NOEMA Baby Monitor ({mode}, scope='{policy.scope}').{baby_note} "
        "Start by calling `list_babies` (or `get_workspace_context`) to get baby_id values. "
        "Always ground answers in real readings, care logs, alerts, and medicines — never fabricate clinical advice."
    )


def _build_agent_guide(policy: AccessPolicy) -> str:
    return (
        "# NOEMA Remote MCP Agent Guide\n\n"
        f"- **Caller**: {policy.user.name} ({policy.user.email})\n"
        f"- **Scope**: `{policy.scope}`\n"
        f"- **Permission**: `{'read_only' if policy.read_only else 'read_write'}`\n"
        f"- **Baby Lock**: `{policy.baby_id or 'all accessible babies'}`\n\n"
        "## Recommended workflow\n"
        "1. Call `list_babies` to discover baby IDs and your NOEMA role for each baby.\n"
        "2. Call `get_baby_home` for live state (asleep/awake/crying, breathing RPM, today's rings, next-up).\n"
        "3. Use `list_alerts`, `get_cry_context`, `list_care_logs`, `get_doses_today`, `get_daily_trends`, "
        "or `ask_noema` for deeper questions.\n"
        "4. If write access is enabled, use `log_care` to record feeds/diapers/sleep/temperature/symptoms "
        "and `acknowledge_alert` to update open alerts.\n"
    )


def _tool_def(name: str, description: str, properties: dict[str, Any], required: list[str] | None = None) -> dict[str, Any]:
    return {
        "name": name,
        "description": description,
        "inputSchema": {
            "type": "object",
            "properties": properties,
            "required": required or [],
        },
    }


def _tool_definitions_for_policy(policy: AccessPolicy) -> list[dict[str, Any]]:
    baby_id_prop = {"type": "string", "description": "Baby UUID (optional if you only have access to one baby)."}
    tools: list[dict[str, Any]] = [
        _tool_def(
            "get_workspace_context",
            "Return caller's identity, active MCP permissions/scope, server time, and accessible babies.",
            {},
        ),
        _tool_def(
            "list_babies",
            "List all babies accessible to this user/connection with their age in months and caller's NOEMA role.",
            {},
        ),
    ]

    if policy.can_read_monitoring():
        tools.extend([
            _tool_def(
                "get_baby_home",
                "Get the baby's live at-a-glance status (asleep/awake/crying, breathing RPM, room, today's rings, next-up).",
                {"baby_id": baby_id_prop, "lang": {"type": "string", "description": "Language code: en, hi, or ta."}},
            ),
            _tool_def(
                "get_cry_context",
                "Get contextual hints for why the baby may be crying (time since last feed, wake window, diaper gap).",
                {"baby_id": baby_id_prop},
            ),
            _tool_def(
                "get_cry_patterns",
                "Analyse the baby's crying over recent days: by hour of day, the fussy peak, night share, likely reasons "
                "(hungry, tired, discomfort, pain, attention), episode counts and lengths, week-on-week change, and plain findings.",
                {"baby_id": baby_id_prop, "days": {"type": "integer", "description": "How many days back (3-60, default 14)."},
                 "lang": {"type": "string", "description": "Language code: en, hi, or ta."}},
            ),
            _tool_def(
                "list_alerts",
                "List recent NOEMA alerts filtered by status and role visibility.",
                {
                    "baby_id": baby_id_prop,
                    "status": {"type": "string", "enum": ["open", "acknowledged", "escalated", "resolved"]},
                    "hours": {"type": "integer", "description": "Lookback window in hours (default 168 / 7 days)."},
                },
            ),
            _tool_def(
                "get_timeline",
                "Get merged timeline of room detections, care logs, and alerts, newest first.",
                {
                    "baby_id": baby_id_prop,
                    "hours": {"type": "integer", "description": "Lookback window in hours (default 24)."},
                    "limit": {"type": "integer", "description": "Max items to return (default 50, max 200)."},
                },
            ),
            _tool_def(
                "get_readings",
                "Get 1-minute sensor readings (sleep_state, cry_seconds, movement, breathing_rpm, noise_db, light_lux).",
                {
                    "baby_id": baby_id_prop,
                    "hours": {"type": "integer", "description": "Lookback window in hours (default 6, max 72)."},
                    "limit": {"type": "integer", "description": "Max rows (default 120, max 500)."},
                },
            ),
            _tool_def(
                "ask_noema",
                "Gather structured facts for a natural-language question about the baby (sleep, crying, feeds, health).",
                {
                    "baby_id": baby_id_prop,
                    "question": {"type": "string", "description": "The parent or doctor question to answer."},
                },
                required=["question"],
            ),
        ])

    if policy.can_read_care():
        tools.extend([
            _tool_def(
                "list_care_logs",
                "List logged care events (feed, diaper, sleep, medicine, temperature, symptom, growth, activity).",
                {
                    "baby_id": baby_id_prop,
                    "kind": {"type": "string", "description": "Optional filter: feed, diaper, sleep, medicine, temperature, symptom, growth, activity."},
                    "hours": {"type": "integer", "description": "Lookback window in hours (default 24)."},
                },
            ),
            _tool_def(
                "get_routine_today",
                "Get today's daily routine schedule and completion status.",
                {"baby_id": baby_id_prop},
            ),
        ])

    if policy.can_read_health():
        tools.extend([
            _tool_def(
                "list_medicines",
                "List medicines for the baby (active/approved by default) with instructions and dose-check findings.",
                {
                    "baby_id": baby_id_prop,
                    "include_stopped": {"type": "boolean", "description": "Include stopped medicines (default false)."},
                },
            ),
            _tool_def(
                "get_doses_today",
                "Get today's scheduled and as-needed medicine doses with status (given, due, missed, upcoming).",
                {"baby_id": baby_id_prop},
            ),
            _tool_def(
                "get_vaccines",
                "Get immunization schedule status (given, due, overdue, soon).",
                {"baby_id": baby_id_prop},
            ),
            _tool_def(
                "get_daily_trends",
                "Get multi-day trends (sleep hours, cry minutes, feeds, wet diapers) for doctor/parent review.",
                {
                    "baby_id": baby_id_prop,
                    "days": {"type": "integer", "description": "Number of days (default 7, max 30)."},
                },
            ),
            _tool_def(
                "get_day_facts",
                "Get aggregated factual summary for a specific date (YYYY-MM-DD, default today).",
                {
                    "baby_id": baby_id_prop,
                    "day": {"type": "string", "description": "Date in YYYY-MM-DD (default today)."},
                },
            ),
        ])

    if policy.can_write():
        if policy.can_read_care():
            tools.append(
                _tool_def(
                    "log_care",
                    "Record a care log entry (feed, diaper, sleep, temperature, symptom, growth, activity) into NOEMA.",
                    {
                        "baby_id": baby_id_prop,
                        "kind": {
                            "type": "string",
                            "enum": ["feed", "diaper", "sleep", "temperature", "symptom", "growth", "activity"],
                        },
                        "payload": {
                            "type": "object",
                            "description": "Fields for the chosen kind (e.g. feed: {method, amount_ml}; diaper: {wet, dirty}; temperature: {celsius}).",
                        },
                        "note": {"type": "string", "description": "Optional free-text note."},
                        "occurred_at": {"type": "string", "description": "Optional ISO-8601 timestamp (defaults to now UTC)."},
                    },
                    required=["kind", "payload"],
                )
            )
        if policy.can_read_monitoring():
            tools.append(
                _tool_def(
                    "acknowledge_alert",
                    "Acknowledge, dismiss, or resolve an alert in NOEMA.",
                    {
                        "baby_id": baby_id_prop,
                        "alert_id": {"type": "string", "description": "UUID of the alert to update."},
                        "action": {
                            "type": "string",
                            "enum": ["with_baby", "dismissed", "resolved", "feedback_useful", "feedback_not_useful"],
                        },
                        "note": {"type": "string", "description": "Optional note."},
                    },
                    required=["alert_id", "action"],
                )
            )

    return tools


# ----------------------------------------------------------- Baby Resolution


async def _accessible_babies(session: AsyncSession, policy: AccessPolicy) -> list[tuple[m.Baby, str]]:
    rows = (
        await session.execute(
            select(m.Baby, m.Membership.role)
            .join(m.Membership, m.Membership.baby_id == m.Baby.id)
            .where(m.Membership.user_id == policy.user.id)
            .order_by(m.Baby.created_at)
        )
    ).all()
    return [(baby, role) for baby, role in rows if policy.allows_baby(baby.id)]


async def _resolve_baby_access(
    session: AsyncSession,
    policy: AccessPolicy,
    raw_baby_id: str | None,
    required_perm: Perm | None = None,
) -> tuple[m.Baby | None, Access | None, str | None]:
    if raw_baby_id:
        try:
            bid = uuid.UUID(str(raw_baby_id).strip())
        except ValueError:
            return None, None, "invalid baby_id UUID"
        if not policy.allows_baby(bid):
            return None, None, "requested baby_id is outside this connection's scope"
        role = await membership_role(session, policy.user.id, bid)
        if role is None:
            return None, None, "baby not found or no membership access"
        baby = await session.get(m.Baby, bid)
        if baby is None:
            return None, None, "baby not found"
    else:
        babies = await _accessible_babies(session, policy)
        if not babies:
            return None, None, "no accessible babies found for this account"
        if len(babies) > 1:
            names = ", ".join(f"{b.name} ({b.id})" for b, _ in babies)
            return None, None, f"multiple babies accessible; specify baby_id: {names}"
        baby, role = babies[0]

    if required_perm is not None and not has_perm(role, required_perm):
        return None, None, f"your NOEMA role '{role}' does not have permission '{required_perm.value}'"
    return baby, Access(user=policy.user, baby_id=baby.id, role=role), None


async def _build_workspace_overview_json(session: AsyncSession, policy: AccessPolicy) -> str:
    now = datetime.now(timezone.utc)
    babies = await _accessible_babies(session, policy)
    overview = {
        "server": SERVER_NAME,
        "serverTimeUtc": now.isoformat(),
        "user": {
            "id": str(policy.user.id),
            "name": policy.user.name,
            "email": policy.user.email,
            "language": policy.user.language,
        },
        "connection": {
            "id": str(policy.connection.id) if policy.connection else None,
            "name": policy.connection.name if policy.connection else "OAuth Full Account",
            "scope": policy.scope,
            "permission": "read_only" if policy.read_only else "read_write",
            "babyLock": str(policy.baby_id) if policy.baby_id else None,
        },
        "babies": [
            {
                "id": str(b.id),
                "name": b.name,
                "dateOfBirth": str(b.date_of_birth),
                "ageMonths": round(months_old(b.date_of_birth, now), 1),
                "role": role,
            }
            for b, role in babies
        ],
    }
    return json.dumps(overview, indent=2, default=str)


# ----------------------------------------------------------- Tool Execution


def _json_ok(data: Any) -> tuple[str, bool]:
    return json.dumps(data, indent=2, default=str), False


async def _execute_tool(
    session: AsyncSession,
    fan: Fanout,
    policy: AccessPolicy,
    name: str,
    args: dict[str, Any],
) -> tuple[str, bool]:
    now = datetime.now(timezone.utc)

    if name == "get_workspace_context":
        return await _build_workspace_overview_json(session, policy), False

    if name == "list_babies":
        babies = await _accessible_babies(session, policy)
        out = []
        for b, role in babies:
            latest = (
                await session.execute(
                    select(m.Reading.ts)
                    .where(m.Reading.baby_id == b.id, m.Reading.ts >= now - timedelta(minutes=5))
                    .order_by(m.Reading.ts.desc())
                    .limit(1)
                )
            ).scalar_one_or_none()
            out.append({
                "id": str(b.id),
                "name": b.name,
                "date_of_birth": str(b.date_of_birth),
                "age_months": round(months_old(b.date_of_birth, now), 1),
                "sex": b.sex,
                "allergies": b.allergies,
                "role": role,
                "monitor_online": latest is not None,
            })
        return _json_ok({"count": len(out), "babies": out})

    # ---- Monitoring & Summary tools ----

    if name == "get_baby_home":
        if not policy.can_read_monitoring():
            return f"connection scope '{policy.scope}' cannot read live monitoring summary", True
        _, access, err = await _resolve_baby_access(session, policy, args.get("baby_id"), Perm.view_care_logs)
        if err or access is None:
            return err or "access denied", True
        result = await get_home_endpoint(lang=args.get("lang"), access=access, session=session)
        return _json_ok(result)

    if name == "get_cry_patterns":
        if not policy.can_read_monitoring():
            return f"connection scope '{policy.scope}' cannot read cry patterns", True
        baby, _, err = await _resolve_baby_access(session, policy, args.get("baby_id"), Perm.view_readings)
        if err or baby is None:
            return err or "access denied", True
        from .crying import cry_patterns

        days = max(3, min(int(args.get("days") or 14), 60))
        return _json_ok({"baby_id": str(baby.id), "baby_name": baby.name,
                         **await cry_patterns(session, baby, days, now, str(args.get("lang") or "en"))})

    if name == "get_cry_context":
        if not policy.can_read_monitoring():
            return f"connection scope '{policy.scope}' cannot read cry context", True
        baby, _, err = await _resolve_baby_access(session, policy, args.get("baby_id"), Perm.view_care_logs)
        if err or baby is None:
            return err or "access denied", True
        hints = await cry_context(session, baby.id, now)
        return _json_ok({
            "baby_id": str(baby.id),
            "baby_name": baby.name,
            "hints": [
                {"label": h.label, "observed": h.observed, "usual": h.usual, "score": round(h.score, 2)}
                for h in hints
            ],
        })

    if name == "list_alerts":
        if not policy.can_read_monitoring():
            return f"connection scope '{policy.scope}' cannot read alerts", True
        baby, access, err = await _resolve_baby_access(session, policy, args.get("baby_id"), Perm.view_alerts)
        if err or baby is None or access is None:
            return err or "access denied", True
        hours = max(1, min(int(args.get("hours") or 168), 24 * 30))
        since = now - timedelta(hours=hours)
        q = select(m.Alert).where(m.Alert.baby_id == baby.id, m.Alert.ts >= since)
        if args.get("status"):
            q = q.where(m.Alert.status == str(args["status"]))
        rows = (await session.execute(q.order_by(m.Alert.ts.desc()).limit(100))).scalars().all()
        alerts_out = [
            {
                "alert_id": str(a.id),
                "ts": to_utc(a.ts).isoformat(),
                "severity": a.severity,
                "category": a.category,
                "title": a.title,
                "message": a.message,
                "status": a.status,
                "reasons": a.reasons,
                "recommended_action": a.recommended_action,
            }
            for a in rows
            if role_sees_alert(access.role, a.category)
        ]
        return _json_ok({"count": len(alerts_out), "alerts": alerts_out})

    if name == "get_timeline":
        if not policy.can_read_monitoring():
            return f"connection scope '{policy.scope}' cannot read timeline", True
        baby, _, err = await _resolve_baby_access(session, policy, args.get("baby_id"), Perm.view_timeline)
        if err or baby is None:
            return err or "access denied", True
        hours = max(1, min(int(args.get("hours") or 24), 24 * 7))
        limit = max(1, min(int(args.get("limit") or 50), 200))
        since = now - timedelta(hours=hours)
        items: list[dict[str, Any]] = []
        for e in (
            await session.execute(
                select(m.Event)
                .where(m.Event.baby_id == baby.id, m.Event.ts >= since)
                .order_by(m.Event.ts.desc())
                .limit(limit)
            )
        ).scalars():
            items.append({"type": "detection", "id": str(e.id), "ts": to_utc(e.ts).isoformat(), "kind": e.kind, "payload": e.payload})
        for c in (
            await session.execute(
                select(m.CareLog)
                .where(m.CareLog.baby_id == baby.id, m.CareLog.ts >= since)
                .order_by(m.CareLog.ts.desc())
                .limit(limit)
            )
        ).scalars():
            items.append({"type": "care_log", "id": str(c.id), "ts": to_utc(c.ts).isoformat(), "kind": c.kind, "payload": c.payload})
        for a in (
            await session.execute(
                select(m.Alert)
                .where(m.Alert.baby_id == baby.id, m.Alert.ts >= since)
                .order_by(m.Alert.ts.desc())
                .limit(limit)
            )
        ).scalars():
            items.append({
                "type": "alert",
                "id": str(a.id),
                "ts": to_utc(a.ts).isoformat(),
                "kind": a.category,
                "severity": a.severity,
                "title": a.title,
                "status": a.status,
            })
        items.sort(key=lambda x: x["ts"], reverse=True)
        return _json_ok({"count": len(items[:limit]), "items": items[:limit]})

    if name == "get_readings":
        if not policy.can_read_monitoring():
            return f"connection scope '{policy.scope}' cannot read sensor readings", True
        baby, _, err = await _resolve_baby_access(session, policy, args.get("baby_id"), Perm.view_readings)
        if err or baby is None:
            return err or "access denied", True
        hours = max(1, min(int(args.get("hours") or 6), 72))
        limit = max(1, min(int(args.get("limit") or 120), 500))
        since = now - timedelta(hours=hours)
        rows = (
            await session.execute(
                select(m.Reading)
                .where(m.Reading.baby_id == baby.id, m.Reading.ts >= since)
                .order_by(m.Reading.ts.desc())
                .limit(limit)
            )
        ).scalars().all()
        out = [
            {
                "ts": to_utc(r.ts).isoformat(),
                "sleep_state": r.sleep_state,
                "cry_seconds": r.cry_seconds,
                "movement": r.movement,
                "breathing_rpm": r.breathing_rpm,
                "baby_in_view": r.baby_in_view,
                "adult_present": r.adult_present,
                "noise_db": r.noise_db,
                "light_lux": r.light_lux,
                "cough_count": r.cough_count,
            }
            for r in reversed(rows)
        ]
        return _json_ok({"count": len(out), "readings": out})

    if name == "ask_noema":
        if not policy.can_read_monitoring():
            return f"connection scope '{policy.scope}' cannot query NOEMA facts", True
        question = str(args.get("question") or "").strip()
        if not question:
            return "question is required", True
        baby, _, err = await _resolve_baby_access(session, policy, args.get("baby_id"), Perm.view_care_logs)
        if err or baby is None:
            return err or "access denied", True
        facts = await ask_facts(session, baby, question, now)
        return _json_ok({"baby_id": str(baby.id), "question": question, "facts": facts})

    # ---- Care & Routine tools ----

    if name == "list_care_logs":
        if not policy.can_read_care():
            return f"connection scope '{policy.scope}' cannot read care logs", True
        baby, _, err = await _resolve_baby_access(session, policy, args.get("baby_id"), Perm.view_care_logs)
        if err or baby is None:
            return err or "access denied", True
        hours = max(1, min(int(args.get("hours") or 24), 24 * 30))
        since = now - timedelta(hours=hours)
        q = select(m.CareLog).where(m.CareLog.baby_id == baby.id, m.CareLog.ts >= since)
        if args.get("kind"):
            q = q.where(m.CareLog.kind == str(args["kind"]))
        rows = (await session.execute(q.order_by(m.CareLog.ts.desc()).limit(200))).scalars().all()
        out = [{"id": str(c.id), "ts": to_utc(c.ts).isoformat(), "kind": c.kind, "payload": c.payload} for c in rows]
        return _json_ok({"count": len(out), "care_logs": out})

    if name == "get_routine_today":
        if not policy.can_read_care():
            return f"connection scope '{policy.scope}' cannot read routine", True
        baby, _, err = await _resolve_baby_access(session, policy, args.get("baby_id"), Perm.view_care_logs)
        if err or baby is None:
            return err or "access denied", True
        items = await routine_today_status(session, baby.id, now)
        return _json_ok({"baby_id": str(baby.id), "count": len(items), "items": items})

    # ---- Health, Medicines & Trends tools ----

    if name == "list_medicines":
        if not policy.can_read_health():
            return f"connection scope '{policy.scope}' cannot read medicines", True
        baby, _, err = await _resolve_baby_access(session, policy, args.get("baby_id"), Perm.view_care_logs)
        if err or baby is None:
            return err or "access denied", True
        q = select(m.Medicine).where(m.Medicine.baby_id == baby.id)
        if not args.get("include_stopped"):
            q = q.where(m.Medicine.status != "stopped")
        meds = (await session.execute(q.order_by(m.Medicine.created_at.desc()))).scalars().all()
        out = [
            {
                "id": str(med.id),
                "name": med.name,
                "ingredient": med.ingredient,
                "strength": med.strength,
                "form": med.form,
                "instructions": med.instructions,
                "status": med.status,
                "as_needed": med.as_needed,
                "check": med.check,
            }
            for med in meds
        ]
        return _json_ok({"count": len(out), "medicines": out})

    if name == "get_doses_today":
        if not policy.can_read_health():
            return f"connection scope '{policy.scope}' cannot read medicine doses", True
        baby, _, err = await _resolve_baby_access(session, policy, args.get("baby_id"), Perm.view_care_logs)
        if err or baby is None:
            return err or "access denied", True
        doses = await doses_today(session, baby.id, now)
        return _json_ok({"baby_id": str(baby.id), "count": len(doses), "doses": doses})

    if name == "get_vaccines":
        if not policy.can_read_health():
            return f"connection scope '{policy.scope}' cannot read vaccine schedule", True
        baby, _, err = await _resolve_baby_access(session, policy, args.get("baby_id"), Perm.view_care_logs)
        if err or baby is None:
            return err or "access denied", True
        today = now.astimezone(tz()).date()
        vaccines = await vaccine_status_list(session, baby, today)
        return _json_ok({"baby_id": str(baby.id), "count": len(vaccines), "vaccines": vaccines})

    if name == "get_daily_trends":
        if not policy.can_read_health():
            return f"connection scope '{policy.scope}' cannot read daily trends", True
        baby, _, err = await _resolve_baby_access(session, policy, args.get("baby_id"), Perm.view_readings)
        if err or baby is None:
            return err or "access denied", True
        days = max(1, min(int(args.get("days") or 7), 30))
        end_day = now.astimezone(tz()).date()
        start_day = end_day - timedelta(days=days - 1)
        trends = await daily_trends(session, baby.id, start_day, end_day)
        return _json_ok({"baby_id": str(baby.id), "days": days, "trends": trends})

    if name == "get_day_facts":
        if not policy.can_read_health():
            return f"connection scope '{policy.scope}' cannot read daily facts", True
        baby, _, err = await _resolve_baby_access(session, policy, args.get("baby_id"), Perm.view_care_logs)
        if err or baby is None:
            return err or "access denied", True
        raw_day = str(args.get("day") or "").strip()
        if raw_day:
            try:
                target_day = date.fromisoformat(raw_day)
            except ValueError:
                return "day must be YYYY-MM-DD", True
        else:
            target_day = now.astimezone(tz()).date()
        facts = await day_facts(session, baby, target_day, now)
        return _json_ok({"baby_id": str(baby.id), "day": str(target_day), "facts": facts})

    # ---- Write tools ----

    if name == "log_care":
        if not policy.can_write():
            return "this connection is Read Only and cannot log care events", True
        if not policy.can_read_care():
            return f"connection scope '{policy.scope}' cannot log care events", True
        baby, access, err = await _resolve_baby_access(session, policy, args.get("baby_id"), Perm.write_care_logs)
        if err or baby is None or access is None:
            return err or "access denied", True

        kind = str(args.get("kind") or "").strip()
        payload = dict(args.get("payload") or {})
        payload["kind"] = kind
        payload["logged_by"] = str(policy.user.id)
        if args.get("note") and "note" not in payload:
            payload["note"] = str(args["note"])
        payload.setdefault("occurred_at", str(args.get("occurred_at") or now.isoformat()))

        source = Source.doctor if access.role == m.Role.doctor else Source.family
        try:
            env = CareLogEnvelope(
                baby_id=baby.id,
                source=source,
                ts=now,
                payload=payload,
            )
            created = await ingest(session, env, fan)
        except (ValidationError, IngestError) as exc:
            return f"invalid care log payload: {exc}", True
        return _json_ok({"ok": True, "id": str(env.id), "accepted": created, "kind": kind})

    if name == "acknowledge_alert":
        if not policy.can_write():
            return "this connection is Read Only and cannot update alerts", True
        if not policy.can_read_monitoring():
            return f"connection scope '{policy.scope}' cannot update alerts", True
        baby, access, err = await _resolve_baby_access(session, policy, args.get("baby_id"), Perm.ack_alerts)
        if err or baby is None or access is None:
            return err or "access denied", True

        alert_id_raw = str(args.get("alert_id") or "").strip()
        action = str(args.get("action") or "").strip()
        if not alert_id_raw or not action:
            return "alert_id and action are required", True
        source = Source.doctor if access.role == m.Role.doctor else Source.family
        try:
            env = AlertUpdateEnvelope(
                baby_id=baby.id,
                source=source,
                ts=now,
                payload={
                    "alert_id": alert_id_raw,
                    "action": action,
                    "by_user_id": str(policy.user.id),
                    "note": args.get("note"),
                },
            )
            created = await ingest(session, env, fan)
        except (ValidationError, IngestError) as exc:
            return f"invalid alert update: {exc}", True
        return _json_ok({"ok": True, "alert_id": alert_id_raw, "action": action, "accepted": created})

    return f"unknown tool: {name}", True
