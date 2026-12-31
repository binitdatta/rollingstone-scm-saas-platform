"""Server-rendered UI (Flask + Jinja), same look as the other services' pages.

Sign-in: OIDC authorization code + PKCE (S256) with the confidential client scm-ai-audit-web, at the same paths Spring
Security uses (/oauth2/authorization/keycloak, /login/oauth2/code/keycloak, POST /logout). The access token is verified
like an API token (audience scm-ai-audit). The session is kept server-side (in memory: a restart signs everyone out); the
browser only holds a random, signed session id. Every form carries a CSRF token. No inline scripts: the
Content-Security-Policy forbids them.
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

from .api import ApiError, can_check
from .evidence import AI_SOURCES
from .integrity import IntegrityError, anchor, verify
from .queries import OUTCOMES, RUN_STATUSES, NotFound
from .security import READER_ROLES, Actor, AuthError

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
        due = store["exp"] - 30 < time.time()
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
            except (ApiError, IntegrityError) as e:
                if request.method == "POST":
                    flash("danger", f"{e.code}: {e}" + ("".join(f" {v['field']}: {v['message']}." for v in getattr(e, "violations", None) or [])))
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
            raise ApiError(403, "TENANT_NOT_PROVISIONED", "Your tenant is not registered at ai-audit yet")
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


@bp.app_context_processor
def common():
    s = current_app.config["SCM"].settings
    store = getattr(g, "store", None)
    flash_msg = None
    if store is not None and store.get("flash"):
        flash_msg, store["flash"] = store["flash"], None
    actor = getattr(g, "actor", None)
    return {"actor": actor, "csrf": store["csrf"] if store else "", "flash": flash_msg, "ui": s.ui_links, "settings": s,
            "current_path": request.path, "service_name": "ai-audit", "environment": s.environment,
            "can_check": can_check(actor) if actor else False}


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


def _none(template: str, **kw):
    return render_template(template, scope=None, scopes=scm().queries.tenants(), **kw)


@bp.get("/ui/dashboard")
@page()
def dashboard():
    t = scope()
    if t is None:
        return _none("ui/dashboard.html", d=None)
    return render_template("ui/dashboard.html", d=scm().queries.overview(t["tenantId"]), intake=scm().sync_status(), **_ctx(t))


@bp.get("/ui/runs")
@page()
def runs():
    t = scope()
    if t is None:
        return _none("ui/runs.html", p=None)
    status = request.args.get("status") or None
    if status and status not in RUN_STATUSES + ("ACTIVE",):
        status = None
    f = {"agent": request.args.get("agent") or None, "status": status, "q": request.args.get("q") or None,
         "denied": request.args.get("denied") == "true"}
    p = scm().queries.traces(t["tenantId"], f["agent"], f["status"], f["q"], f["denied"], _int("page"), 25)
    base = "/ui/runs?" + urlencode({k: ("true" if v is True else v) for k, v in f.items() if v})
    return render_template("ui/runs.html", p=p, f=f, base=base, agents=scm().queries.agents(t["tenantId"]), statuses=RUN_STATUSES, **_ctx(t))


@bp.get("/ui/runs/<run_id>")
@page()
def run(run_id: str):
    t = scope()
    if t is None:
        raise NotFound("TRACE_NOT_FOUND", "Choose a tenant first")
    return render_template("ui/run.html", r=scm().queries.trace(t["tenantId"], run_id), **_ctx(t))


@bp.get("/ui/events")
@page()
def events():
    t = scope()
    if t is None:
        return _none("ui/events.html", p=None)
    service = request.args.get("service") if request.args.get("service") in AI_SOURCES else None
    outcome = request.args.get("outcome") if request.args.get("outcome") in OUTCOMES else None
    f = {"service": service, "type": request.args.get("type") or None, "outcome": outcome, "run": request.args.get("run") or None}
    p = scm().queries.events(t["tenantId"], f["service"], f["type"], f["outcome"], f["run"], _int("page"), 50)
    base = "/ui/events?" + urlencode({k: v for k, v in f.items() if v})
    return render_template("ui/events.html", p=p, f=f, base=base, sources=AI_SOURCES, outcomes=OUTCOMES,
                           types=scm().queries.event_types(t["tenantId"]), **_ctx(t))


@bp.get("/ui/events/<event_id>")
@page()
def event(event_id: str):
    t = scope()
    if t is None:
        raise NotFound("EVENT_NOT_FOUND", "Choose a tenant first")
    e = scm().queries.event(t["tenantId"], event_id)
    return render_template("ui/event.html", e=e, evidence=json.dumps(e["evidence"], indent=2, sort_keys=True, ensure_ascii=False), **_ctx(t))


@bp.get("/ui/integrity")
@page()
def integrity():
    t = scope()
    if t is None:
        return _none("ui/integrity.html", c=None)
    return render_template("ui/integrity.html", c=scm().queries.chain(t["tenantId"]), anchorer=scm().anchorer, **_ctx(t))


@bp.post("/ui/integrity/<action>")
@page()
def integrity_action(action: str):
    t = scope()
    if t is None:
        raise ApiError(400, "TENANT_REQUIRED", "Choose a tenant first")
    if not can_check(g.actor):
        raise ApiError(403, "FORBIDDEN", "Verifying and anchoring are for auditors, security, AI governance and admins")
    s = scm()
    if action == "verify":
        out = verify(s.db, s.settings, t["tenantId"], g.actor.display, g.actor.info(), _corr())
        if out["result"] == "PASSED":
            flash("success", f"Verified: all {out['entriesChecked']} entries up to #{out['headSequence']} are as they were received "
                             f"({out['durationMs']} ms).")
        else:
            flash("danger", f"Verification FAILED: {out['issues']} issue(s). Open the check to see which entries.")
        return redirect(url_for("ui.check", check_id=out["checkId"]))
    if action == "anchor":
        out = anchor(s.db, s.settings, t["tenantId"], g.actor.display, g.actor.info(), _corr())
        flash("success", f"Anchored entry #{out['sequence']} ({out['entriesSinceLastAnchor']} new since the last anchor). "
                         "The anchor is on its way to audit-service as an outside witness.")
        return redirect(url_for("ui.integrity"))
    abort(404)


@bp.get("/ui/checks/<check_id>")
@page()
def check(check_id: str):
    t = scope()
    if t is None:
        raise NotFound("CHECK_NOT_FOUND", "Choose a tenant first")
    return render_template("ui/check.html", x=scm().queries.check(t["tenantId"], check_id), **_ctx(t))


@bp.get("/ui/tenants")
@page()
def tenants():
    if not g.actor.is_staff:
        return _error_page(403, "Platform people only", "Only platform people see every tenant")
    return render_template("ui/tenants.html", tenants=scm().queries.tenants(), status=scm().sync_status())


@bp.get("/ui/me")
@page()
def me():
    claims = {k: v for k, v in g.store["claims"].items() if k not in ("session_state", "sid", "jti")}
    return render_template("ui/me.html", claims=json.dumps(claims, indent=2, default=str))


@bp.get("/ui/guide")
@page()
def guide():
    return render_template("ui/guide.html")
