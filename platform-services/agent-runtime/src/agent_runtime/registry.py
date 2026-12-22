"""The AI employees as the runtime uses them (scm_ai_agent_registry_db): profiles, and what governors change.

A profile is an employee's active version: instructions, tools, colleagues, effort, limits, identity. Governors
(ai-governance-admin, tenant-admin, platform-admin) can
  pause / resume   lifecycle INACTIVE / ACTIVE: a paused employee takes no new task and is not asked by colleagues;
                   runs already going finish (a person may cancel them).
  change           instructions, effort, steps, run time, parallel runs: a new agent_version (reviewed by the governor,
                   with the reason), deployed at once; runs already going keep the version they started with.
  check identity   gets the employee a token and says whether Keycloak gives it what the gateways need (agent_health).
Every change writes business_audit and an outbox event (CONFIGURATION in the audit trail).
"""
from __future__ import annotations

import json
from dataclasses import dataclass, field
from datetime import datetime

from .catalog import PROPOSALS, TOOL_SERVER, _deploy, _grants, config_hash, employee
from .db import Database
from .errors import ApiError, NotFound
from .outbox import add_event, iso, now_utc

EFFORTS = ("low", "medium", "high", "xhigh", "max")


@dataclass
class Profile:
    tenant_id: str
    tenant_code: str
    agent_id: int
    code: str
    display_name: str
    purpose: str
    risk_tier: str
    active: bool
    row_version: int
    version_id: int
    version: int
    configuration: dict
    identity_id: int
    client_id: str
    secret_env: str
    deployment_id: int
    max_steps: int
    max_runtime_seconds: int
    max_parallel_runs: int
    health: str | None = None
    health_at: datetime | None = None
    extra: dict = field(default_factory=dict)

    @property
    def name(self) -> str:
        return self.display_name.split(" (", 1)[0]

    @property
    def title(self) -> str:
        return self.display_name.split(" (", 1)[1].rstrip(")") if " (" in self.display_name else self.display_name

    @property
    def instructions(self) -> str:
        return self.configuration.get("instructions", "")

    @property
    def tools(self) -> list[dict]:
        return list(self.configuration.get("tools") or [])

    @property
    def tool_names(self) -> list[str]:
        return [t["name"] for t in self.tools]

    @property
    def servers(self) -> list[str]:
        return sorted({t["server"] for t in self.tools})

    @property
    def colleagues(self) -> list[str]:
        return list(self.configuration.get("colleagues") or [])

    @property
    def works_for(self) -> set[str]:
        return set(self.configuration.get("worksFor") or [])

    @property
    def effort(self) -> str:
        return self.configuration.get("effort") or "medium"

    @property
    def max_tokens(self) -> int:
        return int(self.configuration.get("maxTokens") or 8000)

    def card(self) -> dict:
        """What the API and the UI show of an employee."""
        return {"code": self.code, "name": self.name, "title": self.title, "purpose": self.purpose, "riskTier": self.risk_tier,
                "status": "ACTIVE" if self.active else "PAUSED", "rowVersion": self.row_version, "version": self.version,
                "clientId": self.client_id, "tools": [dict(t, proposal=t["name"] in PROPOSALS) for t in self.tools],
                "colleagues": self.colleagues, "worksFor": sorted(self.works_for), "effort": self.effort, "maxTokens": self.max_tokens,
                "limits": {"maxSteps": self.max_steps, "maxRuntimeSeconds": self.max_runtime_seconds,
                           "maxParallelRuns": self.max_parallel_runs},
                "health": self.health, "healthCheckedAt": iso(self.health_at), "instructions": self.instructions}


