"""Server-rendered UI (Flask + Jinja), same look as the Java services' Thymeleaf pages and the other Phase 2 UIs.

Sign-in: OIDC authorization code + PKCE (S256) with the confidential client scm-llm-gateway-web, at the same paths
Spring Security uses (/oauth2/authorization/keycloak, /login/oauth2/code/keycloak, POST /logout). The access token is
verified like an API token (audience scm-llm-gateway). The session is kept server-side (in memory: a restart signs
everyone out); the browser only holds a random, signed session id. Every form carries a CSRF token. No inline scripts:
the Content-Security-Policy forbids them.

Pages: overview (spend against budgets, calls, models), agents (each agent's model and budgets; governors change them),
model requests (what each call cost and why it went where it went), models and prices, budgets, routing history.
"""
from __future__ import annotations

import base64
import hashlib
import json
import secrets
import threading
import time
from functools import wraps
from urllib.parse import urlencode

import httpx
from flask import Blueprint, abort, current_app, g, redirect, render_template, request, session, url_for

from . import api as ops
from .api import ApiError
from .models import DEPLOYABLE, MODELS
from .queries import STATUSES, NotFound
from .security import GOVERNOR_ROLES, READER_ROLES, Actor, AuthError

bp = Blueprint("ui", __name__)
SESSIONS: dict[str, dict] = {}
_LOCK = threading.Lock()
SESSION_IDLE_SECONDS = 8 * 3600


def scm():
    return current_app.config["SCM"]


# ---------------------------------------------------------------------- sessions and sign-in

def _store(sid: str) -> dict | None:
    with _LOCK:
        s = SESSIONS.get(sid)
        if s and time.time() - s["seen"] > SESSION_IDLE_SECONDS:
            SESSIONS.pop(sid, None)
            return None
        if s:
            s["seen"] = time.time()
        return s


def _token_endpoint(name: str) -> str:
    return f"{scm().settings.issuer}/protocol/openid-connect/{name}"


def _redirect_uri() -> str:
    return request.host_url.rstrip("/") + "/login/oauth2/code/keycloak"


def _apply_tokens(store: dict, tokens: dict) -> None:
    claims = scm().verifier.decode(tokens["access_token"], scm().settings.audience)
    store["claims"] = claims
    store["access_token"] = tokens["access_token"]
    store["exp"] = int(claims.get("exp", 0))
    store["checked"] = time.time()
    if tokens.get("refresh_token"):
        store["refresh_token"] = tokens["refresh_token"]
    if tokens.get("id_token"):
        store["id_token"] = tokens["id_token"]


def _refresh(store: dict) -> bool:
    s = scm().settings
    try:
        r = httpx.post(_token_endpoint("token"), data={"grant_type": "refresh_token", "refresh_token": store.get("refresh_token", "")},
                       auth=(s.web_client_id, s.web_client_secret), timeout=10)
        if r.status_code != 200:
            return False
        _apply_tokens(store, r.json())
        return True
    except (httpx.HTTPError, AuthError, ValueError, KeyError):
        return False


def _ended(store: dict) -> bool:
    """Has this sign-in ended at Keycloak, for example because the person signed out in another service? Asked when a page is opened,
    so nobody fills in a page as a person who has left. Keycloak being away is not an answer: the token here is still valid."""
    if not store.get("refresh_token") or time.time() - store.get("checked", 0) < 10:
        return False
    s = scm().settings
    try:
        r = httpx.post(_token_endpoint("token"), data={"grant_type": "refresh_token", "refresh_token": store["refresh_token"]},
                       auth=(s.web_client_id, s.web_client_secret), timeout=3)
        if r.status_code == 200:
            _apply_tokens(store, r.json())
        return r.status_code == 400
    except (httpx.HTTPError, AuthError, ValueError, KeyError):
        return False


@bp.before_app_request
def load_user():
    g.actor = None
    g.store = None
    if request.path.startswith(("/api/", "/actuator", "/css/", "/img/")):
        return
    sid = session.get("sid")
    store = _store(sid) if sid else None
    if store and store.get("claims"):
        due = store["exp"] - 60 < time.time()
        if (due and not _refresh(store)) or (not due and request.method == "GET" and _ended(store)):
            with _LOCK:
                SESSIONS.pop(sid, None)
            session.clear()
            return
        g.store = store
        g.actor = Actor.from_claims(store["claims"])


