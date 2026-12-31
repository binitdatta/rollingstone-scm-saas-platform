"""REST API /api/v1 (bearer tokens with audience scm-approval-inbox): approval requests, decisions, policies.

Readers: the approver roles of the policies (procurement, inventory, order desk), tenant-admin, tenant-viewer, auditor,
ai-governance-admin, ai-agent-operator, platform-admin, platform-support.
Deciding: a person who holds a role of the request's current stage (and has not decided this request before). The
approval that completes the last stage carries the action out with the caller's own token, exchanged for one of the
target service: that service checks its own permissions on the person and records them as the actor.
Policies: ai-governance-admin, tenant-admin, platform-admin change them (each change is a new version).
Platform staff name the tenant with X-Tenant-Id and read only; they decide nothing in a tenant.
Errors: RFC 9457 application/problem+json with errorCode, correlationId, timestamp (and violations for 400s).
"""
from __future__ import annotations

import uuid
from datetime import datetime, timezone
from functools import wraps

from flask import Blueprint, current_app, g, jsonify, request

from .inbox import InboxError
from .policies import ACTIONS, PolicyError
from .queries import STATUSES, NotFound
from .security import GOVERNOR_ROLES, READER_ROLES, AuthError

bp = Blueprint("api", __name__, url_prefix="/api/v1")
TYPE_BASE = "https://errors.rollingstone-scm.example/approval-inbox/"


class ApiError(Exception):
    def __init__(self, status: int, code: str, message: str, violations: list | None = None):
        super().__init__(message)
        self.status = status
        self.code = code
        self.violations = violations or []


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
        r.headers["WWW-Authenticate"] = 'Bearer realm="scm-approval-inbox"'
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
    token = header[7:].strip()
    try:
        actor = ctx().verifier.actor(token)
    except AuthError as e:
        return problem(e.status, e.code, str(e))
    if not actor.has_any(READER_ROLES):
        return problem(403, "FORBIDDEN", "This API needs one of the roles: " + ", ".join(sorted(READER_ROLES)))
    g.actor = actor
    g.token = token


@bp.after_request
def correlation(resp):
    resp.headers["X-Correlation-Id"] = getattr(g, "corr", "")
    resp.headers["Cache-Control"] = "no-store"
    return resp


@bp.errorhandler(ApiError)
def api_error(e: ApiError):
    return problem(e.status, e.code, str(e), e.violations)


@bp.errorhandler(InboxError)
def inbox_error(e: InboxError):
    return problem(e.status, e.code, str(e), e.violations)


@bp.errorhandler(PolicyError)
def policy_error(e: PolicyError):
    return problem(e.status, e.code, str(e), e.violations)


@bp.errorhandler(NotFound)
def not_found(e: NotFound):
    return problem(404, e.code, str(e))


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
    if t is None or t["platform"]:
        raise ApiError(403, "TENANT_NOT_PROVISIONED", "This tenant is not registered at the approval inbox")
    if t["status"] == "OFFBOARDED":
        raise ApiError(403, "TENANT_OFFBOARDED", "This tenant has been offboarded")
    return tid


def tenant_member(fn):
    """Decisions and comments are made by the tenant's own people: platform staff look but do not decide."""
    @wraps(fn)
    def inner(*a, **kw):
        if g.actor.tenant_id is None:
            raise ApiError(403, "FORBIDDEN", "Platform staff read the inbox; decisions are made by the tenant's own people")
        return fn(*a, **kw)
    return inner


def governor(fn):
    @wraps(fn)
    def inner(*a, **kw):
        if not g.actor.has_any(GOVERNOR_ROLES):
            raise ApiError(403, "FORBIDDEN", "Changing approval policies needs one of the roles: " + ", ".join(sorted(GOVERNOR_ROLES)))
        if g.actor.is_staff and "platform-admin" not in g.actor.roles:
            raise ApiError(403, "FORBIDDEN", "Platform support reads; it does not change tenants' approval policies")
        return fn(*a, **kw)
    return inner


def paging() -> tuple[int, int]:
    try:
        page, size = int(request.args.get("page", 0)), int(request.args.get("size", 25))
    except ValueError:
        raise ApiError(400, "INVALID_PARAMETER", "page and size must be whole numbers")
    if page < 0 or not 1 <= size <= 100:
        raise ApiError(400, "INVALID_PARAMETER", "page must be >= 0 and size 1-100")
    return page, size


def body() -> dict:
    if not request.is_json:
        raise ApiError(415, "UNSUPPORTED_MEDIA_TYPE", "Send application/json")
    b = request.get_json(silent=True)
    if not isinstance(b, dict):
        raise ApiError(400, "MALFORMED_JSON", "The body must be a JSON object")
    return b


