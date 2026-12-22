"""Read models for the REST API and the UI: runs, a run with its timeline, the overview, a person's conversation."""
from __future__ import annotations

import json
import uuid
from datetime import timedelta

from .db import Database
from .errors import ApiError, NotFound
from .outbox import iso, now_utc
from .registry import Registry
from .runs import FINAL, STATUSES, WAITING


def _u(b) -> str | None:
    return str(uuid.UUID(bytes=bytes(b))) if b else None


def _json(v):
    if v is None:
        return None
    return json.loads(v) if isinstance(v, (str, bytes)) else v


def page_of(rows: list, total: int, page: int, size: int) -> dict:
    return {"content": rows, "page": page, "size": size, "totalElements": total, "totalPages": max(1, -(-total // size)) if total else 0}


RUN_COLS = ("r.id, r.run_uuid, r.agent_code, r.agent_client_id, r.task_title, r.status, r.trigger_type, r.initiator_subject, r.started_at, "
            "r.ended_at, r.deadline_at, r.input_tokens, r.output_tokens, r.summary, r.error_code, r.error_message, r.parent_run_id, "
            "r.agent_version_ref, r.correlation_id, b.steps_used, b.max_steps, "
            "(SELECT p.run_uuid FROM agent_run p WHERE p.tenant_id=r.tenant_id AND p.id=r.parent_run_id) AS parent_uuid")


class Queries:
    def __init__(self, orch: Database, registry: Registry):
        self.db = orch
        self.registry = registry

    def _names(self, tenant_id: str) -> dict[str, dict]:
        return {p.code: {"code": p.code, "name": p.name, "title": p.title, "status": "ACTIVE" if p.active else "PAUSED"}
                for p in self.registry.profiles(tenant_id)}

    def _run(self, r: dict, names: dict) -> dict:
        return {"runId": _u(r["run_uuid"]), "agent": names.get(r["agent_code"], {"code": r["agent_code"], "name": r["agent_code"], "title": ""}),
                "agentClientId": r["agent_client_id"], "taskTitle": r["task_title"], "status": r["status"], "trigger": r["trigger_type"],
                "initiator": r["initiator_subject"], "parentRunId": _u(r.get("parent_uuid")), "startedAt": iso(r["started_at"]),
                "endedAt": iso(r["ended_at"]), "deadlineAt": iso(r["deadline_at"]), "inputTokens": r["input_tokens"],
                "outputTokens": r["output_tokens"], "steps": r.get("steps_used"), "maxSteps": r.get("max_steps"), "summary": r["summary"],
                "errorCode": r["error_code"], "errorMessage": r["error_message"], "final": r["status"] in FINAL,
                "correlationId": r.get("correlation_id")}

    # ------------------------------------------------------------------------------------------- lists
    def runs(self, tenant_id: str, agent: str | None = None, status: str | None = None, initiator: str | None = None,
             top_level: bool = False, page: int = 0, size: int = 20) -> dict:
        if status and status not in STATUSES and status != "ACTIVE":
            raise ApiError(400, "VALIDATION_FAILED", "Unknown status", [{"field": "status", "message": "one of " + ", ".join(STATUSES + ("ACTIVE",))}])
        if not 1 <= size <= 100:
            raise ApiError(400, "VALIDATION_FAILED", "size must be 1-100", [{"field": "size", "message": "1 to 100"}])
        where, args = ["r.tenant_id=%s"], [tenant_id]
        if agent:
            where.append("r.agent_code=%s")
            args.append(agent)
        if status == "ACTIVE":
            where.append("r.status IN ('QUEUED','RUNNING','WAITING_APPROVAL','WAITING_COLLEAGUE')")
        elif status:
            where.append("r.status=%s")
            args.append(status)
        if initiator:
            where.append("r.initiator_subject=%s")
            args.append(initiator)
        if top_level:
            where.append("r.parent_run_id IS NULL")
        w = " AND ".join(where)
        total = self.db.one(f"SELECT COUNT(*) AS n FROM agent_run r WHERE {w}", args)["n"]
        rows = self.db.all(f"SELECT {RUN_COLS} FROM agent_run r LEFT JOIN run_budget b ON b.tenant_id=r.tenant_id AND b.run_id=r.id WHERE {w} "
                           f"ORDER BY r.id DESC LIMIT %s OFFSET %s", (*args, size, page * size))
        names = self._names(tenant_id)
        return page_of([self._run(r, names) for r in rows], total, page, size)

    def conversation(self, tenant_id: str, agent: str, initiator: str, limit: int = 8) -> list[dict]:
        """A person's latest tasks for one employee, oldest first, with the task text and the answer (the chat page)."""
        rows = self.db.all(f"SELECT {RUN_COLS} FROM agent_run r LEFT JOIN run_budget b ON b.tenant_id=r.tenant_id AND b.run_id=r.id "
                           "WHERE r.tenant_id=%s AND r.agent_code=%s AND r.initiator_subject=%s AND r.parent_run_id IS NULL "
                           "ORDER BY r.id DESC LIMIT %s", (tenant_id, agent, initiator, limit))
        names = self._names(tenant_id)
        out = []
        for r in reversed(rows):
            x = self._run(r, names)
            ev = self.db.all("SELECT event_kind, detail FROM run_event WHERE tenant_id=%s AND run_id=%s AND event_kind IN ('TASK','FINAL') ORDER BY sequence_no",
                             (tenant_id, r["id"]))
            for e in ev:
                d = _json(e["detail"]) or {}
                x["task" if e["event_kind"] == "TASK" else "answer"] = d.get("text")
            out.append(x)
        return out

    # ------------------------------------------------------------------------------------------- one run
    def _row(self, tenant_id: str, run_uuid: str) -> dict:
        try:
            ru = uuid.UUID(run_uuid)
        except ValueError:
            raise NotFound("No such run", "RUN_NOT_FOUND")
        r = self.db.one(f"SELECT {RUN_COLS} FROM agent_run r LEFT JOIN run_budget b ON b.tenant_id=r.tenant_id AND b.run_id=r.id "
                        "WHERE r.tenant_id=%s AND r.run_uuid=%s", (tenant_id, ru.bytes))
        if r is None:
            raise NotFound("No such run", "RUN_NOT_FOUND")
        return r

    def events(self, tenant_id: str, run_id: int, after: int = 0) -> list[dict]:
        rows = self.db.all("SELECT sequence_no, event_kind, title, detail, occurred_at FROM run_event WHERE tenant_id=%s AND run_id=%s AND sequence_no>%s "
                           "ORDER BY sequence_no", (tenant_id, run_id, after))
        return [{"seq": e["sequence_no"], "kind": e["event_kind"], "title": e["title"], "detail": _json(e["detail"]) or {},
                 "at": iso(e["occurred_at"])} for e in rows]

    def children(self, tenant_id: str, run_id: int) -> list[dict]:
        rows = self.db.all(f"SELECT {RUN_COLS} FROM agent_run r LEFT JOIN run_budget b ON b.tenant_id=r.tenant_id AND b.run_id=r.id "
                           "WHERE r.tenant_id=%s AND r.parent_run_id=%s ORDER BY r.id", (tenant_id, run_id))
        names = self._names(tenant_id)
        return [self._run(r, names) for r in rows]

    def live(self, tenant_id: str, run_uuid: str, after: int = 0) -> dict:
        """What the live view polls: the run's status and the timeline entries after `after`."""
        r = self._row(tenant_id, run_uuid)
        out = self._run(r, self._names(tenant_id))
        out["events"] = self.events(tenant_id, r["id"], after)
        out["children"] = self.children(tenant_id, r["id"])
        return out

    def run(self, tenant_id: str, run_uuid: str) -> dict:
        r = self._row(tenant_id, run_uuid)
        out = self._run(r, self._names(tenant_id))
        rid = r["id"]
        out["events"] = self.events(tenant_id, rid)
        out["children"] = self.children(tenant_id, rid)
        v = self.registry.profile_by_version(tenant_id, r["agent_version_ref"])
        out["agentVersion"] = v["version"] if v else None
        out["modelCalls"] = [{"llmRequestId": m["llm_request_id"], "model": m["model"], "status": m["status"], "stopReason": m["stop_reason"],
                              "inputTokens": m["input_tokens"], "outputTokens": m["output_tokens"], "latencyMs": m["latency_ms"],
                              "httpStatus": m["http_status"], "errorCode": m["error_code"], "startedAt": iso(m["started_at"])}
                             for m in self.db.all("SELECT m.* FROM model_call m JOIN node_execution n ON n.tenant_id=m.tenant_id AND n.id=m.execution_id "
                                                  "WHERE m.tenant_id=%s AND n.run_id=%s ORDER BY m.id", (tenant_id, rid))]
        out["toolCalls"] = [{"server": t["mcp_server"], "tool": t["tool_name"], "status": t["status"], "isError": bool(t["is_error"]),
                             "proposalId": _u(t["proposal_uuid"]), "latencyMs": t["latency_ms"], "startedAt": iso(t["started_at"])}
                            for t in self.db.all("SELECT t.* FROM tool_call t JOIN node_execution n ON n.tenant_id=t.tenant_id AND n.id=t.execution_id "
                                                 "WHERE t.tenant_id=%s AND n.run_id=%s ORDER BY t.id", (tenant_id, rid))]
        out["approvalWaits"] = [{"proposalId": _u(w["proposal_uuid"]), "approvalId": _u(w["approval_uuid"]), "status": w["status"],
                                 "decision": w["decision"], "decidedBy": w["decided_by"], "decidedAt": iso(w["decided_at"]), "resultRef": w["result_ref"],
                                 "expiresAt": iso(w["expires_at"]), "note": w["note"]}
                                for w in self.db.all("SELECT w.* FROM approval_wait w JOIN node_execution n ON n.tenant_id=w.tenant_id AND n.id=w.execution_id "
                                                     "WHERE w.tenant_id=%s AND n.run_id=%s ORDER BY w.id", (tenant_id, rid))]
        out["history"] = [{"status": h["status"], "at": iso(h["occurred_at"]), "by": h["created_by"]}
                          for h in self.db.all("SELECT status, occurred_at, created_by FROM run_history WHERE tenant_id=%s AND run_id=%s ORDER BY id",
                                               (tenant_id, rid))]
        out["nodes"] = [{"node": n["node_code"], "status": n["status"], "seq": n["sequence_no"], "startedAt": iso(n["started_at"]),
                         "endedAt": iso(n["ended_at"])}
                        for n in self.db.all("SELECT e.sequence_no, e.status, e.started_at, e.ended_at, w.node_code FROM node_execution e JOIN workflow_node w "
                                             "ON w.tenant_id=e.tenant_id AND w.id=e.node_id WHERE e.tenant_id=%s AND e.run_id=%s ORDER BY e.sequence_no",
                                             (tenant_id, rid))]
        cp = self.db.one("SELECT COUNT(*) AS n, MAX(fence_token) AS fence FROM run_checkpoint WHERE tenant_id=%s AND run_id=%s", (tenant_id, rid))
        att = self.db.one("SELECT COUNT(*) AS n FROM run_attempt WHERE tenant_id=%s AND run_id=%s", (tenant_id, rid))
        out["checkpoints"] = cp["n"]
        out["attempts"] = att["n"]
        out["fenceToken"] = cp["fence"]
        return out

    # ------------------------------------------------------------------------------------------- overview
    def overview(self, tenant_id: str) -> dict:
        since = now_utc() - timedelta(hours=24)
        names = self._names(tenant_id)
        per = {r["agent_code"]: r for r in self.db.all(
            "SELECT agent_code, COUNT(*) AS runs, SUM(status='COMPLETED') AS completed, SUM(status IN ('FAILED','TIMED_OUT')) AS failed, "
            "SUM(status='RUNNING' OR status='QUEUED') AS working, SUM(status IN ('WAITING_APPROVAL','WAITING_COLLEAGUE')) AS waiting, "
            "SUM(input_tokens) AS tin, SUM(output_tokens) AS tout FROM agent_run WHERE tenant_id=%s AND started_at>=%s GROUP BY agent_code",
            (tenant_id, since))}
        agents = []
        for p in self.registry.profiles(tenant_id):
            x = per.get(p.code, {})
            agents.append({**p.card(), "runs24h": int(x.get("runs") or 0), "completed24h": int(x.get("completed") or 0),
                           "failed24h": int(x.get("failed") or 0), "working": int(x.get("working") or 0), "waiting": int(x.get("waiting") or 0),
                           "tokens24h": int(x.get("tin") or 0) + int(x.get("tout") or 0)})
        waiting = []
        for w in self.db.all("SELECT r.run_uuid, r.agent_code, r.task_title, e.detail FROM agent_run r JOIN run_event e ON e.tenant_id=r.tenant_id "
                             "AND e.run_id=r.id AND e.event_kind='WAITING' WHERE r.tenant_id=%s AND r.status='WAITING_APPROVAL' "
                             "AND e.sequence_no=(SELECT MAX(sequence_no) FROM run_event x WHERE x.tenant_id=r.tenant_id AND x.run_id=r.id "
                             "AND x.event_kind='WAITING') ORDER BY r.id DESC LIMIT 10", (tenant_id,)):
            d = _json(w["detail"]) or {}
            waiting.append({"runId": _u(w["run_uuid"]), "agent": names.get(w["agent_code"]), "taskTitle": w["task_title"],
                            "summary": d.get("summary"), "inboxUrl": d.get("inboxUrl"), "expiresAt": d.get("expiresAt")})
        status = {r["status"]: r["n"] for r in self.db.all("SELECT status, COUNT(*) AS n FROM agent_run WHERE tenant_id=%s AND started_at>=%s "
                                                            "GROUP BY status", (tenant_id, since))}
        return {"agents": agents, "waitingForApproval": waiting, "statuses24h": status,
                "recent": self.runs(tenant_id, page=0, size=8)["content"], "active": self.runs(tenant_id, status="ACTIVE", size=20)["content"]}


__all__ = ["Queries", "FINAL", "WAITING", "STATUSES"]
