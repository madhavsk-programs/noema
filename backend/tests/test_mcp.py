"""End-to-end tests for NOEMA's Rowe-style Remote MCP server (OAuth 2.0 + Connections + Streamable HTTP)."""

from __future__ import annotations

import base64
import hashlib
import json
from urllib.parse import parse_qs, urlparse

from conftest import now, reading


def _pkce_pair(verifier: str = "noema-test-verifier-1234567890-abcdef") -> tuple[str, str]:
    digest = hashlib.sha256(verifier.encode("ascii")).digest()
    challenge = base64.urlsafe_b64encode(digest).rstrip(b"=").decode("ascii")
    return verifier, challenge


def _rpc(client, url: str, method: str, params: dict | None = None, headers: dict | None = None, req_id: int = 1):
    body = {"jsonrpc": "2.0", "id": req_id, "method": method}
    if params is not None:
        body["params"] = params
    return client.post(url, json=body, headers=headers or {})


def test_oauth_discovery_dcr_pkce_and_mcp_root(client, family):
    # 1. Discovery endpoints (RFC 9728 + RFC 8414)
    prm = client.get("/.well-known/oauth-protected-resource")
    assert prm.status_code == 200
    assert prm.json()["resource"].endswith("/mcp")

    asm = client.get("/.well-known/oauth-authorization-server")
    assert asm.status_code == 200
    assert asm.json()["token_endpoint"].endswith("/oauth/token")
    assert "S256" in asm.json()["code_challenge_methods_supported"]

    # 2. Unauthenticated POST /mcp returns 401 with WWW-Authenticate resource_metadata
    unauth = _rpc(client, "/mcp", "initialize")
    assert unauth.status_code == 401
    assert "resource_metadata=" in unauth.headers.get("www-authenticate", "")

    # 3. Dynamic Client Registration (RFC 7591)
    reg = client.post(
        "/oauth/register",
        json={"client_name": "Claude Web", "redirect_uris": ["https://claude.ai/api/mcp/auth_callback"]},
    )
    assert reg.status_code == 201
    client_id = reg.json()["client_id"]
    assert client_id.startswith("noema_mcp_")

    # 4. Authorization Code + PKCE S256
    verifier, challenge = _pkce_pair()
    auth_get = client.get(
        "/oauth/authorize",
        params={
            "client_id": client_id,
            "redirect_uri": "https://claude.ai/api/mcp/auth_callback",
            "state": "xyz123",
            "code_challenge": challenge,
            "code_challenge_method": "S256",
            "scope": "noema:read noema:write",
        },
    )
    assert auth_get.status_code == 200
    assert "Claude Web" in auth_get.text

    auth_post = client.post(
        "/oauth/authorize",
        data={
            "client_id": client_id,
            "redirect_uri": "https://claude.ai/api/mcp/auth_callback",
            "state": "xyz123",
            "code_challenge": challenge,
            "code_challenge_method": "S256",
            "scope": "noema:read noema:write",
            "email": family["parent"]["email"],
            "password": "test-password-1",
        },
        follow_redirects=False,
    )
    assert auth_post.status_code == 302
    qs = parse_qs(urlparse(auth_post.headers["location"]).query)
    assert qs["state"] == ["xyz123"]
    code = qs["code"][0]

    # 5. Token exchange (PKCE verified)
    tok = client.post(
        "/oauth/token",
        data={
            "grant_type": "authorization_code",
            "code": code,
            "redirect_uri": "https://claude.ai/api/mcp/auth_callback",
            "client_id": client_id,
            "code_verifier": verifier,
        },
    )
    assert tok.status_code == 200, tok.text
    access_token = tok.json()["access_token"]
    refresh_token = tok.json()["refresh_token"]
    mcp_headers = {"Authorization": f"Bearer {access_token}"}

    # 6. Refresh token rotation works
    refreshed = client.post(
        "/oauth/token",
        data={"grant_type": "refresh_token", "refresh_token": refresh_token},
    )
    assert refreshed.status_code == 200
    assert refreshed.json()["access_token"]

    # 7. MCP initialize + tools/list + resources/read
    init = _rpc(client, "/mcp", "initialize", headers=mcp_headers)
    assert init.status_code == 200
    assert init.headers.get("mcp-session-id")
    assert init.json()["result"]["protocolVersion"] == "2025-03-26"

    tools_res = _rpc(client, "/mcp", "tools/list", headers=mcp_headers)
    tool_names = {t["name"] for t in tools_res.json()["result"]["tools"]}
    assert {"list_babies", "get_baby_home", "list_alerts", "log_care", "acknowledge_alert"} <= tool_names

    guide = _rpc(client, "/mcp", "resources/read", {"uri": "noema://docs/agent-guide"}, headers=mcp_headers)
    assert "NOEMA Remote MCP Agent Guide" in guide.json()["result"]["contents"][0]["text"]

    # 8. Ingest a reading, then call list_babies, get_baby_home, and log_care via MCP
    client.post("/v1/device/envelopes", headers=family["dh"], json=[reading(family, now(), sleep_state="asleep")])

    babies_res = _rpc(client, "/mcp", "tools/call", {"name": "list_babies", "arguments": {}}, headers=mcp_headers)
    babies_data = json.loads(babies_res.json()["result"]["content"][0]["text"])
    assert babies_data["count"] == 1
    assert babies_data["babies"][0]["name"] == "Aarav"

    log_res = _rpc(
        client,
        "/mcp",
        "tools/call",
        {
            "name": "log_care",
            "arguments": {"kind": "feed", "payload": {"method": "bottle", "amount_ml": 120}, "note": "via MCP"},
        },
        headers=mcp_headers,
    )
    assert log_res.json()["result"]["isError"] is False
    logs_res = _rpc(client, "/mcp", "tools/call", {"name": "list_care_logs", "arguments": {}}, headers=mcp_headers)
    logs_data = json.loads(logs_res.json()["result"]["content"][0]["text"])
    assert logs_data["count"] == 1
    assert logs_data["care_logs"][0]["payload"]["amount_ml"] == 120


