"""Model catalog and routing (scm_llm_gateway_db).

Each tenant gets the same catalog (provisioning, when the tenant becomes ACTIVE):
  model_provider     ANTHROPIC (the Claude API) and SIMULATED (built-in, no cost)
  provider_endpoint  one each; the Claude API's secret_ref names the SDK's own credential resolution (no key is stored)
  model_definition   claude-opus-5-5, claude-sonnet-5-5, claude-haiku-5-5 (deployable) and the refusal-fallback models
  + model_version    (priced only) under ANTHROPIC; the deployable three under SIMULATED too
  model_deployment   ANTHROPIC-<model> and SIMULATED-<model> for the deployable three
  model_parameter_profile  GATEWAY: what the gateway adds to each request of that model (refusal fallbacks)
  routing_policy     TENANT-DEFAULT v1: claude-opus-5-5 for every agent
  circuit_state      CLOSED per deployment

Routing: an agent's own policy (AGENT:<client id>, set by AI governance) wins over TENANT-DEFAULT. A policy names a
model; its candidates are that model's deployments, and the provider mode (SIMULATED / LIVE) picks the one used. Each
change is a new version of the policy; earlier versions stay, ARCHIVED.
"""
from __future__ import annotations

import json
from dataclasses import dataclass
from datetime import timedelta

from .models import DEPLOYABLE, MODELS
from .outbox import add_event, now_utc

SYSTEM = "system:llm-gateway"
PROVIDERS = {"ANTHROPIC": ("Claude API (Anthropic)", "CLAUDE-API", "https://api.anthropic.com", "global",
                           "sdk-default-credentials (ANTHROPIC_API_KEY or the `ant auth login` profile); no key stored"),
             "SIMULATED": ("Simulated Claude (built in, no cost)", "LOCAL", "simulated://llm-gateway", "local", "none")}
DEFAULT_POLICY = "TENANT-DEFAULT"


class RoutingError(Exception):
    def __init__(self, status: int, code: str, message: str):
        super().__init__(message)
        self.status = status
        self.code = code


def _id(cur, sql: str, args) -> int | None:
    cur.execute(sql, args)
    r = cur.fetchone()
    return r["id"] if r else None


