"""REST API /api/v1 (bearer tokens with audience scm-ai-audit): the evidence of AI runs and the integrity of the chain.

Readers: auditor, security-admin, ai-governance-admin, ai-agent-operator, tenant-admin, platform-admin, platform-support.
Verify the chain and anchor it now: auditor, security-admin, ai-governance-admin, tenant-admin, platform-admin. Both only
add evidence (a check, an anchor); nothing in this API changes or removes any.
Platform people without a tenant (platform staff, security-admin, a platform auditor) name it with X-Tenant-Id.
Errors: RFC 9457 application/problem+json with errorCode, correlationId, timestamp (and violations for 400s).
"""
from __future__ import annotations

import uuid
from datetime import datetime, timezone

from flask import Blueprint, current_app, g, jsonify, request

from .evidence import AI_SOURCES
from .integrity import IntegrityError, anchor, verify
from .queries import OUTCOMES, RUN_STATUSES, NotFound
from .security import CHECKER_ROLES, READER_ROLES, AuthError

bp = Blueprint("api", __name__, url_prefix="/api/v1")
TYPE_BASE = "https://errors.rollingstone-scm.example/ai-audit/"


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
        r.headers["WWW-Authenticate"] = 'Bearer realm="scm-ai-audit"'
    return r


def _title(status: int) -> str:
    return {400: "Bad Request", 401: "Unauthorized", 403: "Forbidden", 404: "Not Found", 409: "Conflict", 503: "Service Unavailable"}.get(status, "Error")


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


@bp.errorhandler(IntegrityError)
def integrity_error(e: IntegrityError):
    return problem(e.status, e.code, str(e))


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
    """The tenant of this request: the caller's own, or X-Tenant-Id for platform people."""
    actor = g.actor
    asked = request.headers.get("X-Tenant-Id")
    if actor.tenant_id:
        if asked and asked != actor.tenant_id:
            raise ApiError(403, "TENANT_MISMATCH", "X-Tenant-Id names another tenant than your token")
        tid = actor.tenant_id
    elif actor.is_staff:
        if not asked:
            raise ApiError(400, "TENANT_REQUIRED", "Platform people choose the tenant with the X-Tenant-Id header")
        tid = asked
    else:
        raise ApiError(403, "NO_TENANT", "Your token names no tenant")
    t = ctx().queries.tenant(tid)
    if t is None or t["platform"]:
        raise ApiError(403, "TENANT_NOT_PROVISIONED", "This tenant is not registered at ai-audit")
    return tid


def can_check(actor) -> bool:
    return actor.has_any(CHECKER_ROLES)


def require_check(actor) -> None:
    if not can_check(actor):
        raise ApiError(403, "FORBIDDEN", "Verifying and anchoring need one of the roles: " + ", ".join(sorted(CHECKER_ROLES)))


def _page_args(default_size: int = 25) -> tuple[int, int]:
    try:
        page = int(request.args.get("page", 0))
        size = int(request.args.get("size", default_size))
    except ValueError:
        raise ApiError(400, "VALIDATION_FAILED", "page and size must be numbers")
    if page < 0 or not 1 <= size <= 200:
        raise ApiError(400, "VALIDATION_FAILED", "page must be 0 or more and size 1 to 200",
                       [{"field": "size" if page >= 0 else "page", "message": "out of range"}])
    return page, size


def _enum(name: str, allowed) -> str | None:
    v = request.args.get(name) or None
    if v is not None and v not in allowed:
        raise ApiError(400, "VALIDATION_FAILED", f"{name} must be one of {', '.join(allowed)}", [{"field": name, "message": "unknown value"}])
    return v


# ---------------------------------------------------------------------- reads
@bp.get("/me")
def me():
    a = g.actor
    return jsonify({"subject": a.subject, "username": a.username, "clientId": a.client_id, "tenantId": a.tenant_id, "roles": sorted(a.roles),
                    "platform": a.is_staff, "canVerify": can_check(a)})


@bp.get("/overview")
def overview():
    return jsonify(ctx().queries.overview(tenant_id()))


@bp.get("/traces")
def traces():
    page, size = _page_args()
    status = _enum("status", RUN_STATUSES + ("ACTIVE",))
    return jsonify(ctx().queries.traces(tenant_id(), request.args.get("agent") or None, status, request.args.get("q") or None,
                                        request.args.get("denied") == "true", page, size))


@bp.get("/traces/<run_id>")
def trace(run_id: str):
    return jsonify(ctx().queries.trace(tenant_id(), run_id))


@bp.get("/events")
def events():
    page, size = _page_args(50)
    source = _enum("service", AI_SOURCES)
    outcome = _enum("outcome", OUTCOMES)
    return jsonify(ctx().queries.events(tenant_id(), source, request.args.get("type") or None, outcome, request.args.get("run") or None, page, size))


@bp.get("/events/<event_id>")
def event(event_id: str):
    return jsonify(ctx().queries.event(tenant_id(), event_id))


@bp.get("/chain")
def chain():
    return jsonify(ctx().queries.chain(tenant_id()))


@bp.get("/checks/<check_id>")
def check(check_id: str):
    return jsonify(ctx().queries.check(tenant_id(), check_id))


@bp.get("/sources")
def sources():
    return jsonify(ctx().queries.sources(tenant_id()))


@bp.get("/tenants")
def tenants():
    if not g.actor.is_staff:
        raise ApiError(403, "FORBIDDEN", "Only platform people see every tenant")
    return jsonify({"tenants": ctx().queries.tenants(), "intake": ctx().sync_status()})


# ---------------------------------------------------------------------- checks (they only add evidence)
@bp.post("/chain/verify")
def chain_verify():
    require_check(g.actor)
    out = verify(ctx().db, ctx().settings, tenant_id(), g.actor.display, g.actor.info(), g.corr)
    return jsonify(out), 201


@bp.post("/chain/anchor")
def chain_anchor():
    require_check(g.actor)
    out = anchor(ctx().db, ctx().settings, tenant_id(), g.actor.display, g.actor.info(), g.corr)
    return jsonify(out), 201
