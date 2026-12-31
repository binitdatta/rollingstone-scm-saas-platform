"""Changes people make to the registry: grants, tool policies, tools on/off.

Each change is one transaction with its business_audit row and an outbox event (ADMINISTRATION or CONFIGURATION audit
category). Optimistic locking: a caller that sends the row version it saw gets 409 STALE_VERSION if someone changed the
row since.
"""
from __future__ import annotations

import json
import re
from datetime import datetime, timezone

from .db import Database
from .outbox import add_event, iso, now_utc
from .queries import NotFound, Queries
from .registry import resolve_tool
from .security import Actor

AGENT_ID = re.compile(r"^scm-agent-[a-z0-9][a-z0-9-]{1,100}$")


class ApiError(Exception):
    def __init__(self, status: int, code: str, message: str, violations: list[dict] | None = None):
        super().__init__(message)
        self.status = status
        self.code = code
        self.violations = violations


def _actor(actor: Actor) -> dict:
    return {"type": actor.actor_type, "subject": actor.subject, "clientId": actor.client_id, "issuer": actor.issuer}


def _audit(cur, tenant_id: str, entity_type: str, entity_id: int, operation: str, actor: Actor, corr: str, changes: dict) -> None:
    cur.execute("INSERT INTO business_audit (tenant_id, entity_type, entity_id, operation, actor_subject, correlation_id, changed_fields) "
                "VALUES (%s,%s,%s,%s,%s,%s,%s)", (tenant_id, entity_type, entity_id, operation, actor.display[:255], corr[:64],
                                                   json.dumps(changes, default=str)))


def _parse_time(v) -> datetime | None:
    if v in (None, ""):
        return None
    try:
        t = datetime.fromisoformat(str(v).replace("Z", "+00:00"))
    except ValueError:
        raise ApiError(400, "VALIDATION_FAILED", "validUntil must be an ISO-8601 date-time",
                       [{"field": "validUntil", "message": "must be an ISO-8601 date-time"}])
    if t.tzinfo is not None:
        t = t.astimezone(timezone.utc).replace(tzinfo=None)
    return t


def _check_version(row_version: int, expected) -> None:
    if expected is not None and int(expected) != int(row_version):
        raise ApiError(409, "STALE_VERSION", f"The row changed since you read it (version {row_version}, you sent {expected}); reload and retry")