@bp.get("/oauth2/authorization/keycloak")
def login():
    s = scm().settings
    verifier = secrets.token_urlsafe(48)
    state = secrets.token_urlsafe(24)
    nonce = secrets.token_urlsafe(24)
    session.clear()
    session["login"] = {"state": state, "verifier": verifier, "nonce": nonce, "next": _safe_next(request.args.get("next"))}
    challenge = base64.urlsafe_b64encode(hashlib.sha256(verifier.encode()).digest()).rstrip(b"=").decode()
    q = {"response_type": "code", "client_id": s.web_client_id, "redirect_uri": _redirect_uri(), "scope": "openid profile email",
         "state": state, "nonce": nonce, "code_challenge": challenge, "code_challenge_method": "S256"}
    return redirect(_token_endpoint("auth") + "?" + urlencode(q))


def _safe_next(v: str | None) -> str:
    return v if v and v.startswith("/ui/") and "//" not in v and "\\" not in v else "/ui/dashboard"


@bp.get("/login/oauth2/code/keycloak")
def callback():
    s = scm().settings
    pending = session.pop("login", None)
    if request.args.get("error"):
        return _error_page(401, "Sign-in was not completed", request.args.get("error_description") or request.args["error"])
    if not pending or not secrets.compare_digest(pending["state"], request.args.get("state", "")):
        return _error_page(400, "Sign-in expired", "The sign-in request is unknown or expired. Please sign in again.")
    try:
        r = httpx.post(_token_endpoint("token"), data={"grant_type": "authorization_code", "code": request.args.get("code", ""),
                                                       "redirect_uri": _redirect_uri(), "code_verifier": pending["verifier"]},
                       auth=(s.web_client_id, s.web_client_secret), timeout=10)
    except httpx.HTTPError:
        return _error_page(503, "Keycloak is not reachable", "Try again in a moment.")
    if r.status_code != 200:
        return _error_page(401, "Sign-in failed", f"Keycloak refused the code ({r.status_code}).")
    tokens = r.json()
    store: dict = {"seen": time.time(), "csrf": secrets.token_urlsafe(32), "tenant": None, "flash": None}
    try:
        _apply_tokens(store, tokens)
        id_claims = scm().verifier.decode(tokens["id_token"], s.web_client_id)
        if id_claims.get("nonce") != pending["nonce"]:
            raise AuthError(401, "INVALID_TOKEN", "nonce mismatch")
    except (AuthError, KeyError) as e:
        return _error_page(401, "Sign-in failed", f"The tokens from Keycloak were not accepted ({type(e).__name__}).")
    sid = secrets.token_urlsafe(32)
    with _LOCK:
        SESSIONS[sid] = store
    session.clear()
    session["sid"] = sid
    session.permanent = False
    return redirect(pending["next"])


@bp.post("/logout")
def logout():
    """Works from a page whose session has ended too: Keycloak then asks before it signs out. The session cookie is
    SameSite=Lax, so another site cannot sign a person out."""
    s = scm().settings
    id_token = g.store.get("id_token") if g.store else None
    with _LOCK:
        SESSIONS.pop(session.get("sid"), None)
    session.clear()
    q = {"client_id": s.web_client_id, "post_logout_redirect_uri": request.host_url}
    if id_token:
        q["id_token_hint"] = id_token
    return redirect(_token_endpoint("logout") + "?" + urlencode(q))


def _csrf_ok() -> bool:
    return bool(g.store) and secrets.compare_digest(g.store["csrf"], request.form.get("_csrf", ""))


def _page_expired():
    """A form from a page whose session has ended (idle, or a restart of this service) or was replaced by a new sign-in."""
    back = request.referrer[len(request.host_url) - 1:] if _same_origin(request.referrer) else "/ui/dashboard"
    return render_template("error.html", status=403, title="This page is out of date. Nothing was saved.", back=_safe_next(back),
                           detail="Your sign-in had ended, or you signed in again since you opened the page. Open it again and repeat "
                                  "the last step."), 403


def page(roles: set[str] = READER_ROLES):
    def deco(fn):
        @wraps(fn)
        def inner(*a, **kw):
            if g.actor is None:
                if request.method == "POST":
                    return _page_expired()
                return redirect(url_for("ui.login", next=request.full_path.rstrip("?")))
            if not g.actor.has_any(roles):
                return _error_page(403, "Not for your role", "This page needs one of the roles: " + ", ".join(sorted(roles)))
            if request.method == "POST":
                if not _csrf_ok():
                    return _page_expired()
            try:
                return fn(*a, **kw)
            except NotFound as e:
                return _error_page(404, "Not found", str(e))
            except ApiError as e:
                if request.method == "POST":
                    flash("danger", f"{e.code}: {e}" + ("".join(f" {v['field']}: {v['message']}." for v in e.violations or [])))
                    return redirect(request.referrer if _same_origin(request.referrer) else url_for("ui.dashboard"))
                return _error_page(e.status, e.code, str(e))
        return inner
    return deco


