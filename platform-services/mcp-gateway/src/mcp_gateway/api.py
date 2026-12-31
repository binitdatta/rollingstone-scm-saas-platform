"""REST API /api/v1 (bearer tokens with audience scm-mcp-gateway): what is registered, who may call what, what was called.

Readers: tenant-admin, tenant-viewer, ai-agent-operator, ai-governance-admin, auditor, platform-admin, platform-support.
Grants, policies, tools on/off: ai-governance-admin, tenant-admin, platform-admin. Withdraw a proposal: those plus
ai-agent-operator. Platform staff name the tenant with X-Tenant-Id; a tenant's own people work in their own tenant only.
AI agents use the MCP endpoints, not this API.
Errors: RFC 9457 application/problem+json with errorCode, correlationId, timestamp (and violations for 400s).
"""
from __future__ import annotations

import uuid
from datetime import datetime, timezone
from functools import wraps

from flask import Blueprint, current_app, g, jsonify, request

from .gateway import ProposalStateError, withdraw_proposal
from .governance import ApiError
from .queries import NotFound
from .security import GOVERNOR_ROLES, OPERATOR_ROLES, READER_ROLES, AuthError

bp = Blueprint("api", __name__, url_prefix="/api/v1")
TYPE_BASE = "https://errors.rollingstone-scm.example/mcp-gateway/"


def ctx():
    return current_app.config["SCM"]


def problem(status: int, code: str, detail: str, violations: list | None = None):
    body = {"type": TYPE_BASE + code.lower().replace("_", "-"), "title": _title(status), "status": status, "detail": detail,
            "instance": request.path, "errorCode": code, "correlationId": getattr(g, "corr", None),
            "timestamp": datetime.now(timezone.utc).isoformat().replace("+00:00", "Z")}
    if violations:
        body["violations"] = violations
    r = jsonify(body)
    r.status_code = status
    r.mimetype = "application/problem+json"
    if status == 401:
        r.headers["WWW-Authenticate"] = 'Bearer realm="scm-mcp-gateway"'
    return r


def _title(status: int) -> str:
    return {400: "Bad Request", 401: "Unauthorized", 403: "Forbidden", 404: "Not Found", 409: "Conflict", 503: "Service Unavailable"}.get(
        status, "Error")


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


@bp.errorhandler(NotFound)
def not_found(e: NotFound):
    return problem(404, e.code, str(e))


@bp.errorhandler(ProposalStateError)
def proposal_state(e: ProposalStateError):
    return problem(e.status, e.code, str(e))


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


def tenant_id() -> str:
    """The tenant of this request: the caller's own, or X-Tenant-Id for platform staff."""
    actor = g.actor
    asked = request.headers.get("X-Tenant-Id")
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
    t = ctx().queries.tenant(tid)
    if t is None:
        raise ApiError(403, "TENANT_NOT_PROVISIONED", "This tenant is not registered at the MCP gateway")
    if t["status"] == "OFFBOARDED":
        raise ApiError(403, "TENANT_OFFBOARDED", "This tenant has been offboarded")
    return tid


def require(roles: set[str]):
    def deco(fn):
        @wraps(fn)
        def inner(*a, **kw):
            if not g.actor.has_any(roles):
                raise ApiError(403, "FORBIDDEN", "This needs one of the roles: " + ", ".join(sorted(roles)))
            if roles is not READER_ROLES and g.actor.is_staff and "platform-admin" not in g.actor.roles:
                raise ApiError(403, "FORBIDDEN", "Platform support reads; it does not change tenants' AI access")
            return fn(*a, **kw)
        return inner
    return deco


def paging() -> tuple[int, int]:
    try:
        page, size = int(request.args.get("page", 0)), int(request.args.get("size", 25))
    except ValueError:
        raise ApiError(400, "INVALID_PARAMETER", "page and size must be whole numbers")
    if page < 0 or not 1 <= size <= 100:
        raise ApiError(400, "INVALID_PARAMETER", "page must be >= 0 and size 1-100")
    return page, size


def body() -> dict:
    b = request.get_json(silent=True)
    if b is None:
        if request.content_length:
            raise ApiError(400, "MALFORMED_REQUEST", "The request body is not valid JSON")
        return {}
    if not isinstance(b, dict):
        raise ApiError(400, "MALFORMED_REQUEST", "The request body must be a JSON object")
    return b


def choice(name: str, allowed: set[str]) -> str | None:
    v = request.args.get(name) or None
    if v is not None and v not in allowed:
        raise ApiError(400, "INVALID_PARAMETER", f"{name} must be one of: {', '.join(sorted(allowed))}")
    return v


# ---------------------------------------------------------------------- who am I, tenants

@bp.get("/me")
def me():
    a = g.actor
    return jsonify({"subject": a.subject, "clientId": a.client_id, "username": a.username, "tenantId": a.tenant_id, "roles": sorted(a.roles),
                    "platformStaff": a.is_staff, "canGovern": a.has_any(GOVERNOR_ROLES), "canWithdraw": a.has_any(OPERATOR_ROLES)})


@bp.get("/tenants")
def tenants():
    if not g.actor.is_staff:
        raise ApiError(403, "FORBIDDEN", "Only platform staff list tenants")
    return jsonify(ctx().queries.tenants())