def provision_tenant(cur, tenant_id: str, default_model: str) -> int:
    """Idempotent: adds what is missing. Returns the number of rows added."""
    added = 0
    for code, (name, ep_code, url, region, secret) in PROVIDERS.items():
        pid = _id(cur, "SELECT id FROM model_provider WHERE tenant_id=%s AND provider_code=%s", (tenant_id, code))
        if pid is None:
            cur.execute("INSERT INTO model_provider (tenant_id, provider_code, display_name, created_by, updated_by) VALUES (%s,%s,%s,%s,%s)",
                        (tenant_id, code, name, SYSTEM, SYSTEM))
            pid = cur.lastrowid
            added += 1
        eid = _id(cur, "SELECT id FROM provider_endpoint WHERE tenant_id=%s AND provider_id=%s AND endpoint_code=%s", (tenant_id, pid, ep_code))
        if eid is None:
            cur.execute("INSERT INTO provider_endpoint (tenant_id, provider_id, endpoint_code, base_url, region, secret_ref, created_by, updated_by) "
                        "VALUES (%s,%s,%s,%s,%s,%s,%s,%s)", (tenant_id, pid, ep_code, url, region, secret, SYSTEM, SYSTEM))
            eid = cur.lastrowid
            added += 1
        for spec in MODELS.values():
            if code == "SIMULATED" and not spec.deployable:
                continue
            mid = _id(cur, "SELECT id FROM model_definition WHERE tenant_id=%s AND provider_id=%s AND model_code=%s", (tenant_id, pid, spec.code))
            if mid is None:
                cur.execute("INSERT INTO model_definition (tenant_id, provider_id, model_code, modality, created_by, updated_by) VALUES (%s,%s,%s,%s,%s,%s)",
                            (tenant_id, pid, spec.code, "text+image->text", SYSTEM, SYSTEM))
                mid = cur.lastrowid
                added += 1
            vid = _id(cur, "SELECT id FROM model_version WHERE tenant_id=%s AND model_id=%s AND version_code=%s", (tenant_id, mid, spec.code))
            if vid is None:
                caps = {"name": spec.name, "thinking": "adaptive (always on)" if spec.code == "claude-opus-5-5" else "adaptive",
                        "effortDefault": spec.effort_default, "refusalFallbacks": "default" if spec.fallbacks else None,
                        "deployable": spec.deployable, "streaming": True, "tools": True, "vision": True, "promptCaching": True}
                cur.execute("INSERT INTO model_version (tenant_id, model_id, version_code, context_limit, output_limit, capability_schema, "
                            "lifecycle_status, created_by, updated_by) VALUES (%s,%s,%s,%s,%s,%s,%s,%s,%s)",
                            (tenant_id, mid, spec.code, spec.context_limit, spec.output_limit, json.dumps(caps),
                             "ACTIVE" if spec.deployable else "INACTIVE", SYSTEM, SYSTEM))
                vid = cur.lastrowid
                added += 1
            if not spec.deployable:
                continue
            if _id(cur, "SELECT id FROM model_parameter_profile WHERE tenant_id=%s AND version_id=%s AND profile_code='GATEWAY'", (tenant_id, vid)) is None:
                params = {"fallbacks": "default" if spec.fallbacks else None, "betas": ["server-side-fallback-2026-07-01"] if spec.fallbacks else []}
                cur.execute("INSERT INTO model_parameter_profile (tenant_id, version_id, profile_code, parameters, created_by, updated_by) "
                            "VALUES (%s,%s,'GATEWAY',%s,%s,%s)", (tenant_id, vid, json.dumps(params), SYSTEM, SYSTEM))
                added += 1
            dcode = f"{code}-{spec.code.upper()}"
            did = _id(cur, "SELECT id FROM model_deployment WHERE tenant_id=%s AND deployment_code=%s", (tenant_id, dcode))
            if did is None:
                cur.execute("INSERT INTO model_deployment (tenant_id, version_id, endpoint_id, deployment_code, status, created_by, updated_by) "
                            "VALUES (%s,%s,%s,%s,'ACTIVE',%s,%s)", (tenant_id, vid, eid, dcode, SYSTEM, SYSTEM))
                did = cur.lastrowid
                cur.execute("INSERT INTO circuit_state (tenant_id, deployment_id, state, failure_count, created_by, updated_by) "
                            "VALUES (%s,%s,'CLOSED',0,%s,%s)", (tenant_id, did, SYSTEM, SYSTEM))
                added += 2
    cur.execute("SELECT id FROM routing_policy WHERE tenant_id=%s AND policy_code=%s LIMIT 1", (tenant_id, DEFAULT_POLICY))
    if cur.fetchone() is None:
        _new_policy(cur, tenant_id, DEFAULT_POLICY, 1, None, default_model, "Default for every agent of the tenant", SYSTEM)
        added += 1
    return added


def _new_policy(cur, tenant_id: str, code: str, version: int, agent: str | None, model: str, reason: str, actor: str) -> int:
    rule = {"model": model, "appliesTo": agent or "every agent without a policy of its own"}
    cur.execute("INSERT INTO routing_policy (tenant_id, policy_code, version, selection_rule, agent_client_id, change_reason, created_by, updated_by) "
                "VALUES (%s,%s,%s,%s,%s,%s,%s,%s)", (tenant_id, code, version, json.dumps(rule), agent, reason[:500], actor, actor))
    pid = cur.lastrowid
    cur.execute("SELECT d.id FROM model_deployment d JOIN model_version v ON v.tenant_id=d.tenant_id AND v.id=d.version_id "
                "WHERE d.tenant_id=%s AND v.version_code=%s ORDER BY d.id", (tenant_id, model))
    for i, r in enumerate(cur.fetchall()):
        cur.execute("INSERT INTO routing_candidate (tenant_id, policy_id, deployment_id, priority, weight, created_by, updated_by) "
                    "VALUES (%s,%s,%s,%s,%s,%s,%s)", (tenant_id, pid, r["id"], 1, 100, actor, actor))
    return pid


def policy_code(agent: str) -> str:
    return ("AGENT:" + agent)[:100]


@dataclass(frozen=True)
class Route:
    policy_id: int
    policy_code: str
    policy_version: int
    model: str
    deployment_id: int
    deployment_code: str
    provider: str
    version_id: int
    fallbacks: str | None
    betas: tuple[str, ...]
    reason: str