SELECT = """SELECT d.tenant_id, t.tenant_code, d.id AS agent_id, d.agent_code, d.display_name, d.purpose, d.risk_tier, d.lifecycle_status,
       d.row_version, v.id AS version_id, v.version, v.configuration, ib.id AS identity_id, ib.client_id, dep.id AS deployment_id,
       (SELECT c.secret_ref FROM identity_credential_ref c WHERE c.tenant_id=ib.tenant_id AND c.identity_id=ib.id ORDER BY c.id DESC LIMIT 1) AS secret_ref,
       l.max_steps, l.max_runtime_seconds, l.max_parallel_runs,
       (SELECT h.health_code FROM agent_health h WHERE h.tenant_id=dep.tenant_id AND h.deployment_id=dep.id ORDER BY h.id DESC LIMIT 1) AS health,
       (SELECT h.observed_at FROM agent_health h WHERE h.tenant_id=dep.tenant_id AND h.deployment_id=dep.id ORDER BY h.id DESC LIMIT 1) AS health_at
FROM agent_definition d
JOIN tenant_registry t ON t.tenant_id=d.tenant_id
JOIN active_deployment a ON a.tenant_id=d.tenant_id AND a.agent_id=d.id AND a.environment='PRODUCTION'
JOIN agent_deployment dep ON dep.tenant_id=a.tenant_id AND dep.id=a.deployment_id
JOIN agent_version v ON v.tenant_id=dep.tenant_id AND v.id=dep.version_id
JOIN identity_binding ib ON ib.tenant_id=dep.tenant_id AND ib.id=dep.identity_id
JOIN agent_limit l ON l.tenant_id=v.tenant_id AND l.version_id=v.id
WHERE d.tenant_id=%s"""


def _profile(r: dict) -> Profile:
    cfg = r["configuration"]
    cfg = json.loads(cfg) if isinstance(cfg, (str, bytes)) else cfg
    ref = r["secret_ref"] or ""
    return Profile(r["tenant_id"], r["tenant_code"], r["agent_id"], r["agent_code"], r["display_name"], r["purpose"], r["risk_tier"],
                   r["lifecycle_status"] == "ACTIVE", r["row_version"], r["version_id"], r["version"], cfg, r["identity_id"], r["client_id"],
                   ref[4:] if ref.startswith("env:") else ref, r["deployment_id"], r["max_steps"], r["max_runtime_seconds"],
                   r["max_parallel_runs"], r["health"], r["health_at"])


def _event(cur, p: Profile, event_type: str, actor: dict, corr: str, payload: dict, action: str) -> None:
    add_event(cur, tenant_id=p.tenant_id, aggregate_type="AiEmployee", aggregate_id=p.agent_id, aggregate_version=p.row_version + 1,
              event_type=event_type, actor=actor, correlation_id=corr,
              payload={"action": action, "key": p.code, "agentCode": p.code, "agentClientId": p.client_id, **payload},
              audit={"category": "CONFIGURATION", "action": action, "resourceType": "AiEmployee", "outcome": "SUCCESS",
                     "metadata": {"agentCode": p.code, "agentClientId": p.client_id, **{k: v for k, v in payload.items() if k != "instructions"}}})