@bp.get("/dashboard")
def dashboard():
    return jsonify(ctx().queries.dashboard(tenant_id(), ctx().live_health()))


# ---------------------------------------------------------------------- servers and tools

@bp.get("/servers")
def servers():
    return jsonify(ctx().queries.servers(tenant_id(), ctx().live_health()))


@bp.get("/servers/<code>")
def server(code):
    return jsonify(ctx().queries.server(tenant_id(), code, ctx().live_health()))


@bp.get("/servers/<code>/tools")
def tools(code):
    tid = tenant_id()
    ctx().queries.server(tid, code)
    return jsonify(ctx().queries.tools(tid, code))


@bp.get("/servers/<code>/tools/<name>")
def tool(code, name):
    return jsonify(ctx().queries.tool(tenant_id(), code, name))


@bp.put("/servers/<code>/tools/<name>/policy")
@require(GOVERNOR_ROLES)
def policy(code, name):
    return jsonify(ctx().governance.set_policy(tenant_id(), g.actor, code, name, body(), g.corr))


@bp.post("/servers/<code>/tools/<name>/disable")
@require(GOVERNOR_ROLES)
def disable(code, name):
    return jsonify(ctx().governance.set_enabled(tenant_id(), g.actor, code, name, False, body(), g.corr))


@bp.post("/servers/<code>/tools/<name>/enable")
@require(GOVERNOR_ROLES)
def enable(code, name):
    return jsonify(ctx().governance.set_enabled(tenant_id(), g.actor, code, name, True, body(), g.corr))


# ---------------------------------------------------------------------- grants and agents

@bp.get("/grants")
def grants():
    page, size = paging()
    status = choice("status", {"ACTIVE", "REVOKED", "EXPIRED", "ALL"})
    return jsonify(ctx().queries.grants(tenant_id(), agent=request.args.get("agent"), server=request.args.get("server"),
                                        tool=request.args.get("tool"), status=None if status == "ALL" else (status or "ACTIVE"),
                                        page=page, size=size))


@bp.get("/grants/<int:grant_id>")
def grant(grant_id):
    return jsonify(ctx().queries.grant(tenant_id(), grant_id))


@bp.post("/grants")
@require(GOVERNOR_ROLES)
def create_grant():
    r = jsonify(ctx().governance.create_grant(tenant_id(), g.actor, body(), g.corr))
    r.status_code = 201
    r.headers["Location"] = f"/api/v1/grants/{r.json['id']}"
    return r


@bp.post("/grants/<int:grant_id>/revoke")
@require(GOVERNOR_ROLES)
def revoke_grant(grant_id):
    return jsonify(ctx().governance.revoke_grant(tenant_id(), g.actor, grant_id, body(), g.corr))


@bp.get("/agents")
def agents():
    return jsonify(ctx().queries.agents(tenant_id()))


# ---------------------------------------------------------------------- tool calls, proposals, metrics

CALL_STATUSES = {"AUTHORIZED", "SUCCEEDED", "FAILED", "DENIED", "PROPOSED", "DUPLICATE"}
PROPOSAL_STATUSES = {"PENDING_APPROVAL", "APPROVED", "REJECTED", "EXPIRED", "WITHDRAWN", "EXECUTED", "FAILED"}


@bp.get("/tool-calls")
def tool_calls():
    page, size = paging()
    return jsonify(ctx().queries.tool_calls(tenant_id(), status=choice("status", CALL_STATUSES), agent=request.args.get("agent"),
                                            server=request.args.get("server"), tool=request.args.get("tool"), page=page, size=size))


@bp.get("/tool-calls/<invocation_id>")
def tool_call(invocation_id):
    return jsonify(ctx().queries.tool_call(tenant_id(), invocation_id))


@bp.get("/proposals")
def proposals():
    page, size = paging()
    return jsonify(ctx().queries.proposals(tenant_id(), status=choice("status", PROPOSAL_STATUSES), agent=request.args.get("agent"),
                                           page=page, size=size))


@bp.get("/proposals/<proposal_id>")
def proposal(proposal_id):
    return jsonify(ctx().queries.proposal(tenant_id(), proposal_id))


@bp.post("/proposals/<proposal_id>/withdraw")
@require(OPERATOR_ROLES)
def withdraw(proposal_id):
    b = body()
    note = str(b.get("reason") or "").strip()
    if len(note) < 3:
        raise ApiError(400, "VALIDATION_FAILED", "The request contains invalid fields",
                       [{"field": "reason", "message": "is required (3-500 characters)"}])
    tid = tenant_id()
    withdraw_proposal(ctx().db, tid, proposal_id, g.actor, note[:500])
    return jsonify(ctx().queries.proposal(tid, proposal_id))


@bp.get("/metrics")
def metrics():
    try:
        hours = int(request.args.get("hours", 24))
    except ValueError:
        raise ApiError(400, "INVALID_PARAMETER", "hours must be a whole number")
    if not 1 <= hours <= 24 * 31:
        raise ApiError(400, "INVALID_PARAMETER", "hours must be 1-744")
    return jsonify(ctx().queries.metrics(tenant_id(), hours))
