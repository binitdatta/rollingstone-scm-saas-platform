"""REST API /api/v1 (bearer tokens with audience scm-llm-gateway): model routing per agent, budgets, usage, model requests.

Readers: ai-governance-admin, ai-agent-operator, tenant-admin, tenant-viewer, auditor, finance-analyst, platform-admin,
platform-support. Governors (ai-governance-admin, tenant-admin, platform-admin) assign a model to an agent and change
budgets; every change is a new version with a reason, audited. Platform staff name the tenant with X-Tenant-Id; support
reads only. AI agents do not use this API: they call POST /v1/messages.
Errors: RFC 9457 application/problem+json with errorCode, correlationId, timestamp (and violations for 400s).
"""
from __future__ import annotations

import re
import uuid
from datetime import datetime, timezone
from decimal import Decimal, InvalidOperation
from functools import wraps

import anyio
from flask import Blueprint, current_app, g, jsonify, request

from . import budgets as B
from .catalog import RoutingError, clear_agent_model, set_agent_model
from .models import DEPLOYABLE
from .queries import STATUSES, NotFound
from .security import GOVERNOR_ROLES, READER_ROLES, AuthError

bp = Blueprint("api", __name__, url_prefix="/api/v1")
TYPE_BASE = "https://errors.rollingstone-scm.example/llm-gateway/"
AGENT_ID = re.compile(r"^[A-Za-z0-9][A-Za-z0-9._:@-]{0,199}$")
MAX_USD = Decimal("100000")


class ApiError(Exception):
    def __init__(self, status: int, code: str, message: str, violations: list | None = None):
        super().__init__(message)
        self.status = status
        self.code = code
        self.violations = violations or []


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
        r.headers["WWW-Authenticate"] = 'Bearer realm="scm-llm-gateway"'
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
        # An agent's token reaches POST /v1/messages and nothing else, whatever other roles its client carries.
        return problem(403, "FORBIDDEN", "AI agents call POST /v1/messages; the admin API is for people")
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


# ------------------------------------------------------------------------------------------------ helpers (API and UI)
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
    t = ctx().queries.tenant(tid)
    if t is None or t["platform"]:
        raise ApiError(403, "TENANT_NOT_PROVISIONED", "This tenant is not registered at the LLM gateway")
    if t["status"] == "OFFBOARDED":
        raise ApiError(403, "TENANT_OFFBOARDED", "This tenant has been offboarded")
    return t


def check_governor(actor) -> None:
    if not actor.has_any(GOVERNOR_ROLES):
        raise ApiError(403, "FORBIDDEN", "Changing models and budgets needs one of the roles: " + ", ".join(sorted(GOVERNOR_ROLES)))
    if actor.is_staff and "platform-admin" not in actor.roles:
        raise ApiError(403, "FORBIDDEN", "Platform support reads; it does not change tenants' models or budgets")


def _actor_info(actor) -> dict:
    return {**actor.info(), "display": actor.display}


def _reason(v) -> str:
    r = (v or "").strip() if isinstance(v, str) else ""
    if len(r) < 5:
        raise ApiError(400, "VALIDATION_FAILED", "A reason of at least 5 characters is required",
                       [{"field": "reason", "message": "at least 5 characters"}])
    return r[:500]


def _agent(v: str) -> str:
    if not AGENT_ID.match(v or ""):
        raise ApiError(400, "VALIDATION_FAILED", "agent: a Keycloak client id (letters, digits, . _ : @ -)")
    return v


def _usd(v, field: str, required: bool = False) -> Decimal | None:
    if v is None or v == "":
        if required:
            raise ApiError(400, "VALIDATION_FAILED", f"{field} is required", [{"field": field, "message": "required"}])
        return None
    try:
        d = Decimal(str(v))
    except InvalidOperation:
        raise ApiError(400, "VALIDATION_FAILED", f"{field} must be a number", [{"field": field, "message": "a number in USD"}])
    if not d.is_finite() or d < 0 or d > MAX_USD:
        raise ApiError(400, "VALIDATION_FAILED", f"{field} must be between 0 and {MAX_USD} USD", [{"field": field, "message": "0 to 100000"}])
    return d.quantize(Decimal("0.01"))


def change_model(actor, tenant: dict, agent: str, model: str, reason: str, corr: str) -> dict:
    check_governor(actor)
    agent, reason = _agent(agent), _reason(reason)
    if model not in DEPLOYABLE:
        raise ApiError(400, "VALIDATION_FAILED", f"model must be one of {', '.join(DEPLOYABLE)}", [{"field": "model", "message": "unknown model"}])
    try:
        with ctx().gateway_db.tx() as cur:
            return set_agent_model(cur, tenant["tenantId"], agent, model, reason, _actor_info(actor), corr)
    except RoutingError as e:
        raise ApiError(e.status, e.code, str(e))


def reset_model(actor, tenant: dict, agent: str, reason: str, corr: str) -> dict:
    check_governor(actor)
    agent, reason = _agent(agent), _reason(reason)
    try:
        with ctx().gateway_db.tx() as cur:
            return clear_agent_model(cur, tenant["tenantId"], agent, reason, _actor_info(actor), corr, ctx().settings.default_model)
    except RoutingError as e:
        raise ApiError(e.status, e.code, str(e))


