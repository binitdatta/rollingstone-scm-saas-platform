"""REST API /api/v1 (bearer tokens with audience scm-ai-workers): the cases of the AI workers and what they watch.

Read, look now, ask again, close: ai-agent-operator, ai-governance-admin and tenant-admin for every worker; inventory-controller,
warehouse-supervisor and warehouse-manager for Kai; procurement-buyer and procurement-manager for Riley. Read only: auditor,
security-admin, platform-admin, platform-support. Settings: ai-governance-admin, tenant-admin. Reorder levels: procurement-buyer,
procurement-manager, tenant-admin. Nothing here approves anything, orders anything or changes stock.
Platform people without a tenant name it with X-Tenant-Id (read only).
Errors: RFC 9457 application/problem+json with errorCode, correlationId, timestamp (and violations for 400s).
"""
from __future__ import annotations

import uuid
from datetime import datetime, timezone

from flask import Blueprint, current_app, g, jsonify, request

from .engine import STATUSES
from .errors import ApiError, NotFound
from .security import ACT_ROLES, LEVEL_ROLES, READER_ROLES, SETTINGS_ROLES, AuthError

bp = Blueprint("api", __name__, url_prefix="/api/v1")
TYPE_BASE = "https://errors.rollingstone-scm.example/ai-workers/"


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
        r.headers["WWW-Authenticate"] = 'Bearer realm="scm-ai-workers"'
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
    t = ctx().tenant(tid)
    if t is None or t["platform"]:
        raise ApiError(403, "TENANT_NOT_PROVISIONED", "This tenant is not registered at ai-workers")
    return tid


def of(code: str):
    """The worker, when the caller may see it."""
    w = ctx().worker(code)
    if not g.actor.may_read(w.engine.worker):
        raise ApiError(403, "FORBIDDEN", f"{w.engine.worker.name} works for: " + ", ".join(sorted(w.engine.worker.people)))
    return w


def acting(code: str, what: str):
    w = of(code)
    require(g.actor.may_act(w.engine.worker), ACT_ROLES | w.engine.worker.people, what)
    return w


def with_levels(code: str):
    w = of(code)
    if w.levels is None:
        raise NotFound(f"{w.engine.worker.name} has no reorder levels", "NO_LEVELS")
    return w.levels


def can_level(actor) -> bool:
    return actor.tenant_id is not None and actor.has_any(LEVEL_ROLES)


def can_set(actor) -> bool:
    return actor.tenant_id is not None and actor.has_any(SETTINGS_ROLES)


def require(allowed: bool, roles: set[str], what: str) -> None:
    if not allowed:
        raise ApiError(403, "FORBIDDEN", f"{what} needs one of the roles, in your own tenant: " + ", ".join(sorted(roles)))


def _body() -> dict:
    b = request.get_json(silent=True)
    if not isinstance(b, dict):
        raise ApiError(400, "VALIDATION_FAILED", "The body must be a JSON object")
    return b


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
                    "platform": a.is_staff, "canChangeSettings": can_set(a), "canEnterLevels": can_level(a),
                    "workers": [{"worker": c, "canAct": a.may_act(w.engine.worker)} for c, w in ctx().workers.items() if a.may_read(w.engine.worker)]})


@bp.get("/workers")
def workers():
    t = tenant_id()
    return jsonify({"workers": [w.queries.settings(t) for w in ctx().workers.values() if g.actor.may_read(w.engine.worker)]})


@bp.get("/workers/<code>")
def worker(code: str):
    return jsonify(of(code).queries.overview(tenant_id()))


@bp.get("/workers/<code>/cases")
def cases(code: str):
    w = of(code)
    page, size = _page_args()
    status, kind = _enum("status", STATUSES + ("ALL_OPEN",)), _enum("type", tuple(w.engine.worker.types))
    return jsonify(w.queries.cases(tenant_id(), status, kind, request.args.get("q") or None, page, size))


@bp.get("/workers/<code>/cases/<case_id>")
def case(code: str, case_id: str):
    return jsonify(of(code).queries.case(tenant_id(), case_id))


@bp.get("/tenants")
def tenants():
    if not g.actor.is_staff:
        raise ApiError(403, "FORBIDDEN", "Only platform people see every tenant")
    return jsonify({"tenants": ctx().tenants(), "background": ctx().sync_status()})


# ---------------------------------------------------------------------- what people do
@bp.put("/workers/<code>/settings")
def settings(code: str):
    require(can_set(g.actor), SETTINGS_ROLES, "Changing what the worker watches")
    w = of(code)
    w.engine.change_settings(tenant_id(), _body(), g.actor, g.corr)
    return jsonify(w.queries.settings(tenant_id()))


@bp.post("/workers/<code>/look")
def look(code: str):
    return jsonify(acting(code, "Looking now").engine.look(tenant_id(), g.actor.info(), g.actor.display))


@bp.post("/workers/<code>/cases/<case_id>/ask-again")
def ask_again(code: str, case_id: str):
    w = acting(code, "Asking again")
    w.engine.ask_again(tenant_id(), case_id, g.actor)
    return jsonify(w.queries.case(tenant_id(), case_id))


@bp.post("/workers/<code>/cases/<case_id>/close")
def close(code: str, case_id: str):
    w = acting(code, "Closing a case")
    w.engine.close(tenant_id(), case_id, _body().get("note"), g.actor)
    return jsonify(w.queries.case(tenant_id(), case_id))


# ---------------------------------------------------------------------- reorder levels (Riley)
@bp.get("/workers/<code>/levels")
def levels(code: str):
    return jsonify({"levels": with_levels(code).list(tenant_id(), request.args.get("q") or None)})


@bp.get("/workers/<code>/levels/<level_id>")
def level(code: str, level_id: str):
    return jsonify(with_levels(code).get(tenant_id(), level_id))


@bp.post("/workers/<code>/levels")
def new_level(code: str):
    x = with_levels(code)
    require(can_level(g.actor), LEVEL_ROLES, "Entering a reorder level")
    return jsonify(x.create(tenant_id(), _body(), g.actor, g.corr)), 201


@bp.put("/workers/<code>/levels/<level_id>")
def change_level(code: str, level_id: str):
    x = with_levels(code)
    require(can_level(g.actor), LEVEL_ROLES, "Changing a reorder level")
    return jsonify(x.change(tenant_id(), level_id, _body(), g.actor, g.corr))