def resolve(cur, tenant_id: str, agent: str, provider: str) -> Route:
    """The model an agent's call goes to, and the deployment that serves it in this provider mode."""
    cur.execute("SELECT id, policy_code, version, selection_rule FROM routing_policy WHERE tenant_id=%s AND agent_client_id=%s "
                "AND lifecycle_status='ACTIVE' ORDER BY version DESC LIMIT 1", (tenant_id, agent))
    pol = cur.fetchone()
    why = "agent policy"
    if pol is None:
        cur.execute("SELECT id, policy_code, version, selection_rule FROM routing_policy WHERE tenant_id=%s AND policy_code=%s "
                    "AND lifecycle_status='ACTIVE' ORDER BY version DESC LIMIT 1", (tenant_id, DEFAULT_POLICY))
        pol = cur.fetchone()
        why = "tenant default"
    if pol is None:
        raise RoutingError(503, "NO_ROUTING_POLICY", "The tenant has no routing policy yet (the gateway provisions it at start-up)")
    model = json.loads(pol["selection_rule"]).get("model")
    cur.execute("SELECT d.id, d.deployment_code, d.version_id, c.state, c.next_probe_at, mp.parameters FROM routing_candidate rc "
                "JOIN model_deployment d ON d.tenant_id=rc.tenant_id AND d.id=rc.deployment_id "
                "JOIN provider_endpoint e ON e.tenant_id=d.tenant_id AND e.id=d.endpoint_id "
                "JOIN model_provider p ON p.tenant_id=e.tenant_id AND p.id=e.provider_id "
                "LEFT JOIN circuit_state c ON c.tenant_id=d.tenant_id AND c.deployment_id=d.id "
                "LEFT JOIN model_parameter_profile mp ON mp.tenant_id=d.tenant_id AND mp.version_id=d.version_id AND mp.profile_code='GATEWAY' "
                "WHERE rc.tenant_id=%s AND rc.policy_id=%s AND p.provider_code=%s AND d.status='ACTIVE' AND d.lifecycle_status='ACTIVE' "
                "AND rc.lifecycle_status='ACTIVE' ORDER BY rc.priority, d.id", (tenant_id, pol["id"], provider))
    rows = list(cur.fetchall())
    if not rows:
        raise RoutingError(503, "NO_DEPLOYMENT", f"No active {provider} deployment of {model}")
    now = now_utc()
    for r in rows:
        if r["state"] == "OPEN" and r["next_probe_at"] and r["next_probe_at"] > now:
            continue
        params = json.loads(r["parameters"]) if r["parameters"] else {}
        return Route(pol["id"], pol["policy_code"], pol["version"], model, r["id"], r["deployment_code"], provider, r["version_id"],
                     params.get("fallbacks"), tuple(params.get("betas") or ()),
                     f"{why} {pol['policy_code']} v{pol['version']} -> {model} on {r['deployment_code']}")
    raise RoutingError(503, "CIRCUIT_OPEN", f"The {provider} deployment of {model} is failing; the circuit is open until its next probe")


def record_outcome(cur, tenant_id: str, deployment_id: int, ok: bool, latency_ms: int) -> None:
    """Circuit breaker (5 consecutive provider failures open it for 30 s) and a health sample at most once a minute."""
    if ok:
        cur.execute("UPDATE circuit_state SET state='CLOSED', failure_count=0, next_probe_at=NULL, row_version=row_version+1, updated_by=%s "
                    "WHERE tenant_id=%s AND deployment_id=%s AND (state<>'CLOSED' OR failure_count<>0)", (SYSTEM, tenant_id, deployment_id))
    else:
        cur.execute("UPDATE circuit_state SET failure_count=failure_count+1, state=IF(failure_count+1>=5,'OPEN',state), "
                    "next_probe_at=IF(failure_count+1>=5, %s, next_probe_at), row_version=row_version+1, updated_by=%s "
                    "WHERE tenant_id=%s AND deployment_id=%s", (now_utc() + timedelta(seconds=30), SYSTEM, tenant_id, deployment_id))
    cur.execute("SELECT MAX(observed_at) AS last FROM provider_health WHERE tenant_id=%s AND deployment_id=%s", (tenant_id, deployment_id))
    last = cur.fetchone()["last"]
    if last is None or last < now_utc() - timedelta(seconds=60) or not ok:
        cur.execute("INSERT INTO provider_health (tenant_id, deployment_id, observed_at, status, latency_ms, created_by, updated_by) "
                    "VALUES (%s,%s,%s,%s,%s,%s,%s)", (tenant_id, deployment_id, now_utc(), "UP" if ok else "ERROR", max(latency_ms, 0), SYSTEM, SYSTEM))