class Governance:
    def __init__(self, db: Database, queries: Queries):
        self.db = db
        self.q = queries

    def create_grant(self, tenant_id: str, actor: Actor, body: dict, corr: str) -> dict:
        agent = str(body.get("agentClientId") or "").strip()
        server, tool = str(body.get("server") or "").strip(), str(body.get("tool") or "").strip()
        violations = []
        if not AGENT_ID.match(agent):
            violations.append({"field": "agentClientId", "message": "must be an agent client id: scm-agent-<lowercase letters, digits, ->"})
        if not server:
            violations.append({"field": "server", "message": "is required"})
        if not tool:
            violations.append({"field": "tool", "message": "is required"})
        until = _parse_time(body.get("validUntil"))
        now = now_utc()
        if until is not None and until <= now:
            violations.append({"field": "validUntil", "message": "must be in the future"})
        if violations:
            raise ApiError(400, "VALIDATION_FAILED", "The request contains invalid fields", violations)
        with self.db.tx() as cur:
            t = resolve_tool(cur, tenant_id, server, tool)
            if t is None:
                raise ApiError(404, "TOOL_NOT_FOUND", f"No tool {server}.{tool}")
            cur.execute("SELECT id FROM tool_definition WHERE tenant_id = %s AND id = %s FOR UPDATE", (tenant_id, t["tool_id"]))     # one grant of a tool at a time
            cur.execute("SELECT g.id FROM tool_grant g JOIN tool_version v ON v.tenant_id = g.tenant_id AND v.id = g.version_id WHERE g.tenant_id = %s "
                        "AND g.agent_client_id = %s AND v.tool_id = %s AND g.lifecycle_status = 'ACTIVE' "
                        "AND (g.valid_until IS NULL OR g.valid_until > UTC_TIMESTAMP(6)) FOR UPDATE", (tenant_id, agent, t["tool_id"]))
            dup = cur.fetchone()
            if dup:
                raise ApiError(409, "GRANT_EXISTS", f"{agent} already has an active grant for {server}.{tool} (grant {dup['id']})")
            cur.execute("INSERT INTO tool_grant (tenant_id, version_id, agent_client_id, agent_version_ref, scope_ref, valid_from, valid_until, "
                        "created_by, updated_by) VALUES (%s,%s,%s,NULL,'tenant',%s,%s,%s,%s)",
                        (tenant_id, t["version_id"], agent, now, until, actor.display[:255], actor.display[:255]))
            gid = cur.lastrowid
            changes = {"agentClientId": agent, "tool": f"{server}.{tool}", "toolVersion": t["version"], "validUntil": iso(until)}
            _audit(cur, tenant_id, "ToolGrant", gid, "CREATE", actor, corr, changes)
            add_event(cur, tenant_id=tenant_id, aggregate_type="ToolGrant", aggregate_id=gid, aggregate_version=0, event_type="ToolGrantCreated",
                      actor=_actor(actor), correlation_id=corr, payload={"action": "grant.create", "key": str(gid), "status": "ACTIVE", **changes},
                      audit={"category": "ADMINISTRATION", "action": "mcp.grant.create", "resourceType": "ToolGrant", "outcome": "SUCCESS",
                             "metadata": changes})
        return self.q.grant(tenant_id, gid)

    def revoke_grant(self, tenant_id: str, actor: Actor, grant_id: int, body: dict, corr: str) -> dict:
        with self.db.tx() as cur:
            cur.execute("SELECT * FROM tool_grant WHERE tenant_id = %s AND id = %s FOR UPDATE", (tenant_id, grant_id))
            g = cur.fetchone()
            if g is None:
                raise ApiError(404, "GRANT_NOT_FOUND", f"No grant {grant_id}")
            _check_version(g["row_version"], body.get("rowVersion"))
            if g["lifecycle_status"] != "ACTIVE":
                raise ApiError(409, "GRANT_ALREADY_REVOKED", f"Grant {grant_id} is already revoked")
            cur.execute("UPDATE tool_grant SET lifecycle_status = 'INACTIVE', updated_by = %s, row_version = row_version + 1 WHERE tenant_id = %s AND id = %s",
                        (actor.display[:255], tenant_id, grant_id))
            note = (body.get("reason") or "")[:500] or None
            changes = {"agentClientId": g["agent_client_id"], "status": ["ACTIVE", "REVOKED"], "reason": note}
            _audit(cur, tenant_id, "ToolGrant", grant_id, "DEACTIVATE", actor, corr, changes)
            add_event(cur, tenant_id=tenant_id, aggregate_type="ToolGrant", aggregate_id=grant_id, aggregate_version=g["row_version"] + 1,
                      event_type="ToolGrantRevoked", actor=_actor(actor), correlation_id=corr,
                      payload={"action": "grant.revoke", "key": str(grant_id), "status": "REVOKED", **changes},
                      audit={"category": "ADMINISTRATION", "action": "mcp.grant.revoke", "resourceType": "ToolGrant", "outcome": "SUCCESS",
                             "metadata": changes})
        return self.q.grant(tenant_id, grant_id)

    def set_policy(self, tenant_id: str, actor: Actor, server: str, tool: str, body: dict, corr: str) -> dict:
        violations = []
        timeout, max_bytes = body.get("timeoutSeconds"), body.get("maxResultBytes")
        if not isinstance(timeout, int) or isinstance(timeout, bool) or not 1 <= timeout <= 60:
            violations.append({"field": "timeoutSeconds", "message": "must be a whole number of seconds, 1-60"})
        if not isinstance(max_bytes, int) or isinstance(max_bytes, bool) or not 1024 <= max_bytes <= 1048576:
            violations.append({"field": "maxResultBytes", "message": "must be a whole number of bytes, 1024-1048576"})
        if body.get("approvalRequired") is not None:
            violations.append({"field": "approvalRequired", "message": "is fixed by the tool's effect (proposals always need approval)"})
        if violations:
            raise ApiError(400, "VALIDATION_FAILED", "The request contains invalid fields", violations)
        with self.db.tx() as cur:
            t = resolve_tool(cur, tenant_id, server, tool)
            if t is None:
                raise ApiError(404, "TOOL_NOT_FOUND", f"No tool {server}.{tool}")
            cur.execute("SELECT * FROM tool_policy WHERE tenant_id = %s AND version_id = %s FOR UPDATE", (tenant_id, t["version_id"]))
            p = cur.fetchone()
            _check_version(p["row_version"], body.get("rowVersion"))
            if p["timeout_seconds"] == timeout and p["max_result_bytes"] == max_bytes:
                return self.q.tool(tenant_id, server, tool)
            cur.execute("UPDATE tool_policy SET timeout_seconds = %s, max_result_bytes = %s, updated_by = %s, row_version = row_version + 1 "
                        "WHERE tenant_id = %s AND id = %s", (timeout, max_bytes, actor.display[:255], tenant_id, p["id"]))
            changes = {"tool": f"{server}.{tool}", "timeoutSeconds": [p["timeout_seconds"], timeout], "maxResultBytes": [p["max_result_bytes"], max_bytes]}
            _audit(cur, tenant_id, "ToolPolicy", p["id"], "UPDATE", actor, corr, changes)
            add_event(cur, tenant_id=tenant_id, aggregate_type="ToolPolicy", aggregate_id=p["id"], aggregate_version=p["row_version"] + 1,
                      event_type="ToolPolicyChanged", actor=_actor(actor), correlation_id=corr,
                      payload={"action": "policy.update", "key": f"{server}.{tool}", "status": "ACTIVE", **changes},
                      audit={"category": "CONFIGURATION", "action": "mcp.tool.policy", "resourceType": "McpTool", "outcome": "SUCCESS",
                             "metadata": changes})
        return self.q.tool(tenant_id, server, tool)

    def set_enabled(self, tenant_id: str, actor: Actor, server: str, tool: str, enabled: bool, body: dict, corr: str) -> dict:
        reason = str(body.get("reason") or "").strip()
        if not enabled and len(reason) < 3:
            raise ApiError(400, "VALIDATION_FAILED", "The request contains invalid fields",
                           [{"field": "reason", "message": "is required to switch a tool off (3-500 characters)"}])
        with self.db.tx() as cur:
            t = resolve_tool(cur, tenant_id, server, tool)
            if t is None:
                raise ApiError(404, "TOOL_NOT_FOUND", f"No tool {server}.{tool}")
            cur.execute("SELECT * FROM active_tool WHERE tenant_id = %s AND tool_id = %s FOR UPDATE", (tenant_id, t["tool_id"]))
            a = cur.fetchone()
            _check_version(a["row_version"], body.get("rowVersion"))
            want = "ACTIVE" if enabled else "INACTIVE"
            if a["lifecycle_status"] == want:
                raise ApiError(409, "TOOL_ALREADY_ENABLED" if enabled else "TOOL_ALREADY_DISABLED",
                               f"{server}.{tool} is already {'on' if enabled else 'off'}")
            cur.execute("UPDATE active_tool SET lifecycle_status = %s, updated_by = %s, row_version = row_version + 1 WHERE tenant_id = %s AND id = %s",
                        (want, actor.display[:255], tenant_id, a["id"]))
            changes = {"tool": f"{server}.{tool}", "status": [a["lifecycle_status"], want], "reason": reason[:500] or None}
            _audit(cur, tenant_id, "ActiveTool", a["id"], "UPDATE" if enabled else "DEACTIVATE", actor, corr, changes)
            add_event(cur, tenant_id=tenant_id, aggregate_type="ActiveTool", aggregate_id=a["id"], aggregate_version=a["row_version"] + 1,
                      event_type="ToolEnabled" if enabled else "ToolDisabled", actor=_actor(actor), correlation_id=corr,
                      payload={"action": "tool.enable" if enabled else "tool.disable", "key": f"{server}.{tool}", "status": want, **changes},
                      audit={"category": "CONFIGURATION", "action": "mcp.tool." + ("enable" if enabled else "disable"), "resourceType": "McpTool",
                             "outcome": "SUCCESS", "metadata": changes})
        return self.q.tool(tenant_id, server, tool)
