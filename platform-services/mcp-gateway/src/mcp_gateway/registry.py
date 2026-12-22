"""Keeps the registry tables of each tenant in step with the code's catalog.

Per tenant (the PLATFORM pseudo-tenant holds the template copy) and per MCP server:
  * mcp_server: one row per domain server.
  * server_version + server_endpoint: a new version whenever the server's manifest hash (protocol, instructions and every
    tool contract) changes; earlier versions and their endpoints become INACTIVE.
  * tool_definition, tool_version (+ tool_permission, tool_policy): a new tool version whenever that tool's contract hash
    changes. The new version keeps the governance settings of the old one (timeout, result size); proposals always
    require approval. active_tool points at the current version and keeps its ACTIVE/INACTIVE switch.
  * A tool that left the catalog: tool_definition ARCHIVED, active_tool INACTIVE.
Grants name the tool version current when they were given and keep applying to later versions of the same tool.
"""
from __future__ import annotations

import hashlib
import logging
from datetime import datetime
from typing import Any

from mcp.types import LATEST_PROTOCOL_VERSION

from .catalog import DEV_GRANTS, SERVERS, ToolManifest
from .config import Settings
from .outbox import canonical, now_utc

log = logging.getLogger(__name__)
SYSTEM = "mcp-gateway"
POLICY_REF_DEFAULT = 0      # the gateway's built-in policy; scm_ai_governance_db policies are a later phase


def sha256(value: Any) -> bytes:
    return hashlib.sha256(canonical(value).encode()).digest()


def manifest_hash(server_code: str, tools: list[ToolManifest]) -> bytes:
    s = SERVERS[server_code]
    return sha256({"server": s.code, "title": s.title, "description": s.description, "instructions": s.instructions,
                   "protocol": LATEST_PROTOCOL_VERSION, "tools": sorted((t.contract() for t in tools), key=lambda c: c["name"])})


def sync_tenant(cur, settings: Settings, tenant_id: str, manifests: dict[str, list[ToolManifest]]) -> dict[str, int]:
    counts = {"serverVersions": 0, "toolVersions": 0, "archived": 0}
    for code, spec in SERVERS.items():
        tools = manifests[code]
        cur.execute("SELECT id FROM mcp_server WHERE tenant_id = %s AND server_code = %s", (tenant_id, code))
        row = cur.fetchone()
        if row:
            server_id = row["id"]
        else:
            cur.execute("INSERT INTO mcp_server (tenant_id, server_code, owner_subject, trust_tier, created_by, updated_by) "
                        "VALUES (%s,%s,%s,%s,%s,%s)", (tenant_id, code, SYSTEM, "FIRST_PARTY", SYSTEM, SYSTEM))
            server_id = cur.lastrowid
        mh = manifest_hash(code, tools)
        cur.execute("SELECT id, version, manifest_hash FROM server_version WHERE tenant_id = %s AND server_id = %s "
                    "ORDER BY version DESC LIMIT 1", (tenant_id, server_id))
        latest = cur.fetchone()
        if latest and bytes(latest["manifest_hash"]) == mh:
            version_id = latest["id"]
        else:
            cur.execute("UPDATE server_version SET lifecycle_status = 'INACTIVE', updated_by = %s, row_version = row_version + 1 "
                        "WHERE tenant_id = %s AND server_id = %s AND lifecycle_status = 'ACTIVE'", (SYSTEM, tenant_id, server_id))
            cur.execute("UPDATE server_endpoint e JOIN server_version v ON v.tenant_id = e.tenant_id AND v.id = e.version_id "
                        "SET e.lifecycle_status = 'INACTIVE', e.updated_by = %s, e.row_version = e.row_version + 1 "
                        "WHERE e.tenant_id = %s AND v.server_id = %s AND e.lifecycle_status = 'ACTIVE'", (SYSTEM, tenant_id, server_id))
            cur.execute("INSERT INTO server_version (tenant_id, server_id, version, protocol_version, manifest_hash, created_by, updated_by) "
                        "VALUES (%s,%s,%s,%s,%s,%s,%s)",
                        (tenant_id, server_id, (latest["version"] + 1) if latest else 1, LATEST_PROTOCOL_VERSION, mh, SYSTEM, SYSTEM))
            version_id = cur.lastrowid
            d = settings.downstreams[spec.downstream]
            cur.execute("INSERT INTO server_endpoint (tenant_id, version_id, endpoint_code, transport, endpoint_uri, audience, issuer, "
                        "credential_ref, created_by, updated_by) VALUES (%s,%s,%s,%s,%s,%s,%s,%s,%s,%s)",
                        (tenant_id, version_id, "streamable-http", "STREAMABLE_HTTP", f"{settings.public_url}/mcp/{code}", settings.audience,
                         settings.issuer, f"keycloak-token-exchange:{d.audience}", SYSTEM, SYSTEM))
            counts["serverVersions"] += 1
        names = set()
        for m in tools:
            names.add(m.spec.name)
            counts["toolVersions"] += _sync_tool(cur, tenant_id, server_id, version_id, m)
        cur.execute("SELECT id, tool_name FROM tool_definition WHERE tenant_id = %s AND server_id = %s AND lifecycle_status <> 'ARCHIVED'",
                    (tenant_id, server_id))
        for gone in [r for r in cur.fetchall() if r["tool_name"] not in names]:
            cur.execute("UPDATE tool_definition SET lifecycle_status = 'ARCHIVED', updated_by = %s, row_version = row_version + 1 "
                        "WHERE tenant_id = %s AND id = %s", (SYSTEM, tenant_id, gone["id"]))
            cur.execute("UPDATE active_tool SET lifecycle_status = 'INACTIVE', updated_by = %s, row_version = row_version + 1 "
                        "WHERE tenant_id = %s AND tool_id = %s", (SYSTEM, tenant_id, gone["id"]))
            counts["archived"] += 1
    return counts


