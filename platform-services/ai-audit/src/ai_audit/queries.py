"""Reads for the REST API and the UI: runs (traces) with their spans and evidence, events, the chain and its checks."""
from __future__ import annotations

import json
import uuid
from decimal import Decimal

from .config import PLATFORM_TENANT, Settings
from .db import Database
from .evidence import AI_SOURCES, CHAIN_CODE, content_hash
from .outbox import iso

OUTCOMES = ("SUCCESS", "FAILURE", "DENIED", "ERROR", "PENDING")
RUN_STATUSES = ("QUEUED", "RUNNING", "WAITING_APPROVAL", "WAITING_COLLEAGUE", "COMPLETED", "FAILED", "CANCELLED", "TIMED_OUT")
FINAL = ("COMPLETED", "FAILED", "CANCELLED", "TIMED_OUT")


class NotFound(Exception):
    def __init__(self, code: str, message: str):
        super().__init__(message)
        self.code = code


def _u(b) -> str | None:
    return str(uuid.UUID(bytes=bytes(b))) if b else None


def _h(b) -> str | None:
    return bytes(b).hex() if b else None


def _uuid_or_404(v: str, code: str, what: str) -> bytes:
    try:
        return uuid.UUID(str(v)).bytes
    except ValueError:
        raise NotFound(code, f"No {what} {v}")


def _money(v) -> str:
    return str((v or Decimal(0)).quantize(Decimal("0.000001")))


def _ms(a, b) -> int | None:
    return int((b - a).total_seconds() * 1000) if a and b else None


def _bar(offset: float, length: float) -> dict:
    """Where a span's bar starts and how long it is, in half-percent steps of the run (CSS classes o-<n> and w-<n>, n = 0..200)."""
    o = min(max(int(round(offset * 200)), 0), 199)
    w = min(max(int(round(length * 200)), 1), 200 - o)
    return {"barOffset": o, "barWidth": w}


