"""Reads for the REST API and the pages, per worker database."""
from __future__ import annotations

import json
import uuid
from datetime import timedelta

from .config import PLATFORM_TENANT
from .engine import STATUSES, Engine
from .errors import NotFound
from .outbox import iso, now_utc



def _u(b) -> str | None:
    return str(uuid.UUID(bytes=bytes(b))) if b else None


def _j(v):
    return json.loads(v) if isinstance(v, (str, bytes)) else v


def _n(v) -> float | int | None:
    if v is None:
        return None
    return int(v) if v == int(v) else float(v)


class Queries:
    def __init__(self, engine: Engine, ui_links: dict[str, str]):
        self.engine, self.worker, self.db, self.ui = engine, engine.worker, engine.db, ui_links

    def tenants(self) -> list[dict]:
        return [self._tenant(t) for t in self.db.all("SELECT * FROM tenant_registry ORDER BY tenant_code")]

    def tenant(self, tenant_id: str) -> dict | None:
        t = self.db.one("SELECT * FROM tenant_registry WHERE tenant_id=%s", (tenant_id,))
        return self._tenant(t) if t else None

    @staticmethod
    def _tenant(t: dict) -> dict:
        return {"tenantId": t["tenant_id"], "tenantCode": t["tenant_code"], "status": t["status"], "platform": t["tenant_id"] == PLATFORM_TENANT,
                "sourceVersion": t["source_version"], "synchronizedAt": iso(t["synchronized_at"])}

    def settings(self, tenant_id: str) -> dict:
        o = self.engine.objective(tenant_id)
        used = self.db.one("SELECT COUNT(*) AS n FROM analysis_run WHERE tenant_id=%s AND started_at>%s AND run_ref IS NOT NULL",
                           (tenant_id, now_utc() - timedelta(hours=24)))["n"]
        return {"worker": self.worker.code, "name": self.worker.name, "title": self.worker.title, "automatic": bool(o["automatic"]),
                "intervalMinutes": o["interval_minutes"], "dailyTaskLimit": o["daily_task_limit"], "tasksLast24Hours": used, "minUnits": _n(o["min_units"]), "icon": self.worker.texts["icon"],
                "watchFrom": iso(o["watch_from"]), "nextLookAt": iso(o["next_look_at"]), "lastLookAt": iso(o["last_look_at"]),
                "lastLookOk": None if o["last_look_ok"] is None else bool(o["last_look_ok"]), "lastLookNote": o["last_look_note"], "version": o["row_version"],
                "updatedBy": o["updated_by"], "updatedAt": iso(o["updated_at"])}

    def _row(self, c: dict) -> dict:
        return {"caseId": _u(c["case_uuid"]), "type": c["subject_type"], "typeName": self.worker.types.get(c["subject_type"], c["subject_type"]), "title": c["title"],
                "status": c["case_status"], "units": _n(c["units"]), "uom": c["uom"], "facility": c["facility_code"], "item": c["item_code"],
                "location": c["location_code"], "source": c["source_number"], "round": (_j(c.get("facts")) or {}).get("round"), "sourceId": c["subject_ref"], "waitingFor": c["waiting_for"], "attempts": c["attempts"],
                "openedAt": iso(c["opened_at"]), "closedAt": iso(c["closed_at"]), "nextCheckAt": iso(c["next_check_at"]), "resolution": c.get("resolution_code"),
                "resolutionName": self.worker.resolutions.get(c.get("resolution_code") or ""), "advice": c.get("advice"),
                "adviceName": self.worker.advice_labels.get(c.get("advice") or "")}

    _SELECT = ("SELECT c.*, x.resolution_code, (SELECT r.recommendation_type FROM recommendation r WHERE r.tenant_id=c.tenant_id AND r.case_id=c.id "
               "ORDER BY r.id DESC LIMIT 1) AS advice FROM agent_case c LEFT JOIN case_resolution x ON x.tenant_id=c.tenant_id AND x.case_id=c.id ")

    def cases(self, tenant_id: str, status: str | None = None, kind: str | None = None, q: str | None = None, page: int = 0, size: int = 25) -> dict:
        """The largest open cases first, then the closed ones, the latest first."""
        where, args = ["c.tenant_id=%s"], [tenant_id]
        if status == "ALL_OPEN":
            where.append("c.case_status<>'CLOSED'")
        elif status:
            where.append("c.case_status=%s")
            args.append(status)
        if kind:
            where.append("c.subject_type=%s")
            args.append(kind)
        if q:
            like = "%" + q.strip().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%"
            where.append("(c.title LIKE %s OR c.source_number LIKE %s OR c.facility_code LIKE %s)")
            args += [like] * 3
        w = " AND ".join(where)
        total = self.db.one(f"SELECT COUNT(*) AS n FROM agent_case c WHERE {w}", args)["n"]
        rows = self.db.all(f"{self._SELECT} WHERE {w} ORDER BY c.case_status='CLOSED', c.closed_at DESC, c.units DESC, c.id LIMIT %s OFFSET %s", (*args, size, page * size))
        return {"content": [self._row(c) for c in rows], "page": page, "size": size, "totalElements": total, "totalPages": (total + size - 1) // size}

    def overview(self, tenant_id: str) -> dict:
        n = {s: 0 for s in STATUSES}
        for r in self.db.all("SELECT case_status, COUNT(*) AS n FROM agent_case WHERE tenant_id=%s GROUP BY case_status", (tenant_id,)):
            n[r["case_status"]] = r["n"]
        res = [{"code": r["resolution_code"], "name": self.worker.resolutions.get(r["resolution_code"], r["resolution_code"]), "cases": r["n"]} for r in self.db.all(
            "SELECT resolution_code, COUNT(*) AS n FROM case_resolution WHERE tenant_id=%s GROUP BY resolution_code ORDER BY n DESC", (tenant_id,))]
        t = self.db.one("SELECT COUNT(*) AS runs, COALESCE(SUM(input_tokens),0) AS tin, COALESCE(SUM(output_tokens),0) AS tout FROM analysis_run "
                        "WHERE tenant_id=%s AND run_ref IS NOT NULL", (tenant_id,))
        advice = self.db.one("SELECT COUNT(*) AS made, COALESCE(SUM(p.decision='EXECUTED'),0) AS followed, COALESCE(SUM(p.decision='REJECTED'),0) AS rejected "
                             "FROM action_proposal p WHERE p.tenant_id=%s", (tenant_id,))
        return {"counts": n, "open": sum(v for k, v in n.items() if k != "CLOSED"), "results": res,
                "ai": {"tasks": t["runs"], "inputTokens": int(t["tin"]), "outputTokens": int(t["tout"])},
                "advice": {"made": advice["made"], "followed": int(advice["followed"]), "rejected": int(advice["rejected"])},
                "largest": self.cases(tenant_id, "ALL_OPEN", size=8)["content"], "closed": self.cases(tenant_id, "CLOSED", size=5)["content"],
                "settings": self.settings(tenant_id)}

    def case(self, tenant_id: str, case_id: str) -> dict:
        try:
            u = uuid.UUID(case_id)
        except ValueError:
            raise NotFound("No such case", "CASE_NOT_FOUND")
        c = self.db.one(self._SELECT + "WHERE c.tenant_id=%s AND c.case_uuid=%s", (tenant_id, u.bytes))
        if c is None:
            raise NotFound("No such case", "CASE_NOT_FOUND")
        key = (tenant_id, c["id"])
        out = self._row(c)
        c["facts"] = {k: v for k, v in _j(c["facts"]).items() if not k.startswith("_")}
        first = self.db.one("SELECT content, observed_at FROM case_observation WHERE tenant_id=%s AND case_id=%s ORDER BY id LIMIT 1", key)
        out["found"] = {"facts": _j(first["content"]), "at": iso(first["observed_at"])} if first else None
        out["facts"] = c["facts"]
        out["links"] = self.worker.links(self.ui, c)
        out["alsoSeen"] = self.db.one("SELECT COUNT(*) AS n FROM case_observation WHERE tenant_id=%s AND case_id=%s", key)["n"] - 1
        out["attemptList"] = []
        for a in self.db.all("SELECT * FROM analysis_run WHERE tenant_id=%s AND case_id=%s ORDER BY attempt DESC", key):
            run = _u(a["run_ref"])
            x = {"attempt": a["attempt"], "runId": run, "status": a["run_status"], "askedBy": a["asked_by"], "task": a["task"], "answer": a["answer"],
                 "errorCode": a["error_code"], "errorMessage": a["error_message"], "inputTokens": a["input_tokens"], "outputTokens": a["output_tokens"],
                 "startedAt": iso(a["started_at"]), "completedAt": iso(a["completed_at"]),
                 "runUrl": f"{self.ui.get('agent-runtime', '')}/ui/runs/{run}" if run else None, "auditUrl": f"{self.ui.get('ai-audit', '')}/ui/runs/{run}" if run else None}
            x["evidence"] = [{"tool": e["object_ref"], "question": _j(e["question"]), "answer": e["answer"], "isError": bool(e["is_error"]), "at": iso(e["seen_at"]),
                              "contentHash": bytes(e["content_hash"]).hex()}
                             for e in self.db.all("SELECT * FROM case_evidence WHERE tenant_id=%s AND analysis_id=%s ORDER BY sequence_no", (tenant_id, a["id"]))]
            x["proposals"] = [{"type": p["recommendation_type"], "typeName": self.worker.advice_labels.get(p["recommendation_type"]), "summary": p["summary"],
                               "rationale": p["rationale"], "proposalId": _u(p["action_uuid"]), "approvalId": _u(p["approval_uuid"]), "inboxUrl": p["inbox_url"],
                               "expiresAt": iso(p["expires_at"]), "decision": p["decision"], "decidedBy": p["decided_by"], "decidedAt": iso(p["decided_at"]),
                               "note": p["decision_note"], "resultRef": p["result_ref"], "resultUrl": self.worker.result_url(self.ui, p["result_ref"])}
                              for p in self.db.all("SELECT p.*, r.recommendation_type, r.summary, r.rationale FROM recommendation r JOIN action_proposal p "
                                                   "ON p.tenant_id=r.tenant_id AND p.recommendation_id=r.id WHERE r.tenant_id=%s AND r.analysis_id=%s ORDER BY r.id",
                                                   (tenant_id, a["id"]))]
            out["attemptList"].append(x)
        out["history"] = [{"from": h["previous_state"] or None, "to": h["new_state"] or None, "at": iso(h["changed_at"]), "by": h["actor_subject"], "note": h["note"]}
                          for h in self.db.all("SELECT * FROM case_history WHERE tenant_id=%s AND case_id=%s ORDER BY id", key)]
        r = self.db.one("SELECT * FROM case_resolution WHERE tenant_id=%s AND case_id=%s", key)
        out["result"] = {"code": r["resolution_code"], "name": self.worker.resolutions.get(r["resolution_code"]), "text": r["note"], "reference": r["resolution_ref"] or None,
                         "by": r["resolved_by"], "at": iso(r["resolved_at"])} if r else None
        return out


__all__ = ["Queries"]
