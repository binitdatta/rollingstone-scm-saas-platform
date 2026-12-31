"""Server-rendered UI (Flask + Jinja), same look as the Java services' Thymeleaf pages.

Sign-in: OIDC authorization code + PKCE (S256) with the confidential client scm-mcp-gateway-web, at the same paths
Spring Security uses (/oauth2/authorization/keycloak, /login/oauth2/code/keycloak, POST /logout). The access token is
verified like an API token (audience scm-mcp-gateway); the session is kept server-side (in memory: a restart signs
everyone out) and the browser only holds a random, signed session id. Every form carries a CSRF token. No inline
scripts: the Content-Security-Policy forbids them.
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

from .gateway import ProposalStateError, withdraw_proposal
from .governance import ApiError
from .queries import NotFound
from .security import GOVERNOR_ROLES, OPERATOR_ROLES, READER_ROLES, Actor, AuthError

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
    except (httpx.HTTPError, AuthError, ValueError):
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
    if request.path.startswith(("/api/", "/mcp/", "/actuator", "/.well-known/", "/css/", "/img/")):
        return
    sid = session.get("sid")
    store = _store(sid) if sid else None
    if store and store.get("claims"):
        due = store["exp"] - 20 < time.time()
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
                    flash("danger", f"{e.code}: {e}" + ("".join(f" {v['field']} {v['message']}." for v in e.violations or [])))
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
            raise ApiError(403, "TENANT_NOT_PROVISIONED", "Your tenant is not registered at the MCP gateway yet")
        return t
    if not a.is_staff:
        raise ApiError(403, "NO_TENANT", "Your sign-in names no tenant")
    chosen = g.store.get("tenant")
    if chosen:
        return scm().queries.tenant(chosen)
    live = [t for t in scm().queries.tenants() if t["status"] == "ACTIVE" and t["tenantCode"] != "PLATFORM"]
    if live:
        g.store["tenant"] = live[0]["tenantId"]
        return scm().queries.tenant(live[0]["tenantId"])
    return None


def can_change() -> bool:
    a = g.actor
    return a.has_any(GOVERNOR_ROLES) and (not a.is_staff or "platform-admin" in a.roles)


def can_withdraw() -> bool:
    a = g.actor
    return a.has_any(OPERATOR_ROLES) and (not a.is_staff or "platform-admin" in a.roles)


@bp.app_context_processor
def common():
    s = current_app.config["SCM"].settings
    store = getattr(g, "store", None)
    flash_msg = None
    if store is not None and store.get("flash"):
        flash_msg, store["flash"] = store["flash"], None
    return {"actor": getattr(g, "actor", None), "csrf": store["csrf"] if store else "", "flash": flash_msg, "ui": s.ui_links,
            "settings": s, "current_path": request.path, "service_name": "mcp-gateway", "environment": s.environment,
            "can_change": can_change() if getattr(g, "actor", None) else False,
            "can_withdraw": can_withdraw() if getattr(g, "actor", None) else False}


def _int(name: str, default: int = 0) -> int:
    try:
        return max(0, int(request.args.get(name, default)))
    except ValueError:
        return default


def _scope_or_pick(template: str, **extra):
    t = scope()
    if t is None:
        return render_template(template, scope=None, scopes=scm().queries.tenants(), **extra)
    return t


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
    if scm().queries.tenant(tid) is None:
        flash("danger", "Unknown tenant")
    else:
        g.store["tenant"] = tid
    return redirect(request.referrer if _same_origin(request.referrer) else url_for("ui.dashboard"))


def _ctx(t):
    return {"scope": t, "scopes": scm().queries.tenants() if g.actor.is_staff else []}


@bp.get("/ui/dashboard")
@page()
def dashboard():
    t = scope()
    if t is None:
        return render_template("ui/dashboard.html", scope=None, scopes=scm().queries.tenants(), d=None)
    return render_template("ui/dashboard.html", d=scm().queries.dashboard(t["tenantId"], scm().live_health()),
                           endpoints={c: f"{scm().settings.public_url}/mcp/{c}" for c in ("inventory", "orders", "procurement", "warehouse")}, **_ctx(t))


@bp.get("/ui/servers")
@page()
def servers():
    t = scope()
    if t is None:
        return redirect(url_for("ui.dashboard"))
    return render_template("ui/servers.html", servers=scm().queries.servers(t["tenantId"], scm().live_health()), **_ctx(t))


@bp.get("/ui/servers/<code>")
@page()
def server(code):
    t = scope()
    if t is None:
        return redirect(url_for("ui.dashboard"))
    return render_template("ui/server.html", s=scm().queries.server(t["tenantId"], code, scm().live_health()), **_ctx(t))


@bp.get("/ui/servers/<code>/tools/<name>")
@page()
def tool(code, name):
    t = scope()
    if t is None:
        return redirect(url_for("ui.dashboard"))
    tool_ = scm().queries.tool(t["tenantId"], code, name)
    return render_template("ui/tool.html", t=tool_, schema=json.dumps(tool_["inputSchema"], indent=2),
                           calls=scm().queries.tool_calls(t["tenantId"], server=code, tool=name, size=10)["content"], **_ctx(t))


@bp.post("/ui/servers/<code>/tools/<name>/policy")
@page(GOVERNOR_ROLES)
def tool_policy(code, name):
    t = scope()
    try:
        body = {"timeoutSeconds": int(request.form.get("timeoutSeconds", "")), "maxResultBytes": int(request.form.get("maxResultBytes", "")),
                "rowVersion": request.form.get("rowVersion")}
    except ValueError:
        raise ApiError(400, "VALIDATION_FAILED", "Timeout and size must be whole numbers")
    scm().governance.set_policy(t["tenantId"], g.actor, code, name, body, _corr())
    flash("success", f"Policy of {code}.{name} saved.")
    return redirect(url_for("ui.tool", code=code, name=name))


@bp.post("/ui/servers/<code>/tools/<name>/<action>")
@page(GOVERNOR_ROLES)
def tool_switch(code, name, action):
    if action not in ("enable", "disable"):
        abort(404)
    t = scope()
    scm().governance.set_enabled(t["tenantId"], g.actor, code, name, action == "enable",
                                 {"reason": request.form.get("reason"), "rowVersion": request.form.get("rowVersion")}, _corr())
    flash("success", f"{code}.{name} switched {'on' if action == 'enable' else 'off'}.")
    return redirect(url_for("ui.tool", code=code, name=name))


@bp.get("/ui/grants")
@page()
def grants():
    t = scope()
    if t is None:
        return redirect(url_for("ui.dashboard"))
    status = request.args.get("status") or "ACTIVE"
    if status not in ("ACTIVE", "REVOKED", "EXPIRED", "ALL"):
        status = "ACTIVE"
    f = {"agent": request.args.get("agent") or None, "server": request.args.get("server") or None, "tool": request.args.get("tool") or None}
    p = scm().queries.grants(t["tenantId"], status=None if status == "ALL" else status, page=_int("page"), size=25, **f)
    tools = [(s["serverCode"], x["name"]) for s in scm().queries.servers(t["tenantId"]) for x in scm().queries.tools(t["tenantId"], s["serverCode"])]
    return render_template("ui/grants.html", p=p, status=status, f=f, tools=tools, agents=scm().queries.agents(t["tenantId"]),
                           base=url_for("ui.grants", status=status, **{k: v for k, v in f.items() if v}), **_ctx(t))


@bp.post("/ui/grants")
@page(GOVERNOR_ROLES)
def grant_create():
    t = scope()
    server_, _, tool_ = (request.form.get("tool") or "").partition(".")
    until = request.form.get("validUntil") or None
    body = {"agentClientId": request.form.get("agentClientId", "").strip(), "server": server_, "tool": tool_,
            "validUntil": (until + ":00Z") if until and len(until) == 16 else until}
    g_ = scm().governance.create_grant(t["tenantId"], g.actor, body, _corr())
    flash("success", f"Grant {g_['id']}: {g_['agentClientId']} may call {g_['server']}.{g_['tool']}.")
    return redirect(request.referrer if _same_origin(request.referrer) else url_for("ui.grants"))


@bp.post("/ui/grants/<int:grant_id>/revoke")
@page(GOVERNOR_ROLES)
def grant_revoke(grant_id):
    t = scope()
    g_ = scm().governance.revoke_grant(t["tenantId"], g.actor, grant_id, {"reason": request.form.get("reason"),
                                                                          "rowVersion": request.form.get("rowVersion")}, _corr())
    flash("success", f"Grant {grant_id} revoked: {g_['agentClientId']} can no longer call {g_['server']}.{g_['tool']}.")
    return redirect(request.referrer if _same_origin(request.referrer) else url_for("ui.grants"))


@bp.get("/ui/agents")
@page()
def agents():
    t = scope()
    if t is None:
        return redirect(url_for("ui.dashboard"))
    return render_template("ui/agents.html", agents=scm().queries.agents(t["tenantId"]), **_ctx(t))


CALL_STATUSES = ["SUCCEEDED", "PROPOSED", "FAILED", "DENIED", "DUPLICATE", "AUTHORIZED"]


@bp.get("/ui/tool-calls")
@page()
def tool_calls():
    t = scope()
    if t is None:
        return redirect(url_for("ui.dashboard"))
    f = {k: (request.args.get(k) or None) for k in ("status", "agent", "server", "tool")}
    if f["status"] not in CALL_STATUSES:
        f["status"] = None
    p = scm().queries.tool_calls(t["tenantId"], page=_int("page"), size=25, **f)
    return render_template("ui/tool_calls.html", p=p, f=f, statuses=CALL_STATUSES, agents=scm().queries.agents(t["tenantId"]),
                           base=url_for("ui.tool_calls", **{k: v for k, v in f.items() if v}), **_ctx(t))


@bp.get("/ui/tool-calls/<invocation_id>")
@page()
def tool_call(invocation_id):
    t = scope()
    if t is None:
        return redirect(url_for("ui.dashboard"))
    c = scm().queries.tool_call(t["tenantId"], invocation_id)
    return render_template("ui/tool_call.html", c=c, args=json.dumps(c["arguments"], indent=2, default=str), **_ctx(t))


PROPOSAL_STATUSES = ["PENDING_APPROVAL", "APPROVED", "REJECTED", "EXPIRED", "WITHDRAWN", "EXECUTED", "FAILED"]


@bp.get("/ui/proposals")
@page()
def proposals():
    t = scope()
    if t is None:
        return redirect(url_for("ui.dashboard"))
    status = request.args.get("status") or None
    if status not in PROPOSAL_STATUSES:
        status = None
    agent = request.args.get("agent") or None
    p = scm().queries.proposals(t["tenantId"], status=status, agent=agent, page=_int("page"), size=25)
    return render_template("ui/proposals.html", p=p, status=status, agent=agent, statuses=PROPOSAL_STATUSES,
                           base=url_for("ui.proposals", **{k: v for k, v in {"status": status, "agent": agent}.items() if v}), **_ctx(t))


@bp.get("/ui/proposals/<proposal_id>")
@page()
def proposal(proposal_id):
    t = scope()
    if t is None:
        return redirect(url_for("ui.dashboard"))
    p = scm().queries.proposal(t["tenantId"], proposal_id)
    return render_template("ui/proposal.html", p=p, payload=json.dumps(p["payload"], indent=2, default=str), **_ctx(t))


@bp.post("/ui/proposals/<proposal_id>/withdraw")
@page(OPERATOR_ROLES)
def proposal_withdraw(proposal_id):
    t = scope()
    if not can_withdraw():
        raise ApiError(403, "FORBIDDEN", "Platform support reads; it does not withdraw proposals")
    note = (request.form.get("reason") or "").strip()
    if len(note) < 3:
        raise ApiError(400, "VALIDATION_FAILED", "Give a reason (3-500 characters) to withdraw a proposal")
    try:
        withdraw_proposal(scm().db, t["tenantId"], proposal_id, g.actor, note[:500])
    except ProposalStateError as e:
        raise ApiError(e.status, e.code, str(e))
    flash("success", "Proposal withdrawn. Nothing was changed in the domain service.")
    return redirect(url_for("ui.proposal", proposal_id=proposal_id))


@bp.get("/ui/tenants")
@page()
def tenants():
    if not g.actor.is_staff:
        return _error_page(403, "Platform staff only", "Only platform staff see every tenant")
    return render_template("ui/tenants.html", tenants=scm().queries.tenants(), status=scm().sync_status())


@bp.get("/ui/me")
@page()
def me():
    claims = {k: v for k, v in g.store["claims"].items() if k not in ("session_state", "sid", "jti")}
    return render_template("ui/me.html", claims=json.dumps(claims, indent=2, default=str))


@bp.get("/ui/guide")
@page()
def guide():
    return render_template("ui/guide.html", public_url=scm().settings.public_url, issuer=scm().settings.issuer)


def _corr() -> str:
    return secrets.token_hex(8)