def _sync_tool(cur, tenant_id: str, server_id: int, server_version_id: int, m: ToolManifest) -> int:
    spec = m.spec
    cur.execute("SELECT id, description, lifecycle_status FROM tool_definition WHERE tenant_id = %s AND server_id = %s AND tool_name = %s",
                (tenant_id, server_id, spec.name))
    d = cur.fetchone()
    if d is None:
        cur.execute("INSERT INTO tool_definition (tenant_id, server_id, tool_name, description, created_by, updated_by) "
                    "VALUES (%s,%s,%s,%s,%s,%s)", (tenant_id, server_id, spec.name, spec.description[:1000], SYSTEM, SYSTEM))
        tool_id = cur.lastrowid
    else:
        tool_id = d["id"]
        if d["description"] != spec.description[:1000] or d["lifecycle_status"] == "ARCHIVED":
            cur.execute("UPDATE tool_definition SET description = %s, lifecycle_status = IF(lifecycle_status = 'ARCHIVED', 'ACTIVE', "
                        "lifecycle_status), updated_by = %s, row_version = row_version + 1 WHERE tenant_id = %s AND id = %s",
                        (spec.description[:1000], SYSTEM, tenant_id, tool_id))
    sh = sha256(m.contract())
    cur.execute("SELECT id, version, schema_hash FROM tool_version WHERE tenant_id = %s AND tool_id = %s ORDER BY version DESC LIMIT 1",
                (tenant_id, tool_id))
    latest = cur.fetchone()
    if latest and bytes(latest["schema_hash"]) == sh:
        new_version = False
        version_id = latest["id"]
    else:
        policy = None
        if latest:
            cur.execute("SELECT timeout_seconds, max_result_bytes FROM tool_policy WHERE tenant_id = %s AND version_id = %s",
                        (tenant_id, latest["id"]))
            policy = cur.fetchone()
            cur.execute("UPDATE tool_version SET lifecycle_status = 'INACTIVE', updated_by = %s, row_version = row_version + 1 "
                        "WHERE tenant_id = %s AND tool_id = %s AND lifecycle_status = 'ACTIVE'", (SYSTEM, tenant_id, tool_id))
        cur.execute("INSERT INTO tool_version (tenant_id, tool_id, server_version_id, version, input_schema, output_schema, schema_hash, "
                    "effect_class, idempotent, created_by, updated_by) VALUES (%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s)",
                    (tenant_id, tool_id, server_version_id, (latest["version"] + 1) if latest else 1, canonical(m.input_schema),
                     canonical(m.output_schema) if m.output_schema else None, sh, spec.effect, spec.idempotent, SYSTEM, SYSTEM))
        version_id = cur.lastrowid
        for resource, action, scope in spec.permissions:
            cur.execute("INSERT INTO tool_permission (tenant_id, version_id, resource_code, action_code, scope_code, created_by, updated_by) "
                        "VALUES (%s,%s,%s,%s,%s,%s,%s)", (tenant_id, version_id, resource, action, scope, SYSTEM, SYSTEM))
        cur.execute("INSERT INTO tool_policy (tenant_id, version_id, policy_ref, approval_required, timeout_seconds, max_result_bytes, "
                    "created_by, updated_by) VALUES (%s,%s,%s,%s,%s,%s,%s,%s)",
                    (tenant_id, version_id, POLICY_REF_DEFAULT, spec.approval_required,
                     policy["timeout_seconds"] if policy else spec.timeout_seconds,
                     policy["max_result_bytes"] if policy else spec.max_result_bytes, SYSTEM, SYSTEM))
        new_version = True
    cur.execute("SELECT id, version_id FROM active_tool WHERE tenant_id = %s AND tool_id = %s", (tenant_id, tool_id))
    a = cur.fetchone()
    if a is None:
        cur.execute("INSERT INTO active_tool (tenant_id, tool_id, version_id, created_by, updated_by) VALUES (%s,%s,%s,%s,%s)",
                    (tenant_id, tool_id, version_id, SYSTEM, SYSTEM))
    elif a["version_id"] != version_id:
        cur.execute("UPDATE active_tool SET version_id = %s, updated_by = %s, row_version = row_version + 1 WHERE tenant_id = %s AND id = %s",
                    (version_id, SYSTEM, tenant_id, a["id"]))
    return 1 if new_version else 0