def _same_origin(url: str | None) -> bool:
    return bool(url) and url.startswith(request.host_url)


def flash(kind: str, message: str):
    if g.store is not None:
        g.store["flash"] = {"kind": kind, "message": message}


def _error_page(status: int, title: str, detail: str):
    return render_template("error.html", status=status, title=title, detail=detail), status


# ---------------------------------------------------------------------- the tenant a page shows

def scope() -> dict | None:
    """The tenant this page shows: the user's own, or the one platform staff picked (None until they pick)."""
    a = g.actor
    if a.tenant_id:
        t = scm().queries.tenant(a.tenant_id)
        if t is None:
            raise ApiError(403, "TENANT_NOT_PROVISIONED", "Your tenant is not registered at the LLM gateway yet")
        return t
    if not a.is_staff:
        raise ApiError(403, "NO_TENANT", "Your sign-in names no tenant")
    chosen = g.store.get("tenant")
    if chosen:
        return scm().queries.tenant(chosen)
    live = [t for t in scm().queries.tenants() if t["status"] == "ACTIVE" and not t["platform"]]
    if live:
        g.store["tenant"] = live[0]["tenantId"]
        return scm().queries.tenant(live[0]["tenantId"])
    return None


def can_change() -> bool:
    a = g.actor
    return a.has_any(GOVERNOR_ROLES) and (not a.is_staff or "platform-admin" in a.roles)


@bp.app_context_processor
def common():
    s = current_app.config["SCM"].settings
    store = getattr(g, "store", None)
    flash_msg = None
    if store is not None and store.get("flash"):
        flash_msg, store["flash"] = store["flash"], None
    actor = getattr(g, "actor", None)
    return {"actor": actor, "csrf": store["csrf"] if store else "", "flash": flash_msg, "ui": s.ui_links, "settings": s,
            "current_path": request.path, "service_name": "llm-gateway", "environment": s.environment,
            "can_change": can_change() if actor else False, "deployable": DEPLOYABLE, "model_specs": MODELS}


def _int(name: str, default: int = 0) -> int:
    try:
        return max(0, int(request.args.get(name, default)))
    except ValueError:
        return default


def _ctx(t):
    return {"scope": t, "scopes": scm().queries.tenants() if g.actor.is_staff else []}


def _corr() -> str:
    return secrets.token_hex(8)


# ---------------------------------------------------------------------- pages

@bp.get("/")
def index():
    return render_template("index.html")


@bp.post("/ui/scope")
@page()
def switch_scope():
    if not g.actor.is_staff:
        abort(403)
    tid = request.form.get("tenantId", "")
    t = scm().queries.tenant(tid)
    if t is None or t["platform"]:
        flash("danger", "Unknown tenant")
    else:
        g.store["tenant"] = tid
    return redirect(request.referrer if _same_origin(request.referrer) else url_for("ui.dashboard"))


def _none_chosen(template: str, **kw):
    return render_template(template, scope=None, scopes=scm().queries.tenants(), **kw)


@bp.get("/ui/dashboard")
@page()
def dashboard():
    t = scope()
    if t is None:
        return _none_chosen("ui/dashboard.html", d=None)
    return render_template("ui/dashboard.html", d=scm().queries.dashboard(t["tenantId"]), **_ctx(t))


@bp.get("/ui/agents")
@page()
def agents():
    t = scope()
    if t is None:
        return _none_chosen("ui/agents.html", agents=[])
    return render_template("ui/agents.html", agents=scm().queries.agents(t["tenantId"]), default_model=scm().queries.default_model(t["tenantId"]),
                           **_ctx(t))


@bp.get("/ui/agents/<agent>")
@page()
def agent(agent):
    t = scope()
    if t is None:
        return redirect(url_for("ui.agents"))
    return render_template("ui/agent.html", a=scm().queries.agent(t["tenantId"], agent), default_model=scm().queries.default_model(t["tenantId"]),
                           **_ctx(t))