def test_scoped_connections_token_public_and_readonly(client, family):
    parent_h = family["parent"]["h"]

    # Create a read-only Token Required connection locked to this baby
    created = client.post(
        "/v1/mcp/connections",
        headers=parent_h,
        json={
            "name": "Read-Only Agent",
            "baby_id": family["baby_id"],
            "scope": "summary_only",
            "permission": "read_only",
            "access_mode": "token",
        },
    )
    assert created.status_code == 201, created.text
    conn = created.json()["connection"]
    secret = created.json()["secret_token"]
    assert secret.startswith("noema_mcp_")
    path = urlparse(conn["endpoint_url"]).path

    # Missing token -> 401
    assert _rpc(client, path, "initialize").status_code == 401

    # Valid token -> tools filtered to summary_only + read_only (no log_care, no list_medicines)
    h = {"Authorization": f"Bearer {secret}"}
    tools = {t["name"] for t in _rpc(client, path, "tools/list", headers=h).json()["result"]["tools"]}
    assert "get_baby_home" in tools
    assert "log_care" not in tools
    assert "list_medicines" not in tools

    # Calling write tool directly is rejected
    denied = _rpc(
        client,
        path,
        "tools/call",
        {"name": "log_care", "arguments": {"kind": "diaper", "payload": {"wet": True, "dirty": False}}},
        headers=h,
    )
    assert denied.json()["result"]["isError"] is True
    assert "Read Only" in denied.json()["result"]["content"][0]["text"]

    # Create a Public secret-slug connection (no Authorization header needed)
    pub = client.post(
        "/v1/mcp/connections",
        headers=parent_h,
        json={"name": "Public Demo Link", "scope": "all", "permission": "read_only", "access_mode": "public"},
    )
    assert pub.status_code == 201
    pub_path = urlparse(pub.json()["connection"]["endpoint_url"]).path
    pub_res = _rpc(client, pub_path, "tools/call", {"name": "list_babies", "arguments": {}})
    assert pub_res.status_code == 200
    assert pub_res.json()["result"]["isError"] is False

    # Revoking the connection immediately returns 404
    del_res = client.delete(f"/v1/mcp/connections/{pub.json()['connection']['id']}", headers=parent_h)
    assert del_res.status_code == 200
    assert _rpc(client, pub_path, "ping").status_code == 404