def set_agent_model(cur, tenant_id: str, agent: str, model: str, reason: str, actor: dict, corr: str) -> dict:
    """AI governance assigns a model to one agent: a new version of AGENT:<client id>; earlier versions are ARCHIVED."""
    if model not in DEPLOYABLE:
        raise RoutingError(400, "UNKNOWN_MODEL", f"model must be one of {', '.join(DEPLOYABLE)}")
    code = policy_code(agent)
    cur.execute("SELECT id, version, selection_rule, lifecycle_status FROM routing_policy WHERE tenant_id=%s AND policy_code=%s "
                "ORDER BY version DESC LIMIT 1 FOR UPDATE", (tenant_id, code))
    last = cur.fetchone()
    if last and last["lifecycle_status"] == "ACTIVE" and json.loads(last["selection_rule"]).get("model") == model:
        raise RoutingError(409, "NO_CHANGE", f"{agent} already uses {model}")
    by = actor.get("display") or actor.get("subject")
    cur.execute("UPDATE routing_policy SET lifecycle_status='ARCHIVED', row_version=row_version+1, updated_by=%s "
                "WHERE tenant_id=%s AND policy_code=%s AND lifecycle_status='ACTIVE'", (by, tenant_id, code))
    version = (last["version"] if last else 0) + 1
    pid = _new_policy(cur, tenant_id, code, version, agent, model, reason, by)
    before = json.loads(last["selection_rule"]).get("model") if last and last["lifecycle_status"] == "ACTIVE" else None
    _audit(cur, tenant_id, pid, "CREATE", by, corr, {"agent": agent, "model": [before, model], "reason": reason})
    add_event(cur, tenant_id=tenant_id, aggregate_type="RoutingPolicy", aggregate_id=pid, aggregate_version=version,
              event_type="ModelRoutingChanged", actor=actor, correlation_id=corr,
              payload={"key": code, "agentClientId": agent, "model": model, "previousModel": before, "version": version, "reason": reason},
              audit={"category": "AI", "action": "MODEL_ROUTING_CHANGED", "resourceType": "RoutingPolicy",
                     "metadata": {"agentClientId": agent, "model": model, "previousModel": before}})
    return {"policyCode": code, "version": version, "model": model, "previousModel": before}


def clear_agent_model(cur, tenant_id: str, agent: str, reason: str, actor: dict, corr: str, default_model: str) -> dict:
    code = policy_code(agent)
    cur.execute("SELECT id, version, selection_rule FROM routing_policy WHERE tenant_id=%s AND policy_code=%s AND lifecycle_status='ACTIVE' "
                "ORDER BY version DESC LIMIT 1 FOR UPDATE", (tenant_id, code))
    cur_pol = cur.fetchone()
    if cur_pol is None:
        raise RoutingError(404, "NO_AGENT_POLICY", f"{agent} has no model of its own; it uses the tenant default")
    by = actor.get("display") or actor.get("subject")
    cur.execute("UPDATE routing_policy SET lifecycle_status='ARCHIVED', change_reason=%s, row_version=row_version+1, updated_by=%s "
                "WHERE tenant_id=%s AND id=%s", (("Removed: " + reason)[:500], by, tenant_id, cur_pol["id"]))
    cur.execute("SELECT selection_rule FROM routing_policy WHERE tenant_id=%s AND policy_code=%s AND lifecycle_status='ACTIVE' "
                "ORDER BY version DESC LIMIT 1", (tenant_id, DEFAULT_POLICY))
    d = cur.fetchone()
    model = json.loads(d["selection_rule"]).get("model") if d else default_model
    before = json.loads(cur_pol["selection_rule"]).get("model")
    _audit(cur, tenant_id, cur_pol["id"], "DEACTIVATE", by, corr, {"agent": agent, "model": [before, model], "reason": reason})
    add_event(cur, tenant_id=tenant_id, aggregate_type="RoutingPolicy", aggregate_id=cur_pol["id"], aggregate_version=cur_pol["version"],
              event_type="ModelRoutingReset", actor=actor, correlation_id=corr,
              payload={"key": code, "agentClientId": agent, "model": model, "previousModel": before, "reason": reason},
              audit={"category": "AI", "action": "MODEL_ROUTING_RESET", "resourceType": "RoutingPolicy",
                     "metadata": {"agentClientId": agent, "model": model, "previousModel": before}})
    return {"policyCode": code, "model": model, "previousModel": before}


def _audit(cur, tenant_id: str, entity_id: int, op: str, by: str, corr: str, changed: dict) -> None:
    cur.execute("INSERT INTO business_audit (tenant_id, entity_type, entity_id, operation, actor_subject, correlation_id, changed_fields) "
                "VALUES (%s,'RoutingPolicy',%s,%s,%s,%s,%s)", (tenant_id, entity_id, op, by[:255], corr[:64], json.dumps(changed)))
