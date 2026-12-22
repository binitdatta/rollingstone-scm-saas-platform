"""Read models of the REST API and the UI. Pages have the Java services' shape: {content, page, size, totalElements,
totalPages}. Every query is scoped to one tenant."""
from __future__ import annotations

import json
import uuid
from decimal import Decimal
from typing import Any

from .config import PLATFORM_TENANT, Settings
from .db import Database
from .outbox import iso
from .policies import ACTIONS

STATUSES = ["PENDING", "APPROVED", "EXECUTED", "EXECUTION_FAILED", "REJECTED", "CANCELLED", "EXPIRED", "INVALID"]


class NotFound(Exception):
    def __init__(self, code: str, message: str):
        super().__init__(message)
        self.code = code


def _u(b: Any) -> str | None:
    return str(uuid.UUID(bytes=bytes(b))) if b is not None else None


def _uuid(v: str) -> uuid.UUID | None:
    try:
        return uuid.UUID(str(v))
    except (ValueError, TypeError):
        return None


def _num(v: Any) -> Any:
    if isinstance(v, Decimal):
        return int(v) if v == v.to_integral_value() else float(v)
    return v


def _json(v: Any) -> Any:
    if v is None:
        return None
    return json.loads(v) if isinstance(v, (str, bytes)) else v