def _page(rows: list[dict], total: int, page: int, size: int) -> dict:
    return {"content": rows, "page": page, "size": size, "totalElements": total, "totalPages": (total + size - 1) // size if size else 0}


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

    @staticmethod
    def _tenant(r: dict) -> dict:
        return {"tenantId": r["tenant_id"], "tenantCode": r["tenant_code"], "status": r["status"], "sourceVersion": r["source_version"],
                "synchronizedAt": iso(r["synchronized_at"]), "platform": r["tenant_id"] == PLATFORM_TENANT}

    # ------------------------------------------------------------------ traces
    def _trace(self, r: dict) -> dict:
        run = _u(r["run_uuid"])
        return {"runId": run, "traceId": _u(r["trace_uuid"]), "agent": {"id": r["agent_id"], "code": r["agent_code"]},
                "taskTitle": r["task_title"], "status": r["run_status"] or "UNKNOWN", "final": r["run_status"] in FINAL,
                "startedAt": iso(r["started_at"]), "endedAt": iso(r["ended_at"]), "lastEventAt": iso(r["last_event_at"]),
                "durationMs": _ms(r["started_at"], r["ended_at"]),
                "counts": {"events": r["event_count"], "modelCalls": r["model_calls"], "toolCalls": r["tool_calls"], "denials": r["denials"],
                           "proposals": r["approvals"], "effects": r["effects"]},
                "tokens": {"input": r["input_tokens"], "output": r["output_tokens"]}, "costUsd": _money(r["cost_usd"]),
                "startedByPerson": r["initiator_hash"] is not None, "initiatorHash": _h(r["initiator_hash"]),
                "links": {"run": f"{self.s.ui_links['agent-runtime']}/ui/runs/{run}"}}

    def traces(self, tenant: str, agent: str | None = None, status: str | None = None, q: str | None = None, denied: bool = False,
               page: int = 0, size: int = 25) -> dict:
        where, args = ["tenant_id = %s"], [tenant]
        if agent:
            where.append("(agent_id = %s OR agent_code = %s)")
            args += [agent, agent]
        if status == "ACTIVE":
            where.append("(run_status IS NULL OR run_status NOT IN ('COMPLETED','FAILED','CANCELLED','TIMED_OUT'))")
        elif status:
            where.append("run_status = %s")
            args.append(status)
        if q:
            where.append("task_title LIKE %s")
            args.append("%" + q.replace("%", r"\%").replace("_", r"\_") + "%")
        if denied:
            where.append("denials > 0")
        w = " AND ".join(where)
        total = self.db.one(f"SELECT COUNT(*) AS n FROM execution_trace WHERE {w}", args)["n"]
        rows = self.db.all(f"SELECT * FROM execution_trace WHERE {w} ORDER BY last_event_at DESC, id DESC LIMIT %s OFFSET %s",
                           args + [size, page * size])
        return _page([self._trace(r) for r in rows], total, page, size)

    def agents(self, tenant: str) -> list[str]:
        return [r["a"] for r in self.db.all("SELECT DISTINCT agent_id AS a FROM execution_trace WHERE tenant_id = %s AND agent_id IS NOT NULL "
                                            "ORDER BY agent_id", (tenant,))]

    def trace(self, tenant: str, run_id: str) -> dict:
        r = self.db.one("SELECT * FROM execution_trace WHERE tenant_id = %s AND run_uuid = %s",
                        (tenant, _uuid_or_404(run_id, "TRACE_NOT_FOUND", "AI run")))
        if r is None:
            raise NotFound("TRACE_NOT_FOUND", f"No evidence of AI run {run_id}")
        t = self._trace(r)
        tid = r["id"]
        spans = self.db.all("SELECT s.*, p.span_key AS parent_key FROM trace_span s LEFT JOIN trace_span p ON p.tenant_id = s.tenant_id "
                            "AND p.id = s.parent_span_id WHERE s.tenant_id = %s AND s.trace_id = %s ORDER BY s.started_at, s.id", (tenant, tid))
        first = min((s["started_at"] for s in spans), default=r["started_at"])
        last = max((s["ended_at"] or s["started_at"] for s in spans), default=r["last_event_at"])
        width = max((last - first).total_seconds(), 0.001)
        t["spans"] = [{"key": s["span_key"], "operation": s["operation"], "service": s["service"], "status": s["status"], "detail": s["detail"],
                       "startedAt": iso(s["started_at"]), "endedAt": iso(s["ended_at"]), "durationMs": _ms(s["started_at"], s["ended_at"]),
                       "parentKey": s["parent_key"], "open": s["ended_at"] is None,
                       **_bar((s["started_at"] - first).total_seconds() / width, ((s["ended_at"] or last) - s["started_at"]).total_seconds() / width)}
                      for s in spans]
        t["events"] = [self._event_row(e) for e in self.db.all(
            "SELECT e.*, s.source_code, c.sequence_no FROM audit_event e JOIN audit_source s ON s.tenant_id = e.tenant_id AND s.id = e.source_id "
            "LEFT JOIN chain_entry c ON c.tenant_id = e.tenant_id AND c.event_id = e.id WHERE e.tenant_id = %s AND e.trace_id = %s "
            "ORDER BY e.occurred_at, e.id", (tenant, tid))]
        t["modelCalls"] = [{"requestId": _u(m["request_uuid"]), "provider": m["provider"], "model": m["model_name"], "outcome": m["outcome"],
                            "inputTokens": m["input_tokens"], "outputTokens": m["output_tokens"], "stopReason": m["stop_reason"],
                            "costUsd": _money(m["cost_usd"]) if m["cost_usd"] is not None else None, "promptHash": _h(m["prompt_hash"]),
                            "responseHash": _h(m["response_hash"]), "occurredAt": iso(m["occurred_at"]), "eventId": _u(m["event_uuid"]),
                            "link": f"{self.s.ui_links['llm-gateway']}/ui/requests/{_u(m['request_uuid'])}"}
                           for m in self._typed(tenant, tid, "model_event")]
        t["toolCalls"] = [{"invocationId": _u(x["invocation_uuid"]), "tool": x["tool_name"], "effect": x["effect"], "durationMs": x["duration_ms"],
                           "outcome": x["outcome"], "occurredAt": iso(x["occurred_at"]), "eventId": _u(x["event_uuid"])}
                          for x in self._typed(tenant, tid, "tool_event")]
        t["policyDecisions"] = [{"policy": x["policy_code"], "subject": x["subject"], "outcome": x["outcome"], "reasonCode": x["reason_code"],
                                 "occurredAt": iso(x["occurred_at"]), "eventId": _u(x["event_uuid"]), "service": x["source_code"]}
                                for x in self._typed(tenant, tid, "policy_event")]
        t["approvals"] = [{"approvalId": _u(x["approval_uuid"]), "proposalId": _u(x["proposal_uuid"]), "commandType": x["command_type"],
                           "summary": x["summary"], "outcome": x["outcome"], "occurredAt": iso(x["occurred_at"]), "eventId": _u(x["event_uuid"]),
                           "service": x["source_code"], "link": f"{self.s.ui_links['approval-inbox']}/ui/requests/{_u(x['approval_uuid'])}"
                           if x["source_code"] == "approval-inbox" else None}
                          for x in self._typed(tenant, tid, "approval_event")]
        t["effects"] = [{"commandId": _u(x["command_uuid"]), "approvalId": _u(x["approval_uuid"]), "commandType": x["command_type"],
                         "summary": x["summary"], "targetService": x["target_service"], "result": x["result_code"],
                         "occurredAt": iso(x["occurred_at"]), "eventId": _u(x["event_uuid"]),
                         "link": f"{self.s.ui_links['approval-inbox']}/ui/requests/{_u(x['approval_uuid'])}"}
                        for x in self._typed(tenant, tid, "business_effect")]
        t["services"] = sorted({e["service"] for e in t["events"]})
        return t

    def _typed(self, tenant: str, trace_id: int, table: str) -> list[dict]:
        return self.db.all(f"SELECT x.*, e.occurred_at, e.event_uuid, s.source_code FROM {table} x JOIN audit_event e ON e.tenant_id = x.tenant_id "
                           f"AND e.id = x.event_id JOIN audit_source s ON s.tenant_id = e.tenant_id AND s.id = e.source_id "
                           f"WHERE x.tenant_id = %s AND e.trace_id = %s ORDER BY e.occurred_at, e.id", (tenant, trace_id))

    # ------------------------------------------------------------------ events
    @staticmethod
    def _event_row(e: dict) -> dict:
        return {"eventId": _u(e["event_uuid"]), "type": e["event_type"], "service": e["source_code"], "category": e["category"],
                "action": e["action"], "outcome": e["outcome"], "severity": e["severity"], "reasonCode": e["reason_code"],
                "actorType": e["actor_type"], "actorClientId": e["actor_client_id"], "resourceType": e["resource_type"],
                "resourceId": e["resource_id"], "spanKey": e["span_key"], "occurredAt": iso(e["occurred_at"]), "receivedAt": iso(e["received_at"]),
                "sequence": e.get("sequence_no"), "contentHash": _h(e["content_hash"]), "runId": _u(e.get("run_uuid")) if e.get("run_uuid") else None}

    def events(self, tenant: str, source: str | None = None, etype: str | None = None, outcome: str | None = None, run: str | None = None,
               page: int = 0, size: int = 50) -> dict:
        where, args = ["e.tenant_id = %s"], [tenant]
        if source:
            where.append("s.source_code = %s")
            args.append(source)
        if etype:
            where.append("e.event_type = %s")
            args.append(etype)
        if outcome:
            where.append("e.outcome = %s")
            args.append(outcome)
        if run:
            where.append("t.run_uuid = %s")
            args.append(_uuid_or_404(run, "TRACE_NOT_FOUND", "AI run"))
        w = " AND ".join(where)
        base = ("FROM audit_event e JOIN audit_source s ON s.tenant_id = e.tenant_id AND s.id = e.source_id "
                "LEFT JOIN execution_trace t ON t.tenant_id = e.tenant_id AND t.id = e.trace_id "
                "LEFT JOIN chain_entry c ON c.tenant_id = e.tenant_id AND c.event_id = e.id WHERE " + w)
        total = self.db.one("SELECT COUNT(*) AS n " + base, args)["n"]
        rows = self.db.all("SELECT e.*, s.source_code, c.sequence_no, t.run_uuid " + base + " ORDER BY e.id DESC LIMIT %s OFFSET %s",
                           args + [size, page * size])
        return _page([self._event_row(r) for r in rows], total, page, size)

    def event_types(self, tenant: str) -> list[str]:
        return [r["t"] for r in self.db.all("SELECT DISTINCT event_type AS t FROM audit_event WHERE tenant_id = %s ORDER BY event_type", (tenant,))]

    def event(self, tenant: str, event_id: str) -> dict:
        e = self.db.one("SELECT e.*, s.source_code, c.sequence_no, c.previous_hash, c.entry_hash, t.run_uuid FROM audit_event e "
                        "JOIN audit_source s ON s.tenant_id = e.tenant_id AND s.id = e.source_id "
                        "LEFT JOIN execution_trace t ON t.tenant_id = e.tenant_id AND t.id = e.trace_id "
                        "LEFT JOIN chain_entry c ON c.tenant_id = e.tenant_id AND c.event_id = e.id WHERE e.tenant_id = %s AND e.event_uuid = %s",
                        (tenant, _uuid_or_404(event_id, "EVENT_NOT_FOUND", "evidence event")))
        if e is None:
            raise NotFound("EVENT_NOT_FOUND", f"No evidence event {event_id}")
        out = self._event_row(e)
        recomputed = content_hash(e["evidence"])
        out.update(evidence=json.loads(e["evidence"]), recomputedHash=recomputed.hex(), contentIntact=recomputed == bytes(e["content_hash"]),
                   chain={"sequence": e["sequence_no"], "previousHash": _h(e["previous_hash"]), "entryHash": _h(e["entry_hash"])})
        return out

    # ------------------------------------------------------------------ chain and checks
    def chain(self, tenant: str) -> dict:
        c = self.db.one("SELECT id, head_sequence, head_hash, created_at, updated_at FROM audit_chain WHERE tenant_id = %s AND chain_code = %s",
                        (tenant, CHAIN_CODE))
        if c is None:
            return {"chain": CHAIN_CODE, "exists": False, "headSequence": 0, "headHash": None, "anchors": [], "checks": [], "lastCheck": None,
                    "lastAnchor": None, "sinceLastAnchor": 0}
        anchors = [{"sequence": a["sequence_no"], "anchorHash": _h(a["anchor_hash"]), "signature": a["signature_ref"], "anchoredAt": iso(a["anchored_at"]),
                    "by": a["created_by"]}
                   for a in self.db.all("SELECT * FROM chain_anchor WHERE tenant_id = %s AND chain_id = %s ORDER BY sequence_no DESC LIMIT 30",
                                        (tenant, c["id"]))]
        checks = [self._check(x) for x in self.db.all("SELECT * FROM integrity_check WHERE tenant_id = %s AND chain_id = %s ORDER BY id DESC LIMIT 20",
                                                      (tenant, c["id"]))]
        return {"chain": CHAIN_CODE, "exists": True, "headSequence": c["head_sequence"], "headHash": _h(c["head_hash"]), "startedAt": iso(c["created_at"]),
                "lastEntryAt": iso(c["updated_at"]), "anchors": anchors, "checks": checks, "lastCheck": checks[0] if checks else None,
                "lastAnchor": anchors[0] if anchors else None,
                "sinceLastAnchor": c["head_sequence"] - (anchors[0]["sequence"] if anchors else 0)}

    @staticmethod
    def _check(x: dict) -> dict:
        return {"checkId": _u(x["run_uuid"]), "result": x["result"], "kind": x["kind"], "entriesChecked": x["entries_checked"],
                "headSequence": x["head_sequence"], "issues": x["issue_count"], "durationMs": x["duration_ms"], "checkedAt": iso(x["checked_at"]),
                "by": x["created_by"]}

    def check(self, tenant: str, check_id: str) -> dict:
        x = self.db.one("SELECT * FROM integrity_check WHERE tenant_id = %s AND run_uuid = %s",
                        (tenant, _uuid_or_404(check_id, "CHECK_NOT_FOUND", "integrity check")))
        if x is None:
            raise NotFound("CHECK_NOT_FOUND", f"No integrity check {check_id}")
        out = self._check(x)
        out["issueList"] = [{"sequence": i["sequence_no"], "code": i["issue_code"], "detail": i["detail"]}
                            for i in self.db.all("SELECT * FROM integrity_issue WHERE tenant_id = %s AND check_id = %s ORDER BY id", (tenant, x["id"]))]
        return out

    # ------------------------------------------------------------------ overview
    def sources(self, tenant: str) -> list[dict]:
        rows = self.db.all("SELECT s.source_code, (SELECT COUNT(*) FROM audit_event e WHERE e.tenant_id = s.tenant_id AND e.source_id = s.id) AS total, "
                           "(SELECT COALESCE(SUM(m.event_count), 0) FROM audit_metric m WHERE m.tenant_id = s.tenant_id AND m.source_id = s.id "
                           "AND m.bucket_start >= UTC_TIMESTAMP() - INTERVAL 24 HOUR) AS last24h, "
                           "(SELECT MAX(e.occurred_at) FROM audit_event e WHERE e.tenant_id = s.tenant_id AND e.source_id = s.id) AS latest "
                           "FROM audit_source s WHERE s.tenant_id = %s", (tenant,))
        by = {r["source_code"]: r for r in rows}
        return [{"service": src, "events": int(by[src]["total"]) if src in by else 0, "last24h": int(by[src]["last24h"]) if src in by else 0,
                 "latest": iso(by[src]["latest"]) if src in by else None} for src in AI_SOURCES]

    def overview(self, tenant: str) -> dict:
        tot = self.db.one("SELECT COUNT(*) AS runs, COALESCE(SUM(event_count),0) AS events, COALESCE(SUM(model_calls),0) AS models, "
                          "COALESCE(SUM(tool_calls),0) AS tools, COALESCE(SUM(denials),0) AS denials, COALESCE(SUM(approvals),0) AS proposals, "
                          "COALESCE(SUM(effects),0) AS effects, COALESCE(SUM(cost_usd),0) AS cost, "
                          "COALESCE(SUM(last_event_at >= UTC_TIMESTAMP() - INTERVAL 24 HOUR),0) AS runs24h FROM execution_trace WHERE tenant_id = %s",
                          (tenant,))
        denials = self.db.all("SELECT p.policy_code, p.subject, p.reason_code, e.occurred_at, e.event_uuid, t.run_uuid, t.agent_id, s.source_code "
                              "FROM policy_event p JOIN audit_event e ON e.tenant_id = p.tenant_id AND e.id = p.event_id "
                              "JOIN audit_source s ON s.tenant_id = e.tenant_id AND s.id = e.source_id "
                              "JOIN execution_trace t ON t.tenant_id = e.tenant_id AND t.id = e.trace_id WHERE p.tenant_id = %s "
                              "ORDER BY e.occurred_at DESC LIMIT 8", (tenant,))
        return {"totals": {"runs": int(tot["runs"]), "runs24h": int(tot["runs24h"]), "events": int(tot["events"]), "modelCalls": int(tot["models"]),
                           "toolCalls": int(tot["tools"]), "denials": int(tot["denials"]), "proposals": int(tot["proposals"]),
                           "effects": int(tot["effects"]), "costUsd": _money(tot["cost"])},
                "sources": self.sources(tenant), "recent": self.traces(tenant, size=8)["content"], "chain": self.chain(tenant),
                "denials": [{"policy": d["policy_code"], "subject": d["subject"], "reasonCode": d["reason_code"], "occurredAt": iso(d["occurred_at"]),
                             "eventId": _u(d["event_uuid"]), "runId": _u(d["run_uuid"]), "agent": d["agent_id"], "service": d["source_code"]}
                            for d in denials]}