class Registry:
    def __init__(self, db: Database):
        self.db = db

    # ------------------------------------------------------------------------------------------- reads
    def profiles(self, tenant_id: str) -> list[Profile]:
        return [_profile(r) for r in self.db.all(SELECT + " ORDER BY d.id", (tenant_id,))]

    def profile(self, tenant_id: str, code: str) -> Profile | None:
        r = self.db.one(SELECT + " AND d.agent_code=%s", (tenant_id, code))
        return _profile(r) if r else None

    def require(self, tenant_id: str, code: str) -> Profile:
        p = self.profile(tenant_id, code)
        if p is None:
            raise NotFound(f"No AI employee '{code}' in this tenant", "AGENT_NOT_FOUND")
        return p

    def profile_by_version(self, tenant_id: str, version_id: int) -> dict | None:
        r = self.db.one("SELECT v.version, v.configuration, l.max_steps, l.max_runtime_seconds FROM agent_version v "
                        "JOIN agent_limit l ON l.tenant_id=v.tenant_id AND l.version_id=v.id WHERE v.tenant_id=%s AND v.id=%s", (tenant_id, version_id))
        if r is None:
            return None
        cfg = r["configuration"]
        r["configuration"] = json.loads(cfg) if isinstance(cfg, (str, bytes)) else cfg
        return r

    def tenants(self) -> list[dict]:
        rows = self.db.all("SELECT tenant_id, tenant_code, status FROM tenant_registry ORDER BY tenant_code")
        return [{"tenantId": r["tenant_id"], "tenantCode": r["tenant_code"], "status": r["status"],
                 "platform": r["tenant_id"] == "00000000-0000-0000-0000-000000000000"} for r in rows]

    def tenant(self, tenant_id: str) -> dict | None:
        return next((t for t in self.tenants() if t["tenantId"] == tenant_id), None)

    def detail(self, tenant_id: str, code: str) -> dict:
        """An employee with its versions, reviews, deployments, health checks, contacts and colleagues."""
        p = self.require(tenant_id, code)
        out = p.card()
        out["versions"] = [{"version": r["version"], "createdAt": iso(r["created_at"]), "createdBy": r["created_by"],
                            "active": r["id"] == p.version_id, "maxSteps": r["max_steps"], "maxRuntimeSeconds": r["max_runtime_seconds"],
                            "maxParallelRuns": r["max_parallel_runs"], "review": r["decision"], "reviewer": r["reviewer"], "reason": r["evidence_ref"]}
                           for r in self.db.all("SELECT v.id, v.version, v.created_at, v.created_by, l.max_steps, l.max_runtime_seconds, "
                                                "l.max_parallel_runs, rv.decision, rv.reviewer, rv.evidence_ref FROM agent_version v "
                                                "JOIN agent_limit l ON l.tenant_id=v.tenant_id AND l.version_id=v.id "
                                                "LEFT JOIN agent_review rv ON rv.tenant_id=v.tenant_id AND rv.version_id=v.id "
                                                "WHERE v.tenant_id=%s AND v.agent_id=%s ORDER BY v.version DESC", (tenant_id, p.agent_id))]
        out["deployments"] = [{"deploymentCode": r["deployment_code"], "status": r["status"], "occurredAt": iso(r["occurred_at"])}
                              for r in self.db.all("SELECT d.deployment_code, h.status, h.occurred_at FROM deployment_history h JOIN agent_deployment d "
                                                   "ON d.tenant_id=h.tenant_id AND d.id=h.deployment_id JOIN agent_version v ON v.tenant_id=d.tenant_id "
                                                   "AND v.id=d.version_id WHERE h.tenant_id=%s AND v.agent_id=%s ORDER BY h.id DESC LIMIT 20",
                                                   (tenant_id, p.agent_id))]
        out["healthChecks"] = [{"status": r["health_code"], "observedAt": iso(r["observed_at"]), "by": r["created_by"]}
                               for r in self.db.all("SELECT h.health_code, h.observed_at, h.created_by FROM agent_health h JOIN agent_deployment d "
                                                    "ON d.tenant_id=h.tenant_id AND d.id=h.deployment_id JOIN agent_version v ON v.tenant_id=d.tenant_id "
                                                    "AND v.id=d.version_id WHERE h.tenant_id=%s AND v.agent_id=%s ORDER BY h.id DESC LIMIT 10",
                                                    (tenant_id, p.agent_id))]
        out["contacts"] = [{"subject": r["contact_subject"], "responsibility": r["responsibility"]}
                           for r in self.db.all("SELECT contact_subject, responsibility FROM agent_contact WHERE tenant_id=%s AND agent_id=%s "
                                                "ORDER BY responsibility", (tenant_id, p.agent_id))]
        out["scopes"] = [{"type": r["scope_type"], "ref": r["scope_ref"]}
                         for r in self.db.all("SELECT scope_type, scope_ref FROM agent_scope WHERE tenant_id=%s AND agent_id=%s ORDER BY id",
                                              (tenant_id, p.agent_id))]
        out["metrics"] = [{"hour": iso(r["bucket_start"]), "runs": r["run_count"], "failed": r["failed_count"]}
                          for r in self.db.all("SELECT m.bucket_start, SUM(m.run_count) AS run_count, SUM(m.failed_count) AS failed_count FROM agent_metric m "
                                               "JOIN agent_deployment d ON d.tenant_id=m.tenant_id AND d.id=m.deployment_id JOIN agent_version v "
                                               "ON v.tenant_id=d.tenant_id AND v.id=d.version_id WHERE m.tenant_id=%s AND v.agent_id=%s "
                                               "GROUP BY m.bucket_start ORDER BY m.bucket_start DESC LIMIT 24", (tenant_id, p.agent_id))]
        return out

    # ------------------------------------------------------------------------------------------- changes
    def set_active(self, tenant_id: str, code: str, active: bool, actor, corr: str, reason: str, expected_version: int | str | None) -> dict:
        reason = (reason or "").strip()
        if not 3 <= len(reason) <= 500:
            raise ApiError(400, "VALIDATION_FAILED", "A reason of 3 to 500 characters is required",
                           [{"field": "reason", "message": "3 to 500 characters"}])
        with self.db.tx() as cur:
            cur.execute("SELECT id, row_version, lifecycle_status FROM agent_definition WHERE tenant_id=%s AND agent_code=%s FOR UPDATE",
                        (tenant_id, code))
            row = cur.fetchone()
            if row is None:
                raise NotFound(f"No AI employee '{code}' in this tenant", "AGENT_NOT_FOUND")
            if expected_version not in (None, "") and str(expected_version).strip() != str(row["row_version"]):
                raise ApiError(409, "STALE_VERSION", f"The employee changed meanwhile (version {row['row_version']}, you sent {expected_version})")
            want = "ACTIVE" if active else "INACTIVE"
            if row["lifecycle_status"] == want:
                raise ApiError(409, "NO_CHANGE", f"{code} is already {'active' if active else 'paused'}")
            p = self.profile(tenant_id, code)
            cur.execute("UPDATE agent_definition SET lifecycle_status=%s, row_version=row_version+1, updated_by=%s WHERE tenant_id=%s AND id=%s",
                        (want, actor.display[:255], tenant_id, row["id"]))
            cur.execute("INSERT INTO business_audit (tenant_id, entity_type, entity_id, operation, actor_subject, correlation_id, changed_fields) "
                        "VALUES (%s,'AiEmployee',%s,'UPDATE',%s,%s,%s)",
                        (tenant_id, row["id"], actor.display[:255], corr, json.dumps({"status": [row["lifecycle_status"], want], "reason": reason})))
            _event(cur, p, "AiEmployeeResumed" if active else "AiEmployeePaused", actor.info(), corr, {"reason": reason},
                   "ai-employee." + ("resume" if active else "pause"))
        return self.require(tenant_id, code).card()

    def change(self, tenant_id: str, code: str, actor, corr: str, body: dict) -> dict:
        """A new version: instructions, effort, limits. Fields left out keep their value."""
        p = self.require(tenant_id, code)
        v: list[dict] = []
        reason = str(body.get("reason") or "").strip()
        if not 3 <= len(reason) <= 500:
            v.append({"field": "reason", "message": "3 to 500 characters"})
        instructions = body.get("instructions", p.instructions)
        if not isinstance(instructions, str) or not 50 <= len(instructions.strip()) <= 12000:
            v.append({"field": "instructions", "message": "50 to 12000 characters"})
        effort = body.get("effort", p.effort)
        if effort not in EFFORTS:
            v.append({"field": "effort", "message": "one of " + ", ".join(EFFORTS)})

        def num(name: str, cur_value: int, lo: int, hi: int) -> int:
            raw = body.get(name, cur_value)
            try:
                n = int(raw)
                if isinstance(raw, bool) or not lo <= n <= hi:
                    raise ValueError
                return n
            except (TypeError, ValueError):
                v.append({"field": name, "message": f"a whole number from {lo} to {hi}"})
                return cur_value

        steps = num("maxSteps", p.max_steps, 1, 40)
        runtime = num("maxRuntimeSeconds", p.max_runtime_seconds, 60, 7200)
        parallel = num("maxParallelRuns", p.max_parallel_runs, 1, 10)
        expected = body.get("rowVersion")
        if v:
            raise ApiError(400, "VALIDATION_FAILED", "The change is not valid", v)
        cfg = dict(p.configuration, instructions=instructions.strip(), effort=effort)
        if cfg == p.configuration and (steps, runtime, parallel) == (p.max_steps, p.max_runtime_seconds, p.max_parallel_runs):
            raise ApiError(409, "NO_CHANGE", "Nothing to change: the values are those of the active version")
        now = now_utc()
        by = actor.display[:255]
        with self.db.tx() as cur:
            cur.execute("SELECT row_version FROM agent_definition WHERE tenant_id=%s AND id=%s FOR UPDATE", (tenant_id, p.agent_id))
            rv = cur.fetchone()["row_version"]
            if expected not in (None, "") and str(expected).strip() != str(rv):
                raise ApiError(409, "STALE_VERSION", f"The employee changed meanwhile (version {rv}, you sent {expected})")
            cur.execute("SELECT MAX(version) AS v FROM agent_version WHERE tenant_id=%s AND agent_id=%s", (tenant_id, p.agent_id))
            version = cur.fetchone()["v"] + 1
            cur.execute("INSERT INTO agent_version (tenant_id, agent_id, version, artifact_ref, artifact_hash, configuration, created_by, updated_by) "
                        "VALUES (%s,%s,%s,%s,%s,%s,%s,%s)", (tenant_id, p.agent_id, version, "agent_runtime.graph:build_graph",
                                                             config_hash(cfg), json.dumps(cfg), by, by))
            vid = cur.lastrowid
            _grants(cur, tenant_id, vid, cfg, now)
            cur.execute("INSERT INTO agent_limit (tenant_id, version_id, max_steps, max_runtime_seconds, max_parallel_runs, created_by, updated_by) "
                        "VALUES (%s,%s,%s,%s,%s,%s,%s)", (tenant_id, vid, steps, runtime, parallel, by, by))
            cur.execute("INSERT INTO agent_review (tenant_id, version_id, reviewer, decision, evidence_ref, reviewed_at, created_by, updated_by) "
                        "VALUES (%s,%s,%s,'APPROVED',%s,%s,%s,%s)", (tenant_id, vid, by, ("reason: " + reason)[:512], now, by, by))
            cur.execute("SELECT dependency_version_id FROM agent_dependency WHERE tenant_id=%s AND version_id=%s", (tenant_id, p.version_id))
            for d in cur.fetchall():
                cur.execute("INSERT IGNORE INTO agent_dependency (tenant_id, version_id, dependency_version_id, created_by, updated_by) "
                            "VALUES (%s,%s,%s,%s,%s)", (tenant_id, vid, d["dependency_version_id"], by, by))
            _deploy(cur, tenant_id, p.agent_id, vid, p.identity_id, p.code, version, now, by)
            cur.execute("INSERT INTO agent_change_request (tenant_id, agent_id, request_uuid, requested_by, change_ref, created_by, updated_by) "
                        "VALUES (%s,%s,UUID_TO_BIN(UUID()),%s,%s,%s,%s)", (tenant_id, p.agent_id, by, f"agent_version:{vid}", by, by))
            cur.execute("UPDATE agent_definition SET row_version=row_version+1, updated_by=%s WHERE tenant_id=%s AND id=%s", (by, tenant_id, p.agent_id))
            changed = {k: [a, b] for k, a, b in (("effort", p.effort, effort), ("maxSteps", p.max_steps, steps),
                                                 ("maxRuntimeSeconds", p.max_runtime_seconds, runtime), ("maxParallelRuns", p.max_parallel_runs, parallel))
                       if a != b}
            if instructions.strip() != p.instructions:
                changed["instructions"] = "changed"
            cur.execute("INSERT INTO business_audit (tenant_id, entity_type, entity_id, operation, actor_subject, correlation_id, changed_fields) "
                        "VALUES (%s,'AiEmployee',%s,'UPDATE',%s,%s,%s)", (tenant_id, p.agent_id, by, corr,
                                                                         json.dumps({"version": [p.version, version], **changed, "reason": reason})))
            _event(cur, p, "AiEmployeeVersionDeployed", actor.info(), corr,
                   {"version": version, "previousVersion": p.version, "changed": sorted(changed), "reason": reason}, "ai-employee.change")
        return self.require(tenant_id, code).card()

    def record_health(self, p: Profile, status: str, by: str) -> None:
        with self.db.tx() as cur:
            cur.execute("INSERT INTO agent_health (tenant_id, deployment_id, observed_at, health_code, created_by, updated_by) "
                        "VALUES (%s,%s,%s,%s,%s,%s)", (p.tenant_id, p.deployment_id, now_utc(), status[:64], by[:255], by[:255]))

    def count_run(self, tenant_id: str, deployment_id: int, failed: bool) -> None:
        hour = now_utc().replace(minute=0, second=0, microsecond=0)
        with self.db.tx() as cur:
            cur.execute("INSERT INTO agent_metric (tenant_id, deployment_id, bucket_start, run_count, failed_count, created_by, updated_by) "
                        "VALUES (%s,%s,%s,1,%s,'agent-runtime','agent-runtime') ON DUPLICATE KEY UPDATE run_count=run_count+1, "
                        "failed_count=failed_count+VALUES(failed_count)", (tenant_id, deployment_id, hour, 1 if failed else 0))


def employee_card_defaults(tenant_code: str, code: str) -> dict:
    e = employee(tenant_code, code)
    return {"name": e.name, "title": e.title} if e else {}


__all__ = ["Profile", "Registry", "TOOL_SERVER"]