def ensure_dev_grants(cur, tenant_id: str, tenant_code: str) -> int:
    """Local profile: the demo agents' grants, given once per agent and tool (never re-given after a revoke)."""
    added = 0
    for agent, tools in DEV_GRANTS.get(tenant_code, {}).items():
        for server, tool in tools:
            r = resolve_tool(cur, tenant_id, server, tool)
            if r is None:
                continue
            cur.execute("SELECT 1 FROM tool_grant g JOIN tool_version v ON v.tenant_id = g.tenant_id AND v.id = g.version_id "
                        "WHERE g.tenant_id = %s AND g.agent_client_id = %s AND v.tool_id = %s LIMIT 1", (tenant_id, agent, r["tool_id"]))
            if cur.fetchone():
                continue
            cur.execute("INSERT INTO tool_grant (tenant_id, version_id, agent_client_id, agent_version_ref, scope_ref, valid_from, "
                        "created_by, updated_by) VALUES (%s,%s,%s,NULL,%s,%s,%s,%s)",
                        (tenant_id, r["version_id"], agent, "tenant", now_utc(), "dev-seed", "dev-seed"))
            added += 1
    return added


def resolve_tool(cur, tenant_id: str, server_code: str, tool_name: str) -> dict | None:
    """The tool's current version, policy and endpoint in one tenant, or None if the tenant has no such tool."""
    cur.execute(
        "SELECT s.id AS server_id, s.lifecycle_status AS server_status, d.id AS tool_id, d.lifecycle_status AS tool_status, "
        "a.lifecycle_status AS active_status, v.id AS version_id, v.version, v.effect_class, v.server_version_id, "
        "p.approval_required, p.timeout_seconds, p.max_result_bytes, "
        "(SELECT e.id FROM server_endpoint e JOIN server_version sv ON sv.tenant_id = e.tenant_id AND sv.id = e.version_id "
        "  WHERE e.tenant_id = s.tenant_id AND sv.server_id = s.id AND e.lifecycle_status = 'ACTIVE' ORDER BY sv.version DESC LIMIT 1) "
        "  AS endpoint_id "
        "FROM mcp_server s JOIN tool_definition d ON d.tenant_id = s.tenant_id AND d.server_id = s.id "
        "JOIN active_tool a ON a.tenant_id = d.tenant_id AND a.tool_id = d.id "
        "JOIN tool_version v ON v.tenant_id = a.tenant_id AND v.id = a.version_id "
        "JOIN tool_policy p ON p.tenant_id = v.tenant_id AND p.version_id = v.id "
        "WHERE s.tenant_id = %s AND s.server_code = %s AND d.tool_name = %s", (tenant_id, server_code, tool_name))
    return cur.fetchone()


def active_grant(cur, tenant_id: str, agent_client_id: str, tool_id: int, at: datetime) -> dict | None:
    cur.execute("SELECT g.id, g.version_id, g.valid_from, g.valid_until FROM tool_grant g "
                "JOIN tool_version v ON v.tenant_id = g.tenant_id AND v.id = g.version_id "
                "WHERE g.tenant_id = %s AND g.agent_client_id = %s AND v.tool_id = %s AND g.lifecycle_status = 'ACTIVE' "
                "AND g.valid_from <= %s AND (g.valid_until IS NULL OR g.valid_until > %s) ORDER BY g.id DESC LIMIT 1",
                (tenant_id, agent_client_id, tool_id, at, at))
    return cur.fetchone()


def tenant(cur, tenant_id: str) -> dict | None:
    cur.execute("SELECT tenant_id, tenant_code, status FROM tenant_registry WHERE tenant_id = %s", (tenant_id,))
    return cur.fetchone()