@bp.post("/ui/agents/<agent>/model")
@page()
def agent_model(agent):
    t = scope()
    f = request.form
    if f.get("model") == "__default__":
        out = ops.reset_model(g.actor, t, agent, f.get("reason"), _corr())
        flash("success", f"{agent} now uses the tenant default, {out['model']} (was {out['previousModel']}).")
    else:
        out = ops.change_model(g.actor, t, agent, f.get("model", ""), f.get("reason"), _corr())
        flash("success", f"{agent} now uses {out['model']} (routing policy {out['policyCode']} v{out['version']}).")
    return redirect(url_for("ui.agent", agent=agent))


@bp.post("/ui/agents/<agent>/budget")
@page()
def agent_budget(agent):
    t = scope()
    f = request.form
    out = ops.set_budget(g.actor, t, "AGENT", agent, f.get("daily"), f.get("monthly"), f.get("reason"), _corr())
    flash("success", "Budget changed: " + ", ".join(f"{k.lower()} {v['limit']} USD (v{v['version']})" for k, v in out.items()) + ".")
    return redirect(url_for("ui.agent", agent=agent))


@bp.get("/ui/budgets")
@page()
def budgets():
    t = scope()
    if t is None:
        return _none_chosen("ui/budgets.html", b=None)
    return render_template("ui/budgets.html", b=scm().queries.budgets(t["tenantId"]), **_ctx(t))


@bp.post("/ui/budgets/tenant")
@page()
def tenant_budget():
    t = scope()
    f = request.form
    out = ops.set_budget(g.actor, t, "TENANT", t["tenantCode"], f.get("daily"), f.get("monthly"), f.get("reason"), _corr())
    flash("success", "Tenant budget changed: " + ", ".join(f"{k.lower()} {v['limit']} USD (v{v['version']})" for k, v in out.items()) + ".")
    return redirect(url_for("ui.budgets"))


@bp.post("/ui/budgets/overrides")
@page()
def override():
    t = scope()
    f = request.form
    data = {"scope": f.get("scope"), "agentClientId": f.get("agentClientId"), "period": f.get("period"), "extraUsd": f.get("extraUsd"),
            "hours": f.get("hours") or 24, "reason": f.get("reason")}
    out = ops.grant_override(g.actor, t, data, _corr())
    flash("success", f"Override granted: +{out['extra']} USD on the {out['period'].lower()} budget of {out['scope']} until {out['expiresAt'][:16]} UTC.")
    back = request.form.get("back") or ""
    return redirect(back if back.startswith("/ui/") else url_for("ui.budgets"))


@bp.get("/ui/requests")
@page()
def requests():
    t = scope()
    filters = {"agent": request.args.get("agent") or None, "status": request.args.get("status") or None, "model": request.args.get("model") or None}
    if filters["status"] and filters["status"] not in STATUSES:
        filters["status"] = None
    if t is None:
        return _none_chosen("ui/requests.html", p=None, filters=filters, statuses=STATUSES, base="/ui/requests")
    p = scm().queries.requests(t["tenantId"], page_no=_int("page"), size=25, **filters)
    qs = urlencode({k: v for k, v in filters.items() if v})
    return render_template("ui/requests.html", p=p, filters=filters, statuses=STATUSES, base="/ui/requests" + ("?" + qs if qs else ""), **_ctx(t))


@bp.get("/ui/requests/<request_id>")
@page()
def request_detail(request_id):
    t = scope()
    if t is None:
        return redirect(url_for("ui.requests"))
    return render_template("ui/request.html", r=scm().queries.request(t["tenantId"], request_id), **_ctx(t))


@bp.get("/ui/models")
@page()
def models():
    t = scope()
    if t is None:
        return _none_chosen("ui/models.html", models=[])
    return render_template("ui/models.html", models=scm().queries.models(t["tenantId"]), **_ctx(t))


@bp.get("/ui/routing")
@page()
def routing():
    t = scope()
    if t is None:
        return _none_chosen("ui/routing.html", policies=[])
    return render_template("ui/routing.html", policies=scm().queries.policies(t["tenantId"]), **_ctx(t))


@bp.get("/ui/tenants")
@page({"platform-admin", "platform-support"})
def tenants():
    return render_template("ui/tenants.html", tenants=scm().queries.tenants(), status=scm().sync_status())


@bp.get("/ui/me")
@page()
def me():
    claims = {k: v for k, v in g.store["claims"].items() if k not in ("jti", "sid", "session_state", "at_hash", "nonce")}
    return render_template("ui/me.html", claims=json.dumps(claims, indent=2, default=str))


@bp.get("/ui/guide")
def guide():
    return render_template("ui/guide.html")
