"""REST API /api/v1 (bearer tokens with audience scm-agent-runtime): AI employees, their runs and timelines.

Readers see everything of their tenant, schedules included. Assigners give an employee a task (POST /agents/{code}/runs) and cancel runs:
AI operators, AI governance, tenant admins, and the business people an employee works for. Governors pause, resume and
change employees (a new version), check their identity, and manage their schedules (create, change, switch on and off,
archive, run now). Platform staff name the tenant with X-Tenant-Id; they read,
and platform admins govern, but staff give no tasks (an employee works for people of its own tenant). AI agents are
refused: they work in here, they do not call in.
Errors: RFC 9457 application/problem+json with errorCode, correlationId, timestamp (and violations for 400s).
"""
from __future__ import annotations

import uuid
from datetime import datetime, timezone

from flask import Blueprint, current_app, g, jsonify, request

from .errors import ApiError, NotFound
from .identity import AgentIdentity
from .security import ASSIGNER_ROLES, DISPATCHER_ROLE, GOVERNOR_ROLES, READER_ROLES, AuthError

bp = Blueprint("api", __name__, url_prefix="/api/v1")
TYPE_BASE = "https://errors.rollingstone-scm.example/agent-runtime/"


def ctx():
    return current_app.config["SCM"]


def problem(status: int, code: str, detail: str, violations: list | None = None):
    body_ = {"type": TYPE_BASE + code.lower().replace("_", "-"), "title": _title(status), "status": status, "detail": detail,
             "instance": request.path, "errorCode": code, "correlationId": getattr(g, "corr", None),
             "timestamp": datetime.now(timezone.utc).isoformat().replace("+00:00", "Z")}
    if violations:
        body_["violations"] = violations
    r = jsonify(body_)
    r.status_code = status
    r.mimetype = "application/problem+json"
    if status == 401:
        r.headers["WWW-Authenticate"] = 'Bearer realm="scm-agent-runtime"'
    return r


def _title(status: int) -> str:
    return {400: "Bad Request", 401: "Unauthorized", 403: "Forbidden", 404: "Not Found", 409: "Conflict", 415: "Unsupported Media Type",
            503: "Service Unavailable"}.get(status, "Error")


@bp.before_request
def authenticate():
    corr = request.headers.get("X-Correlation-Id", "")
    g.corr = "".join(c for c in corr if c.isalnum() or c in "._:-")[:64] or str(uuid.uuid4())
    header = request.headers.get("Authorization", "")
    if not header.lower().startswith("bearer "):
        return problem(401, "UNAUTHENTICATED", "A bearer token is required")
    try:
        actor = ctx().verifier.actor(header[7:].strip())
    except AuthError as e:
        return problem(e.status, e.code, str(e))
    if "ai-agent" in actor.roles:
        return problem(403, "FORBIDDEN", "AI agents do not call the agent runtime's API; it is for people")
    if not actor.has_any(READER_ROLES):
        return problem(403, "FORBIDDEN", "This API needs one of the roles: " + ", ".join(sorted(READER_ROLES)))
    g.actor = actor


@bp.after_request
def correlation(resp):
    resp.headers["X-Correlation-Id"] = getattr(g, "corr", "")
    resp.headers["Cache-Control"] = "no-store"
    return resp


@bp.errorhandler(ApiError)
def api_error(e: ApiError):
    return problem(e.status, e.code, str(e), e.violations)


@bp.errorhandler(Exception)
def unexpected(e: Exception):
    from werkzeug.exceptions import HTTPException

    if isinstance(e, HTTPException):
        return problem(e.code or 500, "HTTP_" + str(e.code), e.description or "")
    from .db import conflict

    if faster := conflict(e):
        current_app.logger.warning("Lost against a request of the same moment: %s", e)
        return problem(409, *faster)
    current_app.logger.exception("Unexpected API error (correlation %s)", getattr(g, "corr", "-"))
    return problem(500, "INTERNAL_ERROR", "Unexpected error; quote the correlation id to support")


# ------------------------------------------------------------------------------------------------ rules (API and UI)
def resolve_tenant(actor, asked: str | None) -> dict:
    """The tenant of this request: the caller's own, or the one platform staff name."""
    if actor.tenant_id:
        if asked and asked != actor.tenant_id:
            raise ApiError(403, "TENANT_MISMATCH", "X-Tenant-Id names another tenant than your token")
        tid = actor.tenant_id
    elif actor.is_staff:
        if not asked:
            raise ApiError(400, "TENANT_REQUIRED", "Platform staff choose the tenant with the X-Tenant-Id header")
        tid = asked
    else:
        raise ApiError(403, "NO_TENANT", "Your token names no tenant")
    t = ctx().registry.tenant(tid)
    if t is None or t["platform"]:
        raise ApiError(404 if actor.is_staff else 403, "TENANT_NOT_FOUND", "The tenant is not registered at the agent runtime")
    return t