# ------------------------------------------------------------------------------------------------------------ reads

@bp.get("/me")
def me():
    a = g.actor
    view = {"subject": a.subject, "username": a.username, "name": a.name, "clientId": a.client_id, "tenantId": a.tenant_id,
            "roles": sorted(a.roles), "platformStaff": a.is_staff, "canChangePolicies": a.has_any(GOVERNOR_ROLES)}
    if a.tenant_id:
        tid = tenant_id()
        view["tenantCode"] = ctx().queries.tenant(tid)["tenantCode"]
        view["canDecide"] = sorted({p["code"] + "/" + str(s["sequenceNo"]) for p in ctx().queries.policies(tid) for s in p["stages"]
                                    if a.has_any(set(s["roles"]))})
    return jsonify(view)


@bp.get("/requests")
def list_requests():
    tid = tenant_id()
    page, size = paging()
    status = request.args.get("status") or None
    if status and status not in STATUSES:
        raise ApiError(400, "INVALID_PARAMETER", "status must be one of " + ", ".join(STATUSES))
    command = request.args.get("commandType") or None
    if command and command not in ACTIONS:
        raise ApiError(400, "INVALID_PARAMETER", "commandType must be one of " + ", ".join(ACTIONS))
    mine = request.args.get("mine", "false").lower() == "true"
    if mine and g.actor.tenant_id is None:
        raise ApiError(400, "INVALID_PARAMETER", "Platform staff have no inbox of their own")
    q = ctx().queries.requests(tid, status=status, command=command, agent=request.args.get("agent") or None,
                               queue_for=(g.actor.subject, set(g.actor.roles)) if mine else None, page_no=page, size=size)
    return jsonify(q)


@bp.get("/requests/<approval_id>")
def get_request(approval_id: str):
    return jsonify(ctx().queries.request(tenant_id(), approval_id))


@bp.get("/proposals/<proposal_id>")
def by_proposal(proposal_id: str):
    tid = tenant_id()
    return jsonify(ctx().queries.request(tid, ctx().queries.by_proposal(tid, proposal_id)))


@bp.get("/dashboard")
def dashboard():
    tid = tenant_id()
    d = ctx().queries.dashboard(tid, g.actor.subject, set(g.actor.roles) if g.actor.tenant_id else set())
    d["targets"] = ctx().live_health()
    return jsonify(d)


@bp.get("/metrics")
def metrics():
    try:
        hours = int(request.args.get("hours", 168))
    except ValueError:
        raise ApiError(400, "INVALID_PARAMETER", "hours must be a whole number")
    if not 1 <= hours <= 24 * 90:
        raise ApiError(400, "INVALID_PARAMETER", "hours must be 1-2160")
    return jsonify({"hours": hours, "policies": ctx().queries.metrics(tenant_id(), hours)})


@bp.get("/policies")
def list_policies():
    return jsonify(ctx().queries.policies(tenant_id()))


@bp.get("/policies/<code>")
def get_policy(code: str):
    return jsonify(ctx().queries.policy(tenant_id(), code))


# ------------------------------------------------------------------------------------------------------------ writes

@bp.post("/requests/<approval_id>/approve")
@tenant_member
def approve(approval_id: str):
    b = body()
    out = ctx().inbox.decide(tenant_id(), approval_id, g.actor, g.token, "APPROVE", b.get("justification"), b.get("actionHash"), g.corr)
    return jsonify(ctx().queries.request(tenant_id(), approval_id) | {"outcome": out})


@bp.post("/requests/<approval_id>/reject")
@tenant_member
def reject(approval_id: str):
    b = body()
    out = ctx().inbox.decide(tenant_id(), approval_id, g.actor, g.token, "REJECT", b.get("justification"), b.get("actionHash"), g.corr)
    return jsonify(ctx().queries.request(tenant_id(), approval_id) | {"outcome": out})


@bp.post("/requests/<approval_id>/retry")
@tenant_member
def retry(approval_id: str):
    out = ctx().inbox.retry(tenant_id(), approval_id, g.actor, g.token, g.corr)
    return jsonify(ctx().queries.request(tenant_id(), approval_id) | {"outcome": out})


@bp.post("/requests/<approval_id>/comments")
@tenant_member
def comment(approval_id: str):
    c = ctx().inbox.comment(tenant_id(), approval_id, g.actor, str(body().get("comment") or ""), g.corr)
    r = jsonify(c)
    r.status_code = 201
    return r


@bp.put("/policies/<code>")
@governor
def put_policy(code: str):
    tid = tenant_id()
    ctx().inbox.edit_policy(tid, code, body(), g.actor, g.corr)
    return jsonify(ctx().queries.policy(tid, code))
