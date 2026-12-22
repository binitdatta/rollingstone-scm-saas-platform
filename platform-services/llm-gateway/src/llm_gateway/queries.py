"""Read models of the REST API and the UI, over both databases. Pages have the Java services' shape: {content, page, size,
totalElements, totalPages}. Every query is scoped to one tenant."""
from __future__ import annotations

import json
import uuid
from datetime import timedelta
from decimal import Decimal
from typing import Any

from .budgets import PERIODS, period_bounds, scope_code
from .catalog import DEFAULT_POLICY
from .config import PLATFORM_TENANT, Settings
from .db import Database
from .models import MODELS
from .outbox import iso, now_utc

STATUSES = ["RECEIVED", "IN_PROGRESS", "COMPLETED", "REFUSAL", "REFUSED_BUDGET", "PROVIDER_ERROR", "CLIENT_CANCELLED"]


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


def _usd(v: Any) -> str | None:
    if v is None:
        return None
    return str(Decimal(v).quantize(Decimal("0.000001")))


def _json(v: Any) -> Any:
    if v is None:
        return None
    return json.loads(v) if isinstance(v, (str, bytes)) else v


def page(rows: list[dict], total: int, page_no: int, size: int) -> dict:
    return {"content": rows, "page": page_no, "size": size, "totalElements": total, "totalPages": (total + size - 1) // size if size else 0}


def _pct(used: Decimal, limit: Decimal) -> float:
    return round(float(used * 100 / limit), 1) if limit > 0 else (100.0 if used > 0 else 0.0)


class Queries:
    def __init__(self, gw: Database, cost: Database, settings: Settings):
        self.gw, self.cost, self.s = gw, cost, settings

    # ------------------------------------------------------------------------------------------------ tenants
    def tenants(self) -> list[dict]:
        return [self._tenant(r) for r in self.gw.all("SELECT tenant_id, tenant_code, status, source_version, synchronized_at FROM tenant_registry "
                                                     "ORDER BY tenant_code")]

    def tenant(self, tenant_id: str) -> dict | None:
        r = self.gw.one("SELECT tenant_id, tenant_code, status, source_version, synchronized_at FROM tenant_registry WHERE tenant_id=%s", (tenant_id,))
        return self._tenant(r) if r else None

    @staticmethod
    def _tenant(r: dict) -> dict:
        return {"tenantId": r["tenant_id"], "tenantCode": r["tenant_code"], "status": r["status"], "sourceVersion": r["source_version"],
                "synchronizedAt": iso(r["synchronized_at"]), "platform": r["tenant_id"] == PLATFORM_TENANT}

    # ------------------------------------------------------------------------------------------------ routing
    def default_model(self, tenant_id: str) -> str:
        r = self.gw.one("SELECT selection_rule FROM routing_policy WHERE tenant_id=%s AND policy_code=%s AND lifecycle_status='ACTIVE' "
                        "ORDER BY version DESC LIMIT 1", (tenant_id, DEFAULT_POLICY))
        return _json(r["selection_rule"]).get("model") if r else self.s.default_model

    def agent_models(self, tenant_id: str) -> dict[str, dict]:
        rows = self.gw.all("SELECT agent_client_id, policy_code, version, selection_rule, change_reason, updated_by, updated_at FROM routing_policy "
                           "WHERE tenant_id=%s AND agent_client_id IS NOT NULL AND lifecycle_status='ACTIVE'", (tenant_id,))
        return {r["agent_client_id"]: {"model": _json(r["selection_rule"]).get("model"), "policyCode": r["policy_code"], "version": r["version"],
                                       "reason": r["change_reason"], "by": r["updated_by"], "at": iso(r["updated_at"])} for r in rows}

    def policies(self, tenant_id: str, agent: str | None = None) -> list[dict]:
        sql = ("SELECT id, policy_code, version, selection_rule, agent_client_id, change_reason, lifecycle_status, created_by, created_at, updated_by, "
               "updated_at FROM routing_policy WHERE tenant_id=%s")
        args: list = [tenant_id]
        if agent:
            sql += " AND agent_client_id=%s"
            args.append(agent)
        rows = self.gw.all(sql + " ORDER BY agent_client_id IS NOT NULL, policy_code, version DESC", args)
        return [{"policyCode": r["policy_code"], "version": r["version"], "model": _json(r["selection_rule"]).get("model"),
                 "agentClientId": r["agent_client_id"], "reason": r["change_reason"], "status": r["lifecycle_status"], "createdBy": r["created_by"],
                 "createdAt": iso(r["created_at"]), "updatedBy": r["updated_by"], "updatedAt": iso(r["updated_at"])} for r in rows]

    # ------------------------------------------------------------------------------------------------ budgets
    def _periods(self, tenant_id: str) -> dict[tuple[str, str], dict]:
        """(scope code, DAY|MONTH) -> the current period's figures, without creating periods (a scope with no call yet shows 0)."""
        at = now_utc()
        out: dict[tuple[str, str], dict] = {}
        pols = self.cost.all("SELECT s.scope_code, s.scope_type, s.scope_ref, p.id, p.period_type, p.version, p.limit_amount, p.hard_limit, p.change_reason, "
                             "p.updated_by, p.updated_at FROM budget_policy p JOIN billing_scope s ON s.tenant_id=p.tenant_id AND s.id=p.scope_id "
                             "WHERE p.tenant_id=%s AND p.lifecycle_status='ACTIVE'", (tenant_id,))
        for p in pols:
            start, end = period_bounds(p["period_type"], at)
            per = self.cost.one("SELECT bp.id, bp.reserved_amount, bp.committed_amount, bp.limit_amount FROM budget_period bp JOIN budget_policy x "
                                "ON x.tenant_id=bp.tenant_id AND x.id=bp.policy_id JOIN billing_scope s ON s.tenant_id=x.tenant_id AND s.id=x.scope_id "
                                "WHERE bp.tenant_id=%s AND s.scope_code=%s AND x.period_type=%s AND bp.starts_at=%s",
                                (tenant_id, p["scope_code"], p["period_type"], start))
            extra = Decimal(0)
            overrides = []
            if per:
                for o in self.cost.all("SELECT id, approver, extra_amount, expires_at, reason, created_at FROM budget_override WHERE tenant_id=%s AND period_id=%s "
                                       "ORDER BY id DESC", (tenant_id, per["id"])):
                    active = o["expires_at"] > at
                    if active:
                        extra += Decimal(o["extra_amount"])
                    overrides.append({"id": o["id"], "approver": o["approver"], "extra": _usd(o["extra_amount"]), "expiresAt": iso(o["expires_at"]),
                                      "reason": o["reason"], "active": active, "createdAt": iso(o["created_at"])})
            limit = Decimal(p["limit_amount"])
            reserved = Decimal(per["reserved_amount"]) if per else Decimal(0)
            committed = Decimal(per["committed_amount"]) if per else Decimal(0)
            eff = limit + extra
            out[(p["scope_code"], p["period_type"])] = {
                "scope": p["scope_code"], "scopeType": p["scope_type"], "ref": p["scope_ref"], "period": p["period_type"],
                "periodStart": iso(start), "periodEnd": iso(end), "policyVersion": p["version"], "limit": _usd(limit), "extra": _usd(extra),
                "effectiveLimit": _usd(eff), "reserved": _usd(reserved), "committed": _usd(committed),
                "remaining": _usd(max(eff - reserved - committed, Decimal(0))), "usedPct": _pct(committed + reserved, eff),
                "spentPct": _pct(committed, eff), "hardLimit": bool(p["hard_limit"]), "reason": p["change_reason"], "changedBy": p["updated_by"],
                "changedAt": iso(p["updated_at"]), "overrides": overrides}
        return out

    def budgets(self, tenant_id: str) -> dict:
        t = self.tenant(tenant_id)
        periods = self._periods(tenant_id)
        tcode = scope_code("TENANT", t["tenantCode"])
        agents: dict[str, dict] = {}
        for (code, kind), v in periods.items():
            if v["scopeType"] == "AGENT":
                agents.setdefault(v["ref"], {"agentClientId": v["ref"]})[kind.lower()] = v
        alerts = self.cost.all("SELECT a.id, a.observed_amount, a.created_at, t.threshold_pct, t.action_code, p.period_type, s.scope_code, bp.starts_at "
                               "FROM budget_alert a JOIN budget_threshold t ON t.tenant_id=a.tenant_id AND t.id=a.threshold_id "
                               "JOIN budget_period bp ON bp.tenant_id=a.tenant_id AND bp.id=a.period_id "
                               "JOIN budget_policy p ON p.tenant_id=bp.tenant_id AND p.id=bp.policy_id "
                               "JOIN billing_scope s ON s.tenant_id=p.tenant_id AND s.id=p.scope_id WHERE a.tenant_id=%s ORDER BY a.id DESC LIMIT 50",
                               (tenant_id,))
        return {"tenant": {"scope": tcode, "day": periods.get((tcode, "DAY")), "month": periods.get((tcode, "MONTH"))},
                "agents": sorted(agents.values(), key=lambda a: a["agentClientId"]),
                "alerts": [{"id": a["id"], "scope": a["scope_code"], "period": a["period_type"], "periodStart": iso(a["starts_at"]),
                            "thresholdPct": float(a["threshold_pct"]), "action": a["action_code"], "observed": _usd(a["observed_amount"]),
                            "raisedAt": iso(a["created_at"])} for a in alerts],
                "defaults": {"agentDay": str(self.s.budgets.agent_day), "agentMonth": str(self.s.budgets.agent_month),
                             "tenantDay": str(self.s.budgets.tenant_day), "tenantMonth": str(self.s.budgets.tenant_month),
                             "alertPct": str(self.s.budgets.alert_pct)}}

    # ------------------------------------------------------------------------------------------------ agents
    def agents(self, tenant_id: str) -> list[dict]:
        day_start, _ = period_bounds("DAY", now_utc())
        stats = {r["agent_client_id"]: r for r in self.gw.all(
            "SELECT agent_client_id, COUNT(*) AS calls, SUM(requested_at>=%s) AS calls_today, MAX(requested_at) AS last_call, "
            "SUM(status='REFUSED_BUDGET') AS refused FROM model_request WHERE tenant_id=%s GROUP BY agent_client_id", (day_start, tenant_id))}
        models = self.agent_models(tenant_id)
        periods = self._periods(tenant_id)
        names = set(stats) | set(models) | {v["ref"] for v in periods.values() if v["scopeType"] == "AGENT"}
        default = self.default_model(tenant_id)
        out = []
        for a in sorted(names):
            s = stats.get(a) or {}
            own = models.get(a)
            code = scope_code("AGENT", a)
            out.append({"agentClientId": a, "model": own["model"] if own else default, "modelSource": "agent policy" if own else "tenant default",
                        "policy": own, "calls": int(s.get("calls") or 0), "callsToday": int(s.get("calls_today") or 0),
                        "refusedForBudget": int(s.get("refused") or 0), "lastCall": iso(s.get("last_call")),
                        "day": periods.get((code, "DAY")), "month": periods.get((code, "MONTH"))})
        return out

    def agent(self, tenant_id: str, agent: str) -> dict:
        found = [a for a in self.agents(tenant_id) if a["agentClientId"] == agent]
        if not found:
            raise NotFound("AGENT_NOT_FOUND", f"No agent {agent} has called the gateway or been configured in this tenant")
        a = found[0]
        a["routingHistory"] = self.policies(tenant_id, agent)
        a["budgetHistory"] = [{"period": r["period_type"], "version": r["version"], "limit": _usd(r["limit_amount"]), "status": r["lifecycle_status"],
                               "reason": r["change_reason"], "by": r["created_by"], "at": iso(r["created_at"])}
                              for r in self.cost.all("SELECT p.period_type, p.version, p.limit_amount, p.lifecycle_status, p.change_reason, p.created_by, "
                                                     "p.created_at FROM budget_policy p JOIN billing_scope s ON s.tenant_id=p.tenant_id AND s.id=p.scope_id "
                                                     "WHERE p.tenant_id=%s AND s.scope_code=%s ORDER BY p.period_type, p.version DESC",
                                                     (tenant_id, scope_code("AGENT", agent)))]
        a["recent"] = self.requests(tenant_id, agent=agent, size=10)["content"]
        return a

    # ------------------------------------------------------------------------------------------------ requests
    def requests(self, tenant_id: str, agent: str | None = None, status: str | None = None, model: str | None = None, page_no: int = 0,
                 size: int = 25) -> dict:
        where, args = ["tenant_id=%s"], [tenant_id]
        if agent:
            where.append("agent_client_id=%s")
            args.append(agent)
        if status:
            where.append("status=%s")
            args.append(status)
        if model:
            where.append("routed_model=%s")
            args.append(model)
        w = " AND ".join(where)
        total = self.gw.one(f"SELECT COUNT(*) AS n FROM model_request WHERE {w}", args)["n"]
        rows = self.gw.all(f"SELECT * FROM model_request WHERE {w} ORDER BY requested_at DESC, id DESC LIMIT %s OFFSET %s", args + [size, page_no * size])
        return page([self._request(r) for r in rows], total, page_no, size)

    @staticmethod
    def _request(r: dict) -> dict:
        return {"requestId": _u(r["request_uuid"]), "agentRunId": _u(r["agent_run_uuid"]), "agentClientId": r["agent_client_id"],
                "agentVersion": r["agent_version_ref"], "status": r["status"], "requestedModel": r["requested_model"], "routedModel": r["routed_model"],
                "servedModel": r["served_model"], "provider": r["provider_code"], "stream": bool(r["stream_mode"]), "maxTokens": r["max_tokens"],
                "reservedUsd": _usd(r["estimated_cost"]), "costUsd": _usd(r["actual_cost"]), "stopReason": r["stop_reason"],
                "errorCode": r["error_code"], "httpStatus": r["http_status"], "requestedAt": iso(r["requested_at"]), "completedAt": iso(r["completed_at"]),
                "latencyMs": r["latency_ms"], "correlationId": r["correlation_id"], "inputHash": bytes(r["input_hash"]).hex()}

    def request(self, tenant_id: str, request_id: str) -> dict:
        u = _uuid(request_id)
        r = self.gw.one("SELECT * FROM model_request WHERE tenant_id=%s AND request_uuid=%s", (tenant_id, u.bytes)) if u else None
        if r is None:
            raise NotFound("REQUEST_NOT_FOUND", f"No model request {request_id} in this tenant")
        out = self._request(r)
        out["routing"] = [{"decisionNo": d["decision_no"], "model": d["selected_model"], "policyVersion": d["policy_version"], "reason": d["reason"],
                           "deployment": d["deployment_code"], "at": iso(d["created_at"])}
                          for d in self.gw.all("SELECT rd.*, d.deployment_code FROM routing_decision rd JOIN model_deployment d ON d.tenant_id=rd.tenant_id "
                                               "AND d.id=rd.deployment_id WHERE rd.tenant_id=%s AND rd.request_id=%s ORDER BY rd.decision_no", (tenant_id, r["id"]))]
        p = self.gw.one("SELECT policy_code, version FROM routing_policy WHERE tenant_id=%s AND id=%s", (tenant_id, r["policy_id"]))
        out["policy"] = {"code": p["policy_code"], "version": p["version"]} if p else None
        attempts = []
        for a in self.gw.all("SELECT * FROM model_attempt WHERE tenant_id=%s AND request_id=%s ORDER BY attempt_no", (tenant_id, r["id"])):
            usage = [{"iteration": u["iteration_no"], "type": u["iteration_type"], "model": u["model_code"], "promptTokens": u["input_tokens"],
                      "cacheReadTokens": u["cached_input_tokens"], "cacheWriteTokens": u["cache_creation_tokens"],
                      "cacheWrite1hTokens": u["cache_creation_1h_tokens"], "outputTokens": u["output_tokens"], "estimated": bool(u["estimated"]),
                      "costUsd": _usd(u["cost_amount"])}
                     for u in self.gw.all("SELECT * FROM model_usage WHERE tenant_id=%s AND attempt_id=%s ORDER BY iteration_no", (tenant_id, a["id"]))]
            resp = self.gw.one("SELECT response_hash, finish_reason, received_at FROM model_response WHERE tenant_id=%s AND attempt_id=%s", (tenant_id, a["id"]))
            errors = [{"code": e["error_code"], "type": e["error_type"], "httpStatus": e["http_status"], "retryable": bool(e["retryable"]),
                       "message": e["message"]} for e in self.gw.all("SELECT * FROM model_error WHERE tenant_id=%s AND attempt_id=%s", (tenant_id, a["id"]))]
            attempts.append({"attemptNo": a["attempt_no"], "status": a["status"], "providerRequestId": a["provider_request_id"],
                             "startedAt": iso(a["started_at"]), "endedAt": iso(a["ended_at"]), "latencyMs": a["latency_ms"],
                             "firstByteMs": a["first_byte_ms"], "usage": usage, "errors": errors,
                             "response": {"hash": bytes(resp["response_hash"]).hex(), "finishReason": resp["finish_reason"],
                                          "receivedAt": iso(resp["received_at"])} if resp else None})
        out["attempts"] = attempts
        out["reservations"] = [{"scope": x["scope_code"], "period": x["period_type"], "estimated": _usd(x["estimated_amount"]),
                                "settled": _usd(x["settled_amount"]), "status": x["status"], "expiresAt": iso(x["expires_at"])}
                               for x in self.cost.all("SELECT r.*, p.period_type, s.scope_code FROM budget_reservation r JOIN budget_period bp ON bp.tenant_id=r.tenant_id "
                                                      "AND bp.id=r.period_id JOIN budget_policy p ON p.tenant_id=bp.tenant_id AND p.id=bp.policy_id "
                                                      "JOIN billing_scope s ON s.tenant_id=p.tenant_id AND s.id=p.scope_id WHERE r.tenant_id=%s AND r.request_uuid=%s "
                                                      "ORDER BY r.id", (tenant_id, u.bytes))]
        out["charges"] = [{"model": c["model_code"], "iteration": c["iteration_type"], "category": c["category"], "units": c["units"],
                           "unitPriceUsdPerMTok": _usd(Decimal(c["unit_price"]) * 1_000_000 / Decimal(c["unit_size"])) if c["unit_price"] is not None else None,
                           "amount": _usd(c["amount"])}
                          for c in self.cost.all("SELECT e.model_code, e.iteration_type, uc.category, uc.units, rc.amount, pc.unit_price, pc.unit_size "
                                                 "FROM usage_event e JOIN usage_component uc ON uc.tenant_id=e.tenant_id AND uc.event_id=e.id "
                                                 "LEFT JOIN rated_charge rc ON rc.tenant_id=uc.tenant_id AND rc.component_id=uc.id "
                                                 "LEFT JOIN price_component pc ON pc.tenant_id=rc.tenant_id AND pc.id=rc.price_component_id "
                                                 "WHERE e.tenant_id=%s AND e.request_uuid=%s ORDER BY e.id, uc.id", (tenant_id, u.bytes))]
        return out

    # ------------------------------------------------------------------------------------------------ catalog
    def models(self, tenant_id: str) -> list[dict]:
        prices: dict[str, dict] = {}
        versions = {r["id"]: r["version_code"] for r in self.gw.all(
            "SELECT v.id, v.version_code FROM model_version v JOIN model_definition d ON d.tenant_id=v.tenant_id AND d.id=v.model_id "
            "JOIN model_provider p ON p.tenant_id=d.tenant_id AND p.id=d.provider_id WHERE v.tenant_id=%s AND p.provider_code='ANTHROPIC'", (tenant_id,))}
        for c in self.cost.all("SELECT pc.model_version_ref, pc.usage_category, pc.unit_price, pc.unit_size, pv.version FROM price_component pc "
                               "JOIN price_version pv ON pv.tenant_id=pc.tenant_id AND pv.id=pc.version_id WHERE pc.tenant_id=%s ORDER BY pv.version",
                               (tenant_id,)):
            code = versions.get(c["model_version_ref"])
            if code:
                prices.setdefault(code, {})[c["usage_category"]] = _usd(Decimal(c["unit_price"]) * 1_000_000 / Decimal(c["unit_size"]))
        deployments: dict[str, list] = {}
        for d in self.gw.all("SELECT d.deployment_code, d.status, v.version_code, p.provider_code, c.state, c.failure_count, c.next_probe_at, "
                             "(SELECT h.status FROM provider_health h WHERE h.tenant_id=d.tenant_id AND h.deployment_id=d.id ORDER BY h.observed_at DESC LIMIT 1) AS health, "
                             "(SELECT h.observed_at FROM provider_health h WHERE h.tenant_id=d.tenant_id AND h.deployment_id=d.id ORDER BY h.observed_at DESC LIMIT 1) AS seen "
                             "FROM model_deployment d JOIN model_version v ON v.tenant_id=d.tenant_id AND v.id=d.version_id "
                             "JOIN provider_endpoint e ON e.tenant_id=d.tenant_id AND e.id=d.endpoint_id JOIN model_provider p ON p.tenant_id=e.tenant_id AND p.id=e.provider_id "
                             "LEFT JOIN circuit_state c ON c.tenant_id=d.tenant_id AND c.deployment_id=d.id "
                             "WHERE d.tenant_id=%s ORDER BY d.deployment_code", (tenant_id,)):
            deployments.setdefault(d["version_code"], []).append(
                {"code": d["deployment_code"], "provider": d["provider_code"], "status": d["status"], "circuit": d["state"],
                 "failures": d["failure_count"], "nextProbeAt": iso(d["next_probe_at"]), "health": d["health"], "lastSeen": iso(d["seen"]),
                 "inUse": d["provider_code"] == ("ANTHROPIC" if self.s.live else "SIMULATED")})
        caps = {r["version_code"]: (r["context_limit"], r["output_limit"], _json(r["capability_schema"]))
                for r in self.gw.all("SELECT v.version_code, v.context_limit, v.output_limit, v.capability_schema FROM model_version v "
                                     "JOIN model_definition d ON d.tenant_id=v.tenant_id AND d.id=v.model_id JOIN model_provider p ON p.tenant_id=d.tenant_id "
                                     "AND p.id=d.provider_id WHERE v.tenant_id=%s AND p.provider_code='ANTHROPIC'", (tenant_id,))}
        out = []
        for code, spec in MODELS.items():
            ctx_lim, out_lim, cap = caps.get(code, (spec.context_limit, spec.output_limit, {}))
            out.append({"model": code, "name": spec.name, "deployable": spec.deployable, "contextLimit": ctx_lim, "outputLimit": out_lim,
                        "effortDefault": spec.effort_default, "refusalFallbacks": list(spec.fallbacks), "capabilities": cap,
                        "pricesUsdPerMTok": prices.get(code, {}), "deployments": deployments.get(code, [])})
        return out

    # ------------------------------------------------------------------------------------------------ dashboard
    def dashboard(self, tenant_id: str) -> dict:
        now = now_utc()
        day, _ = period_bounds("DAY", now)
        month, _ = period_bounds("MONTH", now)
        by_status = {r["status"]: r["n"] for r in self.gw.all("SELECT status, COUNT(*) AS n FROM model_request WHERE tenant_id=%s AND requested_at>=%s "
                                                              "GROUP BY status", (tenant_id, day))}
        by_model = [{"model": r["m"], "calls": r["n"], "costUsd": _usd(r["c"] or 0)} for r in self.gw.all(
            "SELECT COALESCE(served_model, routed_model) AS m, COUNT(*) AS n, SUM(actual_cost) AS c FROM model_request WHERE tenant_id=%s "
            "AND requested_at>=%s GROUP BY m ORDER BY c DESC", (tenant_id, month))]
        tok = self.gw.one("SELECT COALESCE(SUM(u.input_tokens),0) AS i, COALESCE(SUM(u.output_tokens),0) AS o, COALESCE(SUM(u.cached_input_tokens),0) AS r "
                          "FROM model_usage u JOIN model_attempt a ON a.tenant_id=u.tenant_id AND a.id=u.attempt_id JOIN model_request q ON q.tenant_id=a.tenant_id "
                          "AND q.id=a.request_id WHERE q.tenant_id=%s AND q.requested_at>=%s", (tenant_id, day))
        hours = [{"hour": iso(r["bucket_start"]), "calls": r["c"], "errors": r["e"], "refused": r["rf"], "costUsd": _usd(r["cost"])}
                 for r in self.gw.all("SELECT bucket_start, SUM(request_count) AS c, SUM(error_count) AS e, SUM(refused_count) AS rf, SUM(cost_amount) AS cost "
                                      "FROM gateway_metric WHERE tenant_id=%s AND bucket_start>=%s GROUP BY bucket_start ORDER BY bucket_start",
                                      (tenant_id, now - timedelta(hours=24)))]
        b = self.budgets(tenant_id)
        return {"providerMode": self.s.provider_mode, "defaultModel": self.default_model(tenant_id), "today": by_status,
                "callsToday": sum(by_status.values()), "tokensToday": {"prompt": int(tok["i"]), "output": int(tok["o"]), "cacheRead": int(tok["r"])},
                "monthByModel": by_model, "tenantBudget": b["tenant"], "agents": self.agents(tenant_id), "alerts": b["alerts"][:5],
                "recent": self.requests(tenant_id, size=8)["content"], "hours": hours}
