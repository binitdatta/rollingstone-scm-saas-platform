#!/usr/bin/env python3
"""Talks to the gateway the way an agent framework does: with the official MCP Python SDK client.

    cd platform-services/mcp-gateway
    .venv/bin/python scripts/sdk_client_check.py                    # gateway on :7117
    .venv/bin/python scripts/sdk_client_check.py http://localhost:17117

1. gets a client-credentials token for scm-agent-acme-buyer (secret from infrastructure/.env, never printed);
2. connects to /mcp/procurement with the SDK's Streamable HTTP client, lists the tools and calls list_purchase_orders;
3. calls a tool it is not granted (expects isError with DENIED [NO_GRANT]);
4. shows what the gateway's token exchange gives purchase-order-service: it performs the same exchange with the
   gateway's own client (scm-mcp-gateway) and prints the claims of the result (never the token): the subject and
   azp are still the agent's, the audience is the service's.
Exit code 0 when every check passed.
"""
from __future__ import annotations

import asyncio
import base64
import json
import sys
import uuid

import httpx
import httpx2
from mcp import Client
from mcp.client.streamable_http import streamable_http_client

sys.path.insert(0, __file__.rsplit("/scripts/", 1)[0] + "/src")
from mcp_gateway.config import load_settings  # noqa: E402

BASE = sys.argv[1] if len(sys.argv) > 1 else "http://localhost:7117"
AGENT = "scm-agent-acme-buyer"
failures = 0


def check(cond: bool, label: str) -> None:
    global failures
    print(("  PASS " if cond else "  FAIL ") + label)
    failures += 0 if cond else 1


def claims(token: str) -> dict:
    part = token.split(".")[1]
    return json.loads(base64.urlsafe_b64decode(part + "=" * (-len(part) % 4)))


async def main() -> int:
    import os
    s = load_settings()
    token_url = s.issuer + "/protocol/openid-connect/token"
    async with httpx.AsyncClient(timeout=10) as http:
        r = await http.post(token_url, data={"grant_type": "client_credentials", "client_id": AGENT,
                                             "client_secret": os.environ.get("SCM_AGENT_ACME_BUYER_SECRET", "")})
        check(r.status_code == 200, f"token for {AGENT} (HTTP {r.status_code})")
        if r.status_code != 200:
            return 1
        agent_token = r.json()["access_token"]
        c = claims(agent_token)
        print(f"  agent token: sub={c['sub']} azp={c['azp']} aud={c.get('aud')} roles={c.get('roles')} tenant_id={c.get('tenant_id')}")

        run = str(uuid.uuid4())
        headers = {"Authorization": "Bearer " + agent_token, "X-Agent-Run-Id": run}
        print(f"\nMCP SDK client -> {BASE}/mcp/procurement (agent run {run})")
        async with httpx2.AsyncClient(headers=headers, timeout=30) as mcp_http:   # the SDK's transport uses httpx2
            async with Client(streamable_http_client(f"{BASE}/mcp/procurement", http_client=mcp_http)) as client:
                tools = await client.list_tools()
                names = sorted(t.name for t in tools.tools)
                print("  tools:", ", ".join(names))
                check(len(names) == 4 and "propose_purchase_order" in names, "four procurement tools listed (3 reads, 1 proposal)")
                res = await client.call_tool("list_purchase_orders", {"size": 3})
                check(not res.is_error, "list_purchase_orders answered")
                page = res.structured_content or {}
                print(f"  {page.get('totalElements')} purchase orders; first: "
                      + ", ".join(f"{p['poNumber']} {p['status']}" for p in page.get("content", [])))
            async with Client(streamable_http_client(f"{BASE}/mcp/orders", http_client=mcp_http)) as client:
                res = await client.call_tool("list_sales_orders", {"size": 1})
                text = " ".join(getattr(b, "text", "") for b in res.content)
                check(res.is_error and "DENIED [NO_GRANT]" in text, f"orders tool refused: {text[:90]}")

        print("\nToken exchange (what purchase-order-service receives)")
        r = await http.post(token_url, auth=(s.client_id, s.client_secret),
                            data={"grant_type": "urn:ietf:params:oauth:grant-type:token-exchange", "subject_token": agent_token,
                                  "subject_token_type": "urn:ietf:params:oauth:token-type:access_token",
                                  "requested_token_type": "urn:ietf:params:oauth:token-type:access_token",
                                  "audience": "scm-purchase-order-service"})
        check(r.status_code == 200, f"exchange answered HTTP {r.status_code}"
              + ("" if r.status_code == 200 else f": {r.json().get('error')} {r.json().get('error_description')}"))
        if r.status_code == 200:
            x = claims(r.json()["access_token"])
            print(f"  exchanged token: sub={x['sub']} azp={x.get('azp')} aud={x.get('aud')} roles={x.get('roles')} "
                  f"tenant_id={x.get('tenant_id')} lifetime={x['exp'] - x['iat']}s")
            check(x["sub"] == c["sub"], "subject is still the agent")
            check("scm-purchase-order-service" in ([x["aud"]] if isinstance(x["aud"], str) else x["aud"]), "audience is purchase-order-service")
            check("ai-agent" in (x.get("roles") or []), "role ai-agent kept (the service sees actor type AI_AGENT)")
            check(x.get("tenant_id") == c.get("tenant_id"), "tenant kept")
    print("\nALL PASSED" if failures == 0 else f"\n{failures} FAILED")
    return 0 if failures == 0 else 1


if __name__ == "__main__":
    sys.exit(asyncio.run(main()))