def page(rows: list[dict], total: int, page_no: int, size: int) -> dict:
    return {"content": rows, "page": page_no, "size": size, "totalElements": total, "totalPages": (total + size - 1) // size if size else 0}


def queue_clause(roles: set[str] | frozenset[str]) -> tuple[str, list]:
    """SQL (and args) true when the current stage's roles (space separated) include one of `roles`."""
    roles = sorted(roles)
    if not roles:
        return "FALSE", []
    return "(" + " OR ".join(["CONCAT(' ', st.required_role, ' ') LIKE %s"] * len(roles)) + ")", [f"% {r} %" for r in roles]


class Queries:
    def __init__(self, db: Database, settings: Settings):
        self.db = db
        self.s = settings

    # ------------------------------------------------------------------ tenants
    def tenants(self) -> list[dict]:
        rows = self.db.all("SELECT tenant_id, tenant_code, status, source_version, synchronized_at FROM tenant_registry ORDER BY tenant_code")
        return [self._tenant(r) for r in rows]

    def tenant(self, tenant_id: str | None) -> dict | None:
        if not tenant_id:
            return None
        r = self.db.one("SELECT tenant_id, tenant_code, status, source_version, synchronized_at FROM tenant_registry WHERE tenant_id = %s",
                        (tenant_id,))
        return self._tenant(r) if r else None

    def tenant_by_code(self, code: str) -> dict | None:
        r = self.db.one("SELECT tenant_id, tenant_code, status, source_version, synchronized_at FROM tenant_registry WHERE tenant_code = %s",
                        (code,))
        return self._tenant(r) if r else None

    @staticmethod
    def _tenant(r: dict) -> dict:
        return {"tenantId": r["tenant_id"], "tenantCode": r["tenant_code"], "status": r["status"], "sourceVersion": r["source_version"],
                "synchronizedAt": iso(r["synchronized_at"]), "platform": r["tenant_id"] == PLATFORM_TENANT}

    # ------------------------------------------------------------------ requests
    _SUMMARY = ("SELECT r.*, p.policy_code, p.version AS policy_version, p.name AS policy_name, st.name AS stage_name, "
                "st.required_role AS stage_roles, st.quorum AS stage_quorum, "
                "(SELECT COUNT(*) FROM approval_decision d WHERE d.tenant_id = si.tenant_id AND d.stage_instance_id = si.id "
                " AND d.decision = 'APPROVE') AS stage_approvals, "
                "(SELECT COUNT(*) FROM approval_stage s2 WHERE s2.tenant_id = r.tenant_id AND s2.policy_id = r.policy_id) AS stage_count "
                "FROM approval_request r JOIN approval_policy p ON p.tenant_id = r.tenant_id AND p.id = r.policy_id "
                "LEFT JOIN approval_stage st ON st.tenant_id = r.tenant_id AND st.policy_id = r.policy_id AND st.sequence_no = r.current_stage "
                "LEFT JOIN stage_instance si ON si.tenant_id = r.tenant_id AND si.request_id = r.id AND si.stage_id = st.id ")

    def _summary(self, r: dict) -> dict:
        return {"approvalId": _u(r["request_uuid"]), "proposalId": _u(r["proposal_uuid"]), "summary": r["summary"],
                "commandType": r["command_type"], "action": ACTIONS[r["command_type"]].label if r["command_type"] in ACTIONS else r["command_type"],
                "targetService": r["target_service"], "agentClientId": r["agent_client_id"], "status": r["status"],
                "policy": {"code": r["policy_code"], "version": r["policy_version"], "name": r["policy_name"]},
                "magnitude": _num(r["magnitude"]),
                "currentStage": ({"sequenceNo": r["current_stage"], "of": r["stage_count"], "name": r["stage_name"],
                                  "roles": str(r["stage_roles"]).split(), "quorum": r["stage_quorum"], "approvals": r["stage_approvals"]}
                                 if r["current_stage"] else None),
                "requestedAt": iso(r["requested_at"]), "expiresAt": iso(r["expires_at"]), "decidedAt": iso(r["decided_at"]),
                "executedAt": iso(r["executed_at"]), "executedBy": r["executed_by"], "resultRef": r["result_ref"]}

    def requests(self, tenant_id: str, status: str | None = None, command: str | None = None, agent: str | None = None,
                 queue_for: tuple[str, set[str]] | None = None, page_no: int = 0, size: int = 25) -> dict:
        """queue_for = (subject, roles): PENDING requests whose current stage these roles may decide and this person has not."""
        where, args = ["r.tenant_id = %s"], [tenant_id]
        if status:
            where.append("r.status = %s"); args.append(status)
        if command:
            where.append("r.command_type = %s"); args.append(command)
        if agent:
            where.append("r.agent_client_id = %s"); args.append(agent)
        if queue_for is not None:
            subject, roles = queue_for
            clause, cargs = queue_clause(roles)
            where.append("r.status = 'PENDING'")
            where.append(clause); args += cargs
            where.append("NOT EXISTS (SELECT 1 FROM approval_decision d JOIN approval_candidate c ON c.tenant_id = d.tenant_id AND c.id = d.candidate_id "
                         "JOIN stage_instance s3 ON s3.tenant_id = d.tenant_id AND s3.id = d.stage_instance_id "
                         "WHERE s3.tenant_id = r.tenant_id AND s3.request_id = r.id AND c.approver_subject = %s)")
            args.append(subject)
        w = " AND ".join(where)
        total = self.db.one(f"SELECT COUNT(*) AS n FROM approval_request r "
                            f"JOIN approval_policy p ON p.tenant_id = r.tenant_id AND p.id = r.policy_id "
                            f"LEFT JOIN approval_stage st ON st.tenant_id = r.tenant_id AND st.policy_id = r.policy_id AND st.sequence_no = r.current_stage "
                            f"WHERE {w}", args)["n"]
        order = "r.expires_at ASC, r.id ASC" if queue_for is not None or status == "PENDING" else "r.id DESC"
        rows = self.db.all(self._SUMMARY + f"WHERE {w} ORDER BY {order} LIMIT %s OFFSET %s", args + [size, page_no * size])
        return page([self._summary(r) for r in rows], total, page_no, size)

    def request_row(self, tenant_id: str, approval_id: str) -> dict:
        rid = _uuid(approval_id)
        r = self.db.one(self._SUMMARY + "WHERE r.tenant_id = %s AND r.request_uuid = %s", (tenant_id, rid.bytes)) if rid else None
        if r is None:
            raise NotFound("REQUEST_NOT_FOUND", f"No approval request {approval_id}")
        return r

    def by_proposal(self, tenant_id: str, proposal_id: str) -> str:
        pid = _uuid(proposal_id)
        r = self.db.one("SELECT request_uuid FROM approval_request WHERE tenant_id = %s AND proposal_uuid = %s", (tenant_id, pid.bytes)) if pid else None
        if r is None:
            raise NotFound("REQUEST_NOT_FOUND", f"No approval request for proposal {proposal_id}")
        return _u(r["request_uuid"])

    def request(self, tenant_id: str, approval_id: str) -> dict:
        r = self.request_row(tenant_id, approval_id)
        rid = r["id"]
        v = self._summary(r)
        payload = _json(r["payload"])
        v.update({"rationale": r["rationale"], "payload": payload, "actionHash": bytes(r["action_hash"]).hex(),
                  "invocationId": _u(r["invocation_uuid"]), "agentRunId": _u(r["agent_run_uuid"]), "result": _json(r["result"]),
                  "rowVersion": r["row_version"]})
        stages = self.db.all("SELECT s.*, si.id AS si_id, si.status AS si_status, si.completed_at FROM approval_stage s "
                             "LEFT JOIN stage_instance si ON si.tenant_id = s.tenant_id AND si.stage_id = s.id AND si.request_id = %s "
                             "WHERE s.tenant_id = %s AND s.policy_id = %s ORDER BY s.sequence_no", (rid, tenant_id, r["policy_id"]))
        decisions = self.db.all("SELECT d.*, c.approver_subject, c.approver_name, c.roles_held FROM approval_decision d "
                                "JOIN approval_candidate c ON c.tenant_id = d.tenant_id AND c.id = d.candidate_id "
                                "JOIN stage_instance si ON si.tenant_id = d.tenant_id AND si.id = d.stage_instance_id "
                                "WHERE si.tenant_id = %s AND si.request_id = %s ORDER BY d.id", (tenant_id, rid))
        v["stages"] = [{"sequenceNo": s["sequence_no"], "name": s["name"], "roles": str(s["required_role"]).split(), "quorum": s["quorum"],
                        "status": s["si_status"] or "NOT_STARTED", "completedAt": iso(s["completed_at"]),
                        "decisions": [{"decision": d["decision"], "by": d["approver_name"] or d["approver_subject"], "subject": d["approver_subject"],
                                       "rolesHeld": str(d["roles_held"]).split(), "justification": d["justification"], "decidedAt": iso(d["decided_at"]),
                                       "actionHash": bytes(d["action_hash"]).hex()}
                                      for d in decisions if d["stage_instance_id"] == s["si_id"]]}
                       for s in stages]
        v["decidedBy"] = sorted({d["approver_subject"] for d in decisions})
        v["history"] = [{"status": h["status"], "at": iso(h["occurred_at"]), "actor": h["actor"], "detail": h["detail"]}
                        for h in self.db.all("SELECT * FROM approval_history WHERE tenant_id = %s AND request_id = %s ORDER BY occurred_at, id",
                                             (tenant_id, rid))]
        v["comments"] = [{"id": c["id"], "author": c["author_subject"], "comment": c["comment"], "at": iso(c["created_at"])}
                         for c in self.db.all("SELECT * FROM approval_comment WHERE tenant_id = %s AND request_id = %s ORDER BY id", (tenant_id, rid))]
        v["exceptions"] = [{"reason": x["reason"], "status": x["status"], "httpStatus": x["http_status"], "detail": x["detail"],
                            "at": iso(x["occurred_at"]), "by": x["created_by"]}
                           for x in self.db.all("SELECT * FROM approval_exception WHERE tenant_id = %s AND request_id = %s ORDER BY id",
                                                (tenant_id, rid))]
        v["scopes"] = [{"type": s["scope_type"], "ref": s["scope_ref"]}
                       for s in self.db.all("SELECT * FROM request_scope WHERE tenant_id = %s AND request_id = %s ORDER BY id", (tenant_id, rid))]
        v["impacts"] = [{"entityType": i["entity_type"], "entityRef": i["entity_ref"], "impact": i["impact_code"],
                         "amount": _num(i["estimated_amount"])}
                        for i in self.db.all("SELECT * FROM approval_impact WHERE tenant_id = %s AND request_id = %s ORDER BY id", (tenant_id, rid))]
        v["evidence"] = [{"ref": e["evidence_ref"], "hash": bytes(e["evidence_hash"]).hex()}
                         for e in self.db.all("SELECT * FROM approval_evidence WHERE tenant_id = %s AND request_id = %s ORDER BY id", (tenant_id, rid))]
        g = self.db.one("SELECT g.*, c.consumed_at, c.invocation_uuid AS used_by FROM approval_grant g LEFT JOIN grant_consumption c "
                        "ON c.tenant_id = g.tenant_id AND c.grant_id = g.id WHERE g.tenant_id = %s AND g.request_id = %s", (tenant_id, rid))
        v["grant"] = ({"grantId": _u(g["grant_uuid"]), "actionHash": bytes(g["action_hash"]).hex(), "expiresAt": iso(g["expires_at"]),
                       "consumedAt": iso(g["consumed_at"]), "idempotencyKey": "approval-" + _u(g["grant_uuid"])} if g else None)
        links = {"proposal": f"{self.s.ui_links['mcp-gateway']}/ui/proposals/{v['proposalId']}"}
        if v["invocationId"]:
            links["toolCall"] = f"{self.s.ui_links['mcp-gateway']}/ui/tool-calls/{v['invocationId']}"
        res = v["result"] or {}
        if res.get("uiPath"):
            links["result"] = self.s.ui_links.get(r["target_service"], "") + res["uiPath"]
        v["links"] = links
        return v

    # ------------------------------------------------------------------ dashboard, metrics
    def dashboard(self, tenant_id: str, subject: str, roles: set[str]) -> dict:
        counts = {s: 0 for s in STATUSES}
        for row in self.db.all("SELECT status, COUNT(*) AS n FROM approval_request WHERE tenant_id = %s GROUP BY status", (tenant_id,)):
            counts[row["status"]] = row["n"]
        by_action = self.db.all("SELECT command_type, SUM(status = 'PENDING') AS pending, SUM(status = 'EXECUTED') AS executed, "
                                "SUM(status = 'REJECTED') AS rejected, COUNT(*) AS total FROM approval_request WHERE tenant_id = %s "
                                "GROUP BY command_type ORDER BY command_type", (tenant_id,))
        soon = self.db.one("SELECT COUNT(*) AS n FROM approval_request WHERE tenant_id = %s AND status = 'PENDING' "
                           "AND expires_at < UTC_TIMESTAMP(6) + INTERVAL 1 DAY", (tenant_id,))["n"]
        return {"counts": counts, "total": sum(counts.values()), "expiringWithinDay": soon,
                "myQueue": self.requests(tenant_id, queue_for=(subject, roles), size=5),
                "recent": self.requests(tenant_id, size=8)["content"],
                "byAction": [{"commandType": a["command_type"], "action": ACTIONS[a["command_type"]].label if a["command_type"] in ACTIONS else
                              a["command_type"], "pending": int(a["pending"] or 0), "executed": int(a["executed"] or 0),
                              "rejected": int(a["rejected"] or 0), "total": a["total"]} for a in by_action],
                "policies": self.policies(tenant_id)}

    def metrics(self, tenant_id: str, hours: int) -> list[dict]:
        rows = self.db.all("SELECT p.policy_code, p.command_type, SUM(m.request_count) AS requests, SUM(m.approved_count) AS approved, "
                           "SUM(m.rejected_count) AS rejected, SUM(m.executed_count) AS executed, SUM(m.failed_count) AS failed "
                           "FROM approval_metric m JOIN approval_policy p ON p.tenant_id = m.tenant_id AND p.id = m.policy_id "
                           "WHERE m.tenant_id = %s AND m.bucket_start >= UTC_TIMESTAMP(6) - INTERVAL %s HOUR "
                           "GROUP BY p.policy_code, p.command_type ORDER BY p.policy_code", (tenant_id, hours))
        return [{"policy": r["policy_code"], "commandType": r["command_type"], "requests": int(r["requests"] or 0),
                 "approved": int(r["approved"] or 0), "rejected": int(r["rejected"] or 0), "executed": int(r["executed"] or 0),
                 "failed": int(r["failed"] or 0)} for r in rows]

    # ------------------------------------------------------------------ policies
    def _policy(self, p: dict) -> dict:
        stages = self.db.all("SELECT * FROM approval_stage WHERE tenant_id = %s AND policy_id = %s ORDER BY sequence_no", (p["tenant_id"], p["id"]))
        return {"code": p["policy_code"], "version": p["version"], "commandType": p["command_type"],
                "action": ACTIONS[p["command_type"]].label if p["command_type"] in ACTIONS else p["command_type"], "name": p["name"],
                "riskTier": p["risk_tier"], "minMagnitude": _num(p["min_magnitude"]), "quorum": p["quorum"], "timeoutSeconds": p["timeout_seconds"],
                "status": p["lifecycle_status"], "rowVersion": p["row_version"], "updatedAt": iso(p["updated_at"]), "updatedBy": p["updated_by"],
                "stages": [{"sequenceNo": s["sequence_no"], "name": s["name"], "roles": str(s["required_role"]).split(), "quorum": s["quorum"]}
                           for s in stages]}

    def policies(self, tenant_id: str) -> list[dict]:
        rows = self.db.all("SELECT * FROM approval_policy WHERE tenant_id = %s AND lifecycle_status = 'ACTIVE' ORDER BY command_type, min_magnitude",
                           (tenant_id,))
        return [self._policy(p) for p in rows]

    def policy(self, tenant_id: str, code: str) -> dict:
        rows = self.db.all("SELECT * FROM approval_policy WHERE tenant_id = %s AND policy_code = %s ORDER BY version DESC", (tenant_id, code))
        if not rows:
            raise NotFound("POLICY_NOT_FOUND", f"No approval policy {code}")
        current = next((p for p in rows if p["lifecycle_status"] == "ACTIVE"), rows[0])
        v = self._policy(current)
        v["versions"] = [{"version": p["version"], "status": p["lifecycle_status"], "updatedAt": iso(p["updated_at"]), "updatedBy": p["created_by"],
                          "requests": self.db.one("SELECT COUNT(*) AS n FROM approval_request WHERE tenant_id = %s AND policy_id = %s",
                                                  (tenant_id, p["id"]))["n"]} for p in rows]
        return v