def set_budget(actor, tenant: dict, kind: str, ref: str, daily, monthly, reason: str, corr: str) -> dict:
    check_governor(actor)
    reason = _reason(reason)
    if kind == "AGENT":
        ref = _agent(ref)
    limits = {k: v for k, v in (("DAY", _usd(daily, "daily")), ("MONTH", _usd(monthly, "monthly"))) if v is not None}
    if not limits:
        raise ApiError(400, "VALIDATION_FAILED", "Give daily and/or monthly (USD)")
    if "DAY" in limits and "MONTH" in limits and limits["DAY"] > limits["MONTH"]:
        raise ApiError(400, "VALIDATION_FAILED", "The daily budget cannot be larger than the monthly one")
    try:
        return B.set_limits(ctx().cost_db, tenant["tenantId"], kind, ref, limits, reason, ctx().settings.budgets, _actor_info(actor), corr,
                            tenant["tenantCode"])
    except B.BudgetError as e:
        raise ApiError(e.status, e.code, str(e))


def grant_override(actor, tenant: dict, data: dict, corr: str) -> dict:
    check_governor(actor)
    kind = str(data.get("scope") or "").upper()
    if kind not in ("TENANT", "AGENT"):
        raise ApiError(400, "VALIDATION_FAILED", "scope must be TENANT or AGENT")
    ref = _agent(str(data.get("agentClientId") or "")) if kind == "AGENT" else tenant["tenantCode"]
    period = str(data.get("period") or "").upper()
    if period not in B.PERIODS:
        raise ApiError(400, "VALIDATION_FAILED", "period must be DAY or MONTH")
    extra = _usd(data.get("extraUsd"), "extraUsd", required=True)
    if extra <= 0:
        raise ApiError(400, "VALIDATION_FAILED", "extraUsd must be more than 0")
    try:
        hours = int(data.get("hours") or 24)
    except (TypeError, ValueError):
        raise ApiError(400, "VALIDATION_FAILED", "hours must be a whole number")
    if not 1 <= hours <= 744:
        raise ApiError(400, "VALIDATION_FAILED", "hours must be 1-744")
    return B.add_override(ctx().cost_db, tenant["tenantId"], kind, ref, period, extra, hours, _reason(data.get("reason")), ctx().settings.budgets,
                          _actor_info(actor), corr, tenant["tenantCode"])


def tenant_id() -> str:
    return resolve_tenant(g.actor, request.headers.get("X-Tenant-Id"))["tenantId"]


def tenant() -> dict:
    return resolve_tenant(g.actor, request.headers.get("X-Tenant-Id"))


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
    data = request.get_json(silent=True)
    if not isinstance(data, dict):
        raise ApiError(400, "MALFORMED_JSON", "The body must be a JSON object")
    return data


# ------------------------------------------------------------------------------------------------ endpoints
@bp.get("/me")
def me():
    a = g.actor
    return jsonify({"subject": a.subject, "username": a.username, "name": a.name, "clientId": a.client_id, "tenantId": a.tenant_id,
                    "roles": sorted(a.roles), "platformStaff": a.is_staff, "canGovern": a.has_any(GOVERNOR_ROLES) and (not a.is_staff or "platform-admin" in a.roles)})


@bp.get("/tenants")
def tenants():
    if not g.actor.is_staff:
        raise ApiError(403, "FORBIDDEN", "The tenant list is for platform staff")
    return jsonify(ctx().queries.tenants())


@bp.get("/dashboard")
def dashboard():
    return jsonify(ctx().queries.dashboard(tenant_id()))


@bp.get("/models")
def models():
    return jsonify(ctx().queries.models(tenant_id()))


@bp.get("/routing-policies")
def routing_policies():
    return jsonify(ctx().queries.policies(tenant_id()))


@bp.get("/agents")
def agents():
    return jsonify(ctx().queries.agents(tenant_id()))


@bp.get("/agents/<agent>")
def agent(agent):
    return jsonify(ctx().queries.agent(tenant_id(), _agent(agent)))


@bp.put("/agents/<agent>/model")
def put_model(agent):
    data = body()
    return jsonify(change_model(g.actor, tenant(), agent, str(data.get("model") or ""), data.get("reason"), g.corr))


@bp.delete("/agents/<agent>/model")
def delete_model(agent):
    data = request.get_json(silent=True) if request.is_json else None
    reason = (data or {}).get("reason") if isinstance(data, dict) else request.args.get("reason")
    return jsonify(reset_model(g.actor, tenant(), agent, reason, g.corr))


@bp.get("/budgets")
def budgets():
    return jsonify(ctx().queries.budgets(tenant_id()))


@bp.put("/budgets/tenant")
def put_tenant_budget():
    data, t = body(), tenant()
    return jsonify(set_budget(g.actor, t, "TENANT", t["tenantCode"], data.get("daily"), data.get("monthly"), data.get("reason"), g.corr))


@bp.put("/budgets/agents/<agent>")
def put_agent_budget(agent):
    data = body()
    return jsonify(set_budget(g.actor, tenant(), "AGENT", agent, data.get("daily"), data.get("monthly"), data.get("reason"), g.corr))


@bp.post("/budgets/overrides")
def post_override():
    out = grant_override(g.actor, tenant(), body(), g.corr)
    r = jsonify(out)
    r.status_code = 201
    return r


@bp.get("/requests")
def requests_():
    page, size = paging()
    status = request.args.get("status") or None
    if status and status not in STATUSES:
        raise ApiError(400, "INVALID_PARAMETER", "status must be one of " + ", ".join(STATUSES))
    return jsonify(ctx().queries.requests(tenant_id(), agent=request.args.get("agent") or None, status=status,
                                          model=request.args.get("model") or None, page_no=page, size=size))


@bp.get("/requests/<request_id>")
def request_detail(request_id):
    return jsonify(ctx().queries.request(tenant_id(), request_id))
