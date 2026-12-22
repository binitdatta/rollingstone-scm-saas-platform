"""Read models of the REST API and the UI. Every query is scoped to one tenant."""
from __future__ import annotations

import json
import math
import uuid
from datetime import datetime, timedelta
from typing import Any

from .db import Database
from .outbox import iso, now_utc


class NotFound(Exception):
    def __init__(self, code: str, message: str):
        super().__init__(message)
        self.code = code


def _u(b) -> str | None:
    return None if b is None else str(uuid.UUID(bytes=bytes(b)))


def _h(b) -> str | None:
    return None if b is None else bytes(b).hex()


def _j(v):
    if v is None or isinstance(v, (dict, list)):
        return v
    return json.loads(v)


def page_of(rows: list[dict], total: int, page: int, size: int) -> dict:
    return {"content": rows, "page": page, "size": size, "totalElements": total, "totalPages": math.ceil(total / size) if size else 0}


def _uuid_bytes(v: str) -> bytes | None:
    try:
        return uuid.UUID(v).bytes
    except (ValueError, TypeError, AttributeError):
        return None


class Queries:
    def __init__(self, db: Database):
        self.db = db

    # ------------------------------------------------------------------ tenants
    def tenants(self) -> list[dict]:
        return [{"tenantId": r["tenant_id"], "tenantCode": r["tenant_code"], "status": r["status"], "sourceVersion": r["source_version"],
                 "synchronizedAt": iso(r["synchronized_at"])}
                for r in self.db.all("SELECT * FROM tenant_registry ORDER BY tenant_code")]

    def tenant(self, tenant_id: str) -> dict | None:
        r = self.db.one("SELECT * FROM tenant_registry WHERE tenant_id = %s", (tenant_id,))
        return None if r is None else {"tenantId": r["tenant_id"], "tenantCode": r["tenant_code"], "status": r["status"]}

    # ------------------------------------------------------------------ servers and tools
    def servers(self, tenant_id: str, live: dict[str, str] | None = None) -> list[dict]:
        since = now_utc() - timedelta(hours=24)
        rows = self.db.all(
            "SELECT s.id, s.server_code, s.trust_tier, s.lifecycle_status, v.version, v.protocol_version, v.manifest_hash, v.created_at AS version_at, "
            "e.id AS endpoint_id, e.endpoint_uri, e.transport, e.audience, e.credential_ref, "
            "(SELECT COUNT(*) FROM tool_definition d JOIN active_tool a ON a.tenant_id = d.tenant_id AND a.tool_id = d.id "
            "  WHERE d.tenant_id = s.tenant_id AND d.server_id = s.id AND d.lifecycle_status = 'ACTIVE' AND a.lifecycle_status = 'ACTIVE') AS tools_on, "
            "(SELECT COUNT(*) FROM tool_definition d WHERE d.tenant_id = s.tenant_id AND d.server_id = s.id AND d.lifecycle_status <> 'ARCHIVED') AS tools_all, "
            "(SELECT COALESCE(SUM(m.call_count),0) FROM tool_metric m JOIN tool_version tv ON tv.tenant_id = m.tenant_id AND tv.id = m.version_id "
            "  JOIN tool_definition d ON d.tenant_id = tv.tenant_id AND d.id = tv.tool_id WHERE m.tenant_id = s.tenant_id AND d.server_id = s.id "
            "  AND m.bucket_start >= %s) AS calls_24h, "
            "(SELECT COALESCE(SUM(m.failure_count),0) FROM tool_metric m JOIN tool_version tv ON tv.tenant_id = m.tenant_id AND tv.id = m.version_id "
            "  JOIN tool_definition d ON d.tenant_id = tv.tenant_id AND d.id = tv.tool_id WHERE m.tenant_id = s.tenant_id AND d.server_id = s.id "
            "  AND m.bucket_start >= %s) AS failures_24h, "
            "(SELECT h.status FROM server_health h WHERE h.tenant_id = e.tenant_id AND h.endpoint_id = e.id ORDER BY h.observed_at DESC LIMIT 1) AS health, "
            "(SELECT h.observed_at FROM server_health h WHERE h.tenant_id = e.tenant_id AND h.endpoint_id = e.id ORDER BY h.observed_at DESC LIMIT 1) AS health_at "
            "FROM mcp_server s JOIN server_version v ON v.tenant_id = s.tenant_id AND v.server_id = s.id AND v.lifecycle_status = 'ACTIVE' "
            "LEFT JOIN server_endpoint e ON e.tenant_id = v.tenant_id AND e.version_id = v.id AND e.lifecycle_status = 'ACTIVE' "
            "WHERE s.tenant_id = %s ORDER BY s.server_code", (since, since, tenant_id))
        out = []
        for r in rows:
            out.append({"serverCode": r["server_code"], "trustTier": r["trust_tier"], "status": r["lifecycle_status"], "version": r["version"],
                        "protocolVersion": r["protocol_version"], "manifestHash": _h(r["manifest_hash"]), "versionAt": iso(r["version_at"]),
                        "endpoint": {"uri": r["endpoint_uri"], "transport": r["transport"], "audience": r["audience"],
                                     "credentialRef": r["credential_ref"]},
                        "toolsActive": r["tools_on"], "tools": r["tools_all"], "calls24h": int(r["calls_24h"]), "failures24h": int(r["failures_24h"]),
                        "health": (live or {}).get(r["server_code"]) or r["health"], "healthRecordedAt": iso(r["health_at"])})
        return out

    def server(self, tenant_id: str, code: str, live: dict[str, str] | None = None) -> dict:
        s = [x for x in self.servers(tenant_id, live) if x["serverCode"] == code]
        if not s:
            raise NotFound("SERVER_NOT_FOUND", f"No MCP server {code}")
        out = s[0]
        out["versions"] = [{"version": r["version"], "protocolVersion": r["protocol_version"], "manifestHash": _h(r["manifest_hash"]),
                            "status": r["lifecycle_status"], "createdAt": iso(r["created_at"])}
                           for r in self.db.all("SELECT v.* FROM server_version v JOIN mcp_server s ON s.tenant_id = v.tenant_id AND s.id = v.server_id "
                                                "WHERE s.tenant_id = %s AND s.server_code = %s ORDER BY v.version DESC", (tenant_id, code))]
        out["toolList"] = self.tools(tenant_id, code)
        return out

    def tools(self, tenant_id: str, code: str) -> list[dict]:
        rows = self.db.all(
            "SELECT d.id, d.tool_name, d.description, d.lifecycle_status AS tool_status, a.lifecycle_status AS active_status, a.row_version AS active_row_version, "
            "v.id AS version_id, v.version, v.effect_class, v.idempotent, v.schema_hash, p.approval_required, p.timeout_seconds, p.max_result_bytes, "
            "p.row_version AS policy_row_version, "
            "(SELECT COUNT(*) FROM tool_grant g JOIN tool_version gv ON gv.tenant_id = g.tenant_id AND gv.id = g.version_id "
            "  WHERE g.tenant_id = d.tenant_id AND gv.tool_id = d.id AND g.lifecycle_status = 'ACTIVE' "
            "  AND (g.valid_until IS NULL OR g.valid_until > UTC_TIMESTAMP(6))) AS grants "
            "FROM mcp_server s JOIN tool_definition d ON d.tenant_id = s.tenant_id AND d.server_id = s.id "
            "JOIN active_tool a ON a.tenant_id = d.tenant_id AND a.tool_id = d.id "
            "JOIN tool_version v ON v.tenant_id = a.tenant_id AND v.id = a.version_id "
            "JOIN tool_policy p ON p.tenant_id = v.tenant_id AND p.version_id = v.id "
            "WHERE s.tenant_id = %s AND s.server_code = %s AND d.lifecycle_status <> 'ARCHIVED' ORDER BY v.effect_class DESC, d.tool_name",
            (tenant_id, code))
        return [self._tool_row(code, r) for r in rows]

    def _tool_row(self, code: str, r: dict) -> dict:
        return {"server": code, "name": r["tool_name"], "description": r["description"],
                "enabled": r["tool_status"] == "ACTIVE" and r["active_status"] == "ACTIVE", "status": r["active_status"],
                "rowVersion": r["active_row_version"], "version": r["version"], "effect": r["effect_class"], "idempotent": bool(r["idempotent"]),
                "schemaHash": _h(r["schema_hash"]),
                "policy": {"approvalRequired": bool(r["approval_required"]), "timeoutSeconds": r["timeout_seconds"],
                           "maxResultBytes": r["max_result_bytes"], "rowVersion": r["policy_row_version"]},
                "activeGrants": r["grants"]}

    def tool(self, tenant_id: str, code: str, name: str) -> dict:
        found = [t for t in self.tools(tenant_id, code) if t["name"] == name]
        if not found:
            raise NotFound("TOOL_NOT_FOUND", f"No tool {code}.{name}")
        t = found[0]
        v = self.db.one("SELECT v.id, v.input_schema, v.output_schema FROM tool_version v JOIN tool_definition d ON d.tenant_id = v.tenant_id "
                        "AND d.id = v.tool_id JOIN mcp_server s ON s.tenant_id = d.tenant_id AND s.id = d.server_id "
                        "JOIN active_tool a ON a.tenant_id = v.tenant_id AND a.version_id = v.id "
                        "WHERE s.tenant_id = %s AND s.server_code = %s AND d.tool_name = %s", (tenant_id, code, name))
        t["inputSchema"] = _j(v["input_schema"])
        t["outputSchema"] = _j(v["output_schema"])
        t["permissions"] = [{"resource": r["resource_code"], "action": r["action_code"], "scope": r["scope_code"]}
                            for r in self.db.all("SELECT * FROM tool_permission WHERE tenant_id = %s AND version_id = %s ORDER BY id", (tenant_id, v["id"]))]
        t["versions"] = [{"version": r["version"], "status": r["lifecycle_status"], "schemaHash": _h(r["schema_hash"]), "createdAt": iso(r["created_at"])}
                         for r in self.db.all("SELECT tv.* FROM tool_version tv JOIN tool_definition d ON d.tenant_id = tv.tenant_id AND d.id = tv.tool_id "
                                              "JOIN mcp_server s ON s.tenant_id = d.tenant_id AND s.id = d.server_id "
                                              "WHERE s.tenant_id = %s AND s.server_code = %s AND d.tool_name = %s ORDER BY tv.version DESC",
                                              (tenant_id, code, name))]
        t["grants"] = self.grants(tenant_id, server=code, tool=name, status=None, page=0, size=200)["content"]
        return t

    # ------------------------------------------------------------------ grants
    def grants(self, tenant_id: str, agent: str | None = None, server: str | None = None, tool: str | None = None,
               status: str | None = "ACTIVE", page: int = 0, size: int = 25) -> dict:
        where = ["g.tenant_id = %s"]
        args: list[Any] = [tenant_id]
        if agent:
            where.append("g.agent_client_id = %s"); args.append(agent)
        if server:
            where.append("s.server_code = %s"); args.append(server)
        if tool:
            where.append("d.tool_name = %s"); args.append(tool)
        if status == "ACTIVE":
            where.append("g.lifecycle_status = 'ACTIVE' AND (g.valid_until IS NULL OR g.valid_until > UTC_TIMESTAMP(6))")
        elif status == "REVOKED":
            where.append("g.lifecycle_status = 'INACTIVE'")
        elif status == "EXPIRED":
            where.append("g.lifecycle_status = 'ACTIVE' AND g.valid_until <= UTC_TIMESTAMP(6)")
        base = ("FROM tool_grant g JOIN tool_version v ON v.tenant_id = g.tenant_id AND v.id = g.version_id "
                "JOIN tool_definition d ON d.tenant_id = v.tenant_id AND d.id = v.tool_id JOIN mcp_server s ON s.tenant_id = d.tenant_id AND s.id = d.server_id "
                "WHERE " + " AND ".join(where))
        total = self.db.one("SELECT COUNT(*) AS n " + base, args)["n"]
        rows = self.db.all("SELECT g.*, v.version AS tool_version, d.tool_name, s.server_code " + base + " ORDER BY g.agent_client_id, s.server_code, "
                           "d.tool_name, g.id DESC LIMIT %s OFFSET %s", args + [size, page * size])
        return page_of([self.grant_row(r) for r in rows], total, page, size)

    @staticmethod
    def grant_row(r: dict) -> dict:
        now = now_utc()
        state = "REVOKED" if r["lifecycle_status"] != "ACTIVE" else ("EXPIRED" if r["valid_until"] and r["valid_until"] <= now else "ACTIVE")
        return {"id": r["id"], "agentClientId": r["agent_client_id"], "server": r["server_code"], "tool": r["tool_name"],
                "toolVersion": r["tool_version"], "scope": r["scope_ref"], "validFrom": iso(r["valid_from"]), "validUntil": iso(r["valid_until"]),
                "status": state, "rowVersion": r["row_version"], "createdBy": r["created_by"], "createdAt": iso(r["created_at"]),
                "updatedBy": r["updated_by"], "updatedAt": iso(r["updated_at"])}

    def grant(self, tenant_id: str, grant_id: int) -> dict:
        r = self.db.one("SELECT g.*, v.version AS tool_version, d.tool_name, s.server_code FROM tool_grant g "
                        "JOIN tool_version v ON v.tenant_id = g.tenant_id AND v.id = g.version_id "
                        "JOIN tool_definition d ON d.tenant_id = v.tenant_id AND d.id = v.tool_id "
                        "JOIN mcp_server s ON s.tenant_id = d.tenant_id AND s.id = d.server_id WHERE g.tenant_id = %s AND g.id = %s",
                        (tenant_id, grant_id))
        if r is None:
            raise NotFound("GRANT_NOT_FOUND", f"No grant {grant_id}")
        return self.grant_row(r)

    def agents(self, tenant_id: str) -> list[dict]:
        rows = self.db.all(
            "SELECT a.agent, "
            "(SELECT COUNT(*) FROM tool_grant g WHERE g.tenant_id = %s AND g.agent_client_id = a.agent AND g.lifecycle_status = 'ACTIVE' "
            "  AND (g.valid_until IS NULL OR g.valid_until > UTC_TIMESTAMP(6))) AS grants, "
            "(SELECT COUNT(*) FROM tool_request r WHERE r.tenant_id = %s AND r.agent_client_id = a.agent) AS calls, "
            "(SELECT MAX(r.requested_at) FROM tool_request r WHERE r.tenant_id = %s AND r.agent_client_id = a.agent) AS last_call "
            "FROM (SELECT agent_client_id AS agent FROM tool_grant WHERE tenant_id = %s UNION "
            "      SELECT agent_client_id FROM tool_request WHERE tenant_id = %s) a ORDER BY a.agent",
            (tenant_id, tenant_id, tenant_id, tenant_id, tenant_id))
        return [{"agentClientId": r["agent"], "activeGrants": r["grants"], "calls": r["calls"], "lastCallAt": iso(r["last_call"])} for r in rows]

    # ------------------------------------------------------------------ tool calls
    CALL_BASE = ("FROM tool_request r JOIN tool_version v ON v.tenant_id = r.tenant_id AND v.id = r.version_id "
                 "JOIN tool_definition d ON d.tenant_id = v.tenant_id AND d.id = v.tool_id JOIN mcp_server s ON s.tenant_id = d.tenant_id "
                 "AND s.id = d.server_id ")

    def tool_calls(self, tenant_id: str, status: str | None = None, agent: str | None = None, server: str | None = None,
                   tool: str | None = None, page: int = 0, size: int = 25) -> dict:
        where = ["r.tenant_id = %s"]
        args: list[Any] = [tenant_id]
        for col, val in (("r.status", status), ("r.agent_client_id", agent), ("s.server_code", server), ("d.tool_name", tool)):
            if val:
                where.append(col + " = %s"); args.append(val)
        w = "WHERE " + " AND ".join(where)
        total = self.db.one("SELECT COUNT(*) AS n " + self.CALL_BASE + w, args)["n"]
        rows = self.db.all(
            "SELECT r.*, v.version AS tool_version, v.effect_class, d.tool_name, s.server_code, "
            "(SELECT x.reason FROM tool_exception x WHERE x.tenant_id = r.tenant_id AND x.request_id = r.id ORDER BY x.id LIMIT 1) AS reason, "
            "(SELECT a.outcome FROM authorization_check a WHERE a.tenant_id = r.tenant_id AND a.request_id = r.id LIMIT 1) AS decision "
            + self.CALL_BASE + w + " ORDER BY r.requested_at DESC, r.id DESC LIMIT %s OFFSET %s", args + [size, page * size])
        return page_of([self._call_row(r) for r in rows], total, page, size)

    @staticmethod
    def _call_row(r: dict) -> dict:
        return {"invocationId": _u(r["invocation_uuid"]), "agentRunId": _u(r["agent_run_uuid"]), "agentClientId": r["agent_client_id"],
                "server": r["server_code"], "tool": r["tool_name"], "toolVersion": r["tool_version"], "effect": r["effect_class"],
                "status": r["status"], "decision": r.get("decision"), "reason": r.get("reason"), "requestedAt": iso(r["requested_at"]),
                "finishedAt": iso(r["finished_at"]), "durationMs": r["duration_ms"], "correlationId": r["correlation_id"]}

    def tool_call(self, tenant_id: str, invocation_id: str) -> dict:
        b = _uuid_bytes(invocation_id)
        r = b and self.db.one("SELECT r.*, v.version AS tool_version, v.effect_class, d.tool_name, s.server_code, NULL AS reason, NULL AS decision "
                              + self.CALL_BASE + "WHERE r.tenant_id = %s AND r.invocation_uuid = %s", (tenant_id, b))
        if not r:
            raise NotFound("TOOL_CALL_NOT_FOUND", f"No tool call {invocation_id}")
        out = self._call_row(r)
        out["agentSubject"] = r["agent_subject"]
        out["arguments"] = _j(r["arguments"])
        out["argumentHash"] = _h(r["argument_hash"])
        a = self.db.one("SELECT * FROM authorization_check WHERE tenant_id = %s AND request_id = %s", (tenant_id, r["id"]))
        out["authorization"] = a and {"decision": a["outcome"], "policyDecisionId": _u(a["policy_decision_uuid"]), "checkedAt": iso(a["checked_at"])}
        out["decision"] = a and a["outcome"]
        out["attempts"] = [{"attemptNo": x["attempt_no"], "status": x["status"], "startedAt": iso(x["started_at"]), "finishedAt": iso(x["finished_at"]),
                            "outcome": x["outcome"], "httpStatus": x["http_status"], "resultBytes": x["result_bytes"],
                            "resultHash": _h(x["result_hash"]), "resultRef": x["result_ref"]}
                           for x in self.db.all("SELECT t.*, res.outcome, res.http_status, res.result_bytes, res.result_hash, res.result_ref "
                                                "FROM tool_attempt t LEFT JOIN tool_result res ON res.tenant_id = t.tenant_id AND res.attempt_id = t.id "
                                                "WHERE t.tenant_id = %s AND t.request_id = %s ORDER BY t.attempt_no", (tenant_id, r["id"]))]
        out["exceptions"] = [{"reason": x["reason"], "status": x["status"], "detail": x["detail"], "createdAt": iso(x["created_at"])}
                             for x in self.db.all("SELECT * FROM tool_exception WHERE tenant_id = %s AND request_id = %s ORDER BY id", (tenant_id, r["id"]))]
        out["reason"] = out["exceptions"][0]["reason"] if out["exceptions"] else None
        c = self.db.one("SELECT command_uuid, status FROM business_command WHERE tenant_id = %s AND request_id = %s", (tenant_id, r["id"]))
        out["proposal"] = c and {"proposalId": _u(c["command_uuid"]), "status": c["status"]}
        return out

    # ------------------------------------------------------------------ proposals
    PROPOSAL_BASE = ("FROM business_command c JOIN approval_binding b ON b.tenant_id = c.tenant_id AND b.request_id = c.request_id "
                     "JOIN tool_request r ON r.tenant_id = c.tenant_id AND r.id = c.request_id ")

    def proposals(self, tenant_id: str, status: str | None = None, agent: str | None = None, page: int = 0, size: int = 25) -> dict:
        where = ["c.tenant_id = %s"]
        args: list[Any] = [tenant_id]
        if status:
            where.append("c.status = %s"); args.append(status)
        if agent:
            where.append("c.agent_client_id = %s"); args.append(agent)
        w = "WHERE " + " AND ".join(where)
        total = self.db.one("SELECT COUNT(*) AS n " + self.PROPOSAL_BASE + w, args)["n"]
        rows = self.db.all("SELECT c.*, b.approval_uuid, b.action_hash, b.expires_at, r.invocation_uuid " + self.PROPOSAL_BASE + w
                           + " ORDER BY c.created_at DESC, c.id DESC LIMIT %s OFFSET %s", args + [size, page * size])
        return page_of([self._proposal_row(r) for r in rows], total, page, size)

    @staticmethod
    def _proposal_row(r: dict) -> dict:
        return {"proposalId": _u(r["command_uuid"]), "status": r["status"], "commandType": r["command_type"], "targetService": r["target_service"],
                "agentClientId": r["agent_client_id"], "summary": r["summary"], "rationale": r["rationale"], "payload": _j(r["payload"]),
                "approvalId": _u(r["approval_uuid"]), "actionHash": _h(r["action_hash"]), "expiresAt": iso(r["expires_at"]),
                "invocationId": _u(r["invocation_uuid"]), "createdAt": iso(r["created_at"]), "decidedAt": iso(r["decided_at"]),
                "decidedBy": r["decided_by"], "decisionNote": r["decision_note"], "rowVersion": r["row_version"]}

    def proposal(self, tenant_id: str, proposal_id: str) -> dict:
        b = _uuid_bytes(proposal_id)
        r = b and self.db.one("SELECT c.*, b.approval_uuid, b.action_hash, b.expires_at, r.invocation_uuid " + self.PROPOSAL_BASE
                              + "WHERE c.tenant_id = %s AND c.command_uuid = %s", (tenant_id, b))
        if not r:
            raise NotFound("PROPOSAL_NOT_FOUND", f"No proposal {proposal_id}")
        return self._proposal_row(r)

    # ------------------------------------------------------------------ metrics
    def metrics(self, tenant_id: str, hours: int = 24) -> list[dict]:
        since = now_utc() - timedelta(hours=hours)
        rows = self.db.all("SELECT s.server_code, d.tool_name, SUM(m.call_count) AS calls, SUM(m.failure_count) AS failures, MAX(m.bucket_start) AS last_bucket "
                           "FROM tool_metric m JOIN tool_version v ON v.tenant_id = m.tenant_id AND v.id = m.version_id "
                           "JOIN tool_definition d ON d.tenant_id = v.tenant_id AND d.id = v.tool_id JOIN mcp_server s ON s.tenant_id = d.tenant_id "
                           "AND s.id = d.server_id WHERE m.tenant_id = %s AND m.bucket_start >= %s GROUP BY s.server_code, d.tool_name "
                           "ORDER BY s.server_code, d.tool_name", (tenant_id, since))
        return [{"server": r["server_code"], "tool": r["tool_name"], "calls": int(r["calls"]), "failures": int(r["failures"]),
                 "lastHour": iso(r["last_bucket"])} for r in rows]

    def dashboard(self, tenant_id: str, live: dict[str, str] | None = None) -> dict:
        since = now_utc() - timedelta(hours=24)
        counts = self.db.one("SELECT "
                             "(SELECT COUNT(*) FROM tool_request WHERE tenant_id = %s AND requested_at >= %s) AS calls, "
                             "(SELECT COUNT(*) FROM tool_request WHERE tenant_id = %s AND requested_at >= %s AND status = 'DENIED') AS denied, "
                             "(SELECT COUNT(*) FROM tool_request WHERE tenant_id = %s AND requested_at >= %s AND status = 'FAILED') AS failed, "
                             "(SELECT COUNT(*) FROM business_command WHERE tenant_id = %s AND status = 'PENDING_APPROVAL') AS pending, "
                             "(SELECT COUNT(*) FROM tool_grant WHERE tenant_id = %s AND lifecycle_status = 'ACTIVE' "
                             "   AND (valid_until IS NULL OR valid_until > UTC_TIMESTAMP(6))) AS grants",
                             (tenant_id, since, tenant_id, since, tenant_id, since, tenant_id, tenant_id))
        return {"servers": self.servers(tenant_id, live), "calls24h": counts["calls"], "denied24h": counts["denied"], "failed24h": counts["failed"],
                "pendingProposals": counts["pending"], "activeGrants": counts["grants"],
                "recentCalls": self.tool_calls(tenant_id, size=8)["content"],
                "recentProposals": self.proposals(tenant_id, status="PENDING_APPROVAL", size=5)["content"]}