def can_govern(actor) -> bool:
    return actor.has_any(GOVERNOR_ROLES) and (not actor.is_staff or "platform-admin" in actor.roles)


def can_assign(actor, profile) -> bool:
    return bool(actor.tenant_id) and (actor.has_any(ASSIGNER_ROLES) or bool(set(actor.roles) & profile.works_for))


def require_govern(actor) -> None:
    if not can_govern(actor):
        raise ApiError(403, "FORBIDDEN", "Changing an AI employee or its schedules needs ai-governance-admin, tenant-admin or platform-admin")


def give_task(actor, tenant_id: str, code: str, task, corr: str, key: str | None = None) -> dict:
    p = ctx().registry.require(tenant_id, code)
    if not can_assign(actor, p):
        raise ApiError(403, "FORBIDDEN", f"You may not give {p.name} ({p.title}) tasks: that needs an AI operator, AI governance or tenant "
                                         f"admin role, or one of the roles it works for ({', '.join(sorted(p.works_for)) or 'none'})")
    if not isinstance(task, str):
        raise ApiError(400, "VALIDATION_FAILED", "task: text is required", [{"field": "task", "message": "required"}])
    if key is not None and not (8 <= len(key) <= 128 and all(c.isascii() and (c.isalnum() or c in "._:-") for c in key)):
        raise ApiError(400, "VALIDATION_FAILED", "Idempotency-Key: 8 to 128 letters, digits or . _ : -",
                       [{"field": "Idempotency-Key", "message": "8 to 128 characters"}])
    return ctx().runtime.start(tenant_id, code, task, actor.info(), actor.display, "WORKER" if DISPATCHER_ROLE in actor.roles else "PERSON",
                               corr=corr, key=key)


def cancel_run(actor, tenant_id: str, run_id: str, reason: str, corr: str) -> dict:
    run = ctx().queries.live(tenant_id, run_id)
    p = ctx().registry.profile(tenant_id, run["agent"]["code"])
    if not (actor.display == run["initiator"] or (p and can_assign(actor, p)) or can_govern(actor)):
        raise ApiError(403, "FORBIDDEN", "Only the person who gave the task, the people who may give this employee tasks, or AI governance may cancel it")
    return ctx().runtime.cancel(tenant_id, run_id, actor, reason, corr)


def check_identity(actor, tenant_id: str, code: str) -> dict:
    require_govern(actor)
    p = ctx().registry.require(tenant_id, code)
    result = ctx().tokens.check(AgentIdentity(p.tenant_id, p.client_id, p.secret_env))
    ctx().registry.record_health(p, result["status"], actor.display)
    return {"agent": p.code, "clientId": p.client_id, **result}


def _page() -> tuple[int, int]:
    try:
        return max(0, int(request.args.get("page", 0))), int(request.args.get("size", 20))
    except ValueError:
        raise ApiError(400, "VALIDATION_FAILED", "page and size must be numbers")


def _body() -> dict:
    if not request.is_json:
        raise ApiError(415, "UNSUPPORTED_MEDIA_TYPE", "Send application/json")
    b = request.get_json(silent=True)
    if not isinstance(b, dict):
        raise ApiError(400, "VALIDATION_FAILED", "The body must be a JSON object")
    return b


def _tenant() -> dict:
    return resolve_tenant(g.actor, request.headers.get("X-Tenant-Id"))


# ------------------------------------------------------------------------------------------------ endpoints
@bp.get("/me")
def me():
    a = g.actor
    out = {"subject": a.subject, "username": a.username, "clientId": a.client_id, "tenantId": a.tenant_id, "roles": sorted(a.roles),
           "platformStaff": a.is_staff, "canGovern": can_govern(a)}
    if a.tenant_id and ctx().registry.tenant(a.tenant_id):
        out["mayGiveTasksTo"] = [p.code for p in ctx().registry.profiles(a.tenant_id) if can_assign(a, p)]
    return jsonify(out)


@bp.get("/tenants")
def tenants():
    if not g.actor.is_staff:
        raise ApiError(403, "FORBIDDEN", "Platform staff only")
    return jsonify([t for t in ctx().registry.tenants() if not t["platform"]])


@bp.get("/overview")
def overview():
    return jsonify(ctx().queries.overview(_tenant()["tenantId"]))


@bp.get("/agents")
def agents():
    t = _tenant()
    return jsonify([dict(p.card(), mayGiveTasks=can_assign(g.actor, p)) for p in ctx().registry.profiles(t["tenantId"])])


@bp.get("/agents/<code>")
def agent(code: str):
    t = _tenant()
    d = ctx().registry.detail(t["tenantId"], code)
    d["mayGiveTasks"] = can_assign(g.actor, ctx().registry.require(t["tenantId"], code))
    return jsonify(d)


@bp.post("/agents/<code>/runs")
def start_run(code: str):
    t = _tenant()
    out = give_task(g.actor, t["tenantId"], code, _body().get("task"), g.corr, request.headers.get("Idempotency-Key"))
    r = jsonify(out)
    r.status_code = 202
    r.headers["Idempotent-Replayed"] = "true" if out.pop("replayed", False) else "false"
    r.headers["Location"] = f"/api/v1/runs/{out['runId']}"
    return r


@bp.post("/agents/<code>/pause")
def pause(code: str):
    require_govern(g.actor)
    b = _body()
    return jsonify(ctx().registry.set_active(_tenant()["tenantId"], code, False, g.actor, g.corr, b.get("reason"), b.get("rowVersion")))


@bp.post("/agents/<code>/resume")
def resume(code: str):
    require_govern(g.actor)
    b = _body()
    return jsonify(ctx().registry.set_active(_tenant()["tenantId"], code, True, g.actor, g.corr, b.get("reason"), b.get("rowVersion")))


@bp.put("/agents/<code>")
def change(code: str):
    require_govern(g.actor)
    return jsonify(ctx().registry.change(_tenant()["tenantId"], code, g.actor, g.corr, _body()))


@bp.post("/agents/<code>/identity-check")
def identity(code: str):
    return jsonify(check_identity(g.actor, _tenant()["tenantId"], code))


# ------------------------------------------------------------------------------------------------ schedules
@bp.get("/schedules")
def schedules():
    a = request.args
    return jsonify(ctx().schedules.list(_tenant()["tenantId"], a.get("agent") or None, a.get("archived") == "true"))


@bp.get("/agents/<code>/schedules")
def agent_schedules(code: str):
    t = _tenant()
    ctx().registry.require(t["tenantId"], code)
    return jsonify(ctx().schedules.list(t["tenantId"], code, request.args.get("archived") == "true"))


@bp.post("/agents/<code>/schedules")
def create_schedule(code: str):
    require_govern(g.actor)
    out = ctx().schedules.create(_tenant()["tenantId"], code, g.actor, g.corr, _body())
    r = jsonify(out)
    r.status_code = 201
    r.headers["Location"] = f"/api/v1/schedules/{out['scheduleId']}"
    return r


@bp.get("/schedules/<schedule_id>")
def schedule(schedule_id: str):
    return jsonify(ctx().schedules.get(_tenant()["tenantId"], schedule_id))


@bp.put("/schedules/<schedule_id>")
def change_schedule(schedule_id: str):
    require_govern(g.actor)
    return jsonify(ctx().schedules.change(_tenant()["tenantId"], schedule_id, g.actor, g.corr, _body()))


@bp.post("/schedules/<schedule_id>/enable")
def enable_schedule(schedule_id: str):
    require_govern(g.actor)
    return jsonify(ctx().schedules.set_enabled(_tenant()["tenantId"], schedule_id, True, g.actor, g.corr, _body()))


@bp.post("/schedules/<schedule_id>/disable")
def disable_schedule(schedule_id: str):
    require_govern(g.actor)
    return jsonify(ctx().schedules.set_enabled(_tenant()["tenantId"], schedule_id, False, g.actor, g.corr, _body()))


@bp.post("/schedules/<schedule_id>/archive")
def archive_schedule(schedule_id: str):
    require_govern(g.actor)
    return jsonify(ctx().schedules.archive(_tenant()["tenantId"], schedule_id, g.actor, g.corr, _body()))


@bp.post("/schedules/<schedule_id>/run-now")
def run_schedule_now(schedule_id: str):
    require_govern(g.actor)
    out = ctx().schedules.run_now(_tenant()["tenantId"], schedule_id, g.actor, g.corr)
    r = jsonify(out)
    r.status_code = 202
    r.headers["Location"] = f"/api/v1/runs/{out['runId']}"
    return r


@bp.get("/runs")
def runs():
    page, size = _page()
    a = request.args
    return jsonify(ctx().queries.runs(_tenant()["tenantId"], a.get("agent") or None, a.get("status") or None, a.get("initiator") or None,
                                      a.get("topLevel") == "true", page, size))


@bp.get("/runs/<run_id>")
def run(run_id: str):
    return jsonify(ctx().queries.run(_tenant()["tenantId"], run_id))


@bp.get("/runs/<run_id>/events")
def events(run_id: str):
    try:
        after = max(0, int(request.args.get("after", 0)))
    except ValueError:
        raise ApiError(400, "VALIDATION_FAILED", "after must be a number")
    return jsonify(ctx().queries.live(_tenant()["tenantId"], run_id, after))


@bp.post("/runs/<run_id>/cancel")
def cancel(run_id: str):
    b = _body() if request.data else {}
    return jsonify(cancel_run(g.actor, _tenant()["tenantId"], run_id, str(b.get("reason") or ""), g.corr))


__all__ = ["bp", "ApiError", "NotFound"]
