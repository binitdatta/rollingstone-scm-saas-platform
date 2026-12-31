"""Server-rendered UI (Flask + Jinja), same look as the other services' pages.

Sign-in: OIDC authorization code + PKCE (S256) with the confidential client scm-ai-workers-web, at the same paths Spring
Security uses (/oauth2/authorization/keycloak, /login/oauth2/code/keycloak, POST /logout). The access token is verified
like an API token (audience scm-ai-workers). The session is kept server-side (in memory: a restart signs everyone out); the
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

from .api import can_level, can_set
from .engine import STATUSES
from .errors import ApiError, NotFound
from .security import ALL_WORKERS_ROLES, READER_ROLES, Actor, AuthError

bp = Blueprint("ui", __name__)
SESSIONS: dict[str, dict] = {}
_LOCK = threading.Lock()
SESSION_IDLE_SECONDS = 8 * 3600
STATUS_NAMES = {"OPEN": "Found", "AI_WORKING": "AI is working", "WAITING_DECISION": "Needs a decision", "CARRYING_OUT": "Being carried out",
                "NEEDS_ATTENTION": "Needs attention", "CLOSED": "Closed"}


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
            except ApiError as e:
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
        t = scm().tenant(a.tenant_id)
        if t is None:
            raise ApiError(403, "TENANT_NOT_PROVISIONED", "Your tenant is not registered at ai-workers yet")
        return t
    if not a.is_staff:
        raise ApiError(403, "NO_TENANT", "Your sign-in names no tenant")
    chosen = g.store.get("tenant")
    if chosen:
        return scm().tenant(chosen)
    live = [t for t in scm().tenants() if t["status"] == "ACTIVE" and not t["platform"]]
    if live:
        g.store["tenant"] = live[0]["tenantId"]
        return scm().tenant(live[0]["tenantId"])
    return None


@bp.app_context_processor
def common():
    s = current_app.config["SCM"].settings
    store = getattr(g, "store", None)
    flash_msg = None
    if store is not None and store.get("flash"):
        flash_msg, store["flash"] = store["flash"], None
    actor = getattr(g, "actor", None)
    mine = _mine() if actor else []
    try:
        w = _worker().engine.worker if mine else None
    except (ApiError, NotFound):               # the page that says "not for your role" needs a menu too
        w = mine[0]
    return {"actor": actor, "csrf": store["csrf"] if store else "", "flash": flash_msg, "ui": s.ui_links, "settings": s,
            "current_path": request.path, "service_name": "ai-workers", "environment": s.environment,
            "can_act": bool(w) and actor.may_act(w), "can_set": can_set(actor) if actor else False, "can_level": can_level(actor) if actor else False,
            "can_audit": bool(actor) and actor.has_any(ALL_WORKERS_ROLES),        # the roles ai-audit lets in: nobody gets a link that ends in 403
            "peers": current_app.config["SCM"].peers.modes() if actor else None, "w": w, "my_workers": mine,
            "status_names": {**STATUS_NAMES, "AI_WORKING": f"{w.name} is working"} if w else STATUS_NAMES}


def _int(name: str, default: int = 0) -> int:
    try:
        return max(0, int(request.args.get(name, default)))
    except ValueError:
        return default


def _ctx(t):
    return {"scope": t, "scopes": scm().tenants() if g.actor.is_staff else []}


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
    t = scm().tenant(tid)
    if t is None or t["platform"]:
        flash("danger", "Unknown tenant")
    else:
        g.store["tenant"] = tid
    return redirect(request.referrer if _same_origin(request.referrer) else url_for("ui.dashboard"))


def _none(template: str, **kw):
    return render_template(template, scope=None, scopes=scm().tenants(), **kw)


def _mine() -> list:
    """The workers this person may see."""
    return [x.engine.worker for x in scm().workers.values() if g.actor.may_read(x.engine.worker)]


def _worker(code: str | None = None):
    """The worker this page shows: the one a case belongs to, the one named in the address or form, or the last one used."""
    codes = [w.code for w in _mine()]
    if not hasattr(g, "worker_code") or code:
        asked = code or request.values.get("worker")
        if asked and asked not in codes:
            raise ApiError(403, "FORBIDDEN", "This AI worker is not for your role") if asked in scm().workers else NotFound(f"No AI worker {asked}")
        asked = asked or (g.store.get("worker") if g.store.get("worker") in codes else codes[0])
        g.worker_code = g.store["worker"] = asked
    return scm().worker(g.worker_code)


def _of_case(tenant_id: str, case_id: str) -> dict:
    """A case page needs no worker in its address: the case says whose it is."""
    for w in _mine():
        try:
            c = scm().worker(w.code).queries.case(tenant_id, case_id)
        except NotFound:
            continue
        _worker(w.code)
        return c
    raise NotFound("No such case", "CASE_NOT_FOUND")


@bp.get("/ui/dashboard")
@page()
def dashboard():
    t = scope()
    if t is None:
        return _none("ui/dashboard.html", d=None)
    return render_template("ui/dashboard.html", d=_worker().queries.overview(t["tenantId"]), **_ctx(t))


@bp.get("/ui/cases")
@page()
def cases():
    t = scope()
    if t is None:
        return _none("ui/cases.html", p=None)
    w = _worker()
    status = request.args.get("status")
    status = status if status in STATUSES + ("ALL_OPEN",) else None
    kind = request.args.get("type") if request.args.get("type") in w.engine.worker.types else None
    f = {"status": status, "type": kind, "q": (request.args.get("q") or "")[:100] or None}
    p = w.queries.cases(t["tenantId"], status, kind, f["q"], _int("page"), 25)
    return render_template("ui/cases.html", p=p, f=f, base="/ui/cases?" + urlencode({"worker": w.engine.worker.code, **{k: v for k, v in f.items() if v}}), statuses=STATUSES,
                           types=w.engine.worker.types, **_ctx(t))


@bp.get("/ui/cases/<case_id>")
@page()
def case(case_id: str):
    t = scope()
    if t is None:
        raise NotFound("Choose a tenant first")
    return render_template("ui/case.html", c=_of_case(t["tenantId"], case_id), **_ctx(t))


def _acting():
    w = _worker()
    if not g.actor.may_act(w.engine.worker):
        raise ApiError(403, "FORBIDDEN", f"This is for the people {w.engine.worker.name} works for, AI operators and admins")
    return w


@bp.post("/ui/cases/<case_id>/<action>")
@page()
def case_action(case_id: str, action: str):
    if g.actor.tenant_id is None:
        raise ApiError(403, "FORBIDDEN", "Platform people look, they do not act")
    _of_case(g.actor.tenant_id, case_id)
    e = _acting().engine
    if action == "ask-again":
        e.ask_again(g.actor.tenant_id, case_id, g.actor)
        flash("success", f"{e.worker.name} gets the case again. This page follows it.")
    elif action == "close":
        e.close(g.actor.tenant_id, case_id, request.form.get("note"), g.actor)
        flash("success", "The case is closed with your note.")
    else:
        abort(404)
    return redirect(url_for("ui.case", case_id=case_id))


@bp.get("/ui/watch")
@page()
def watch():
    t = scope()
    if t is None:
        return _none("ui/watch.html", s=None)
    return render_template("ui/watch.html", s=_worker().queries.settings(t["tenantId"]), **_ctx(t))


@bp.post("/ui/watch")
@page()
def save_watch():
    if not can_set(g.actor):
        raise ApiError(403, "FORBIDDEN", "AI governance and tenant admins change this")
    f = request.form

    def whole(name: str):
        v = f.get(name, "").strip()
        return int(v) if v.isascii() and v.isdigit() else v

    body = {"automatic": f.get("automatic") == "true", "intervalMinutes": whole("intervalMinutes"), "dailyTaskLimit": whole("dailyTaskLimit"),
            "minUnits": f.get("minUnits", "").strip(), "version": whole("version")}
    if "watchFrom" in f and f["watchFrom"] != f.get("watchFromBefore"):      # only Kai has this field
        body["watchFrom"] = f["watchFrom"]
    _worker().engine.change_settings(g.actor.tenant_id, body, g.actor, _corr())
    flash("success", "Saved.")
    return redirect(url_for("ui.watch", worker=_worker().engine.worker.code))


@bp.post("/ui/look")
@page()
def look():
    w = _acting()
    out = w.engine.look(g.actor.tenant_id, g.actor.info(), g.actor.display)
    flash("success", f"{w.engine.worker.name} looked: {out['note']}.")
    return redirect(url_for("ui.cases", worker=w.engine.worker.code, status="ALL_OPEN"))


@bp.get("/ui/levels")
@page()
def levels():
    t = scope()
    w = scm().worker("buyer")
    if not g.actor.may_read(w.engine.worker):
        raise ApiError(403, "FORBIDDEN", "Reorder levels are for buyers, procurement managers, AI operators and admins")
    _worker("buyer")
    if t is None:
        return _none("ui/levels.html", levels=None)
    q = (request.args.get("q") or "")[:100]
    edit = w.levels.get(t["tenantId"], request.args["edit"]) if request.args.get("edit") else None
    return render_template("ui/levels.html", levels=w.levels.list(t["tenantId"], q or None), q=q, edit=edit, typed=g.store.pop("typed", None) or {}, **_ctx(t))


@bp.post("/ui/levels")
@page()
def save_level():
    if not can_level(g.actor):
        raise ApiError(403, "FORBIDDEN", "Buyers, procurement managers and tenant admins enter reorder levels")
    f, x = request.form, scm().worker("buyer").levels
    level_id = f.get("levelId")
    body = {"reorderPoint": f.get("reorderPoint", "").strip(), "targetLevel": f.get("targetLevel", "").strip(), "note": f.get("note", "").strip() or None}
    try:
        if level_id:
            version = f.get("version", "")
            r = x.change(g.actor.tenant_id, level_id, {**body, "active": f.get("active") == "true", "version": int(version) if version.isascii() and version.isdigit() else None}, g.actor, _corr())
        else:
            r = x.create(g.actor.tenant_id, {**body, "facility": f.get("facility"), "item": f.get("item")}, g.actor, _corr())
    except ApiError:
        if not level_id:                       # nobody types a form twice because of one wrong code
            g.store["typed"] = {k: f.get(k, "") for k in ("facility", "item", "reorderPoint", "targetLevel", "note")}
        raise
    flash("success", f"Saved: {r['item']} in {r['facility']}. Riley uses it at the next look.")
    return redirect(url_for("ui.levels"))


@bp.get("/ui/tenants")
@page()
def tenants():
    if not g.actor.is_staff:
        return _error_page(403, "Platform people only", "Only platform people see every tenant")
    return render_template("ui/tenants.html", tenants=scm().tenants(), status=scm().sync_status())


@bp.get("/ui/me")
@page()
def me():
    claims = {k: v for k, v in g.store["claims"].items() if k not in ("session_state", "sid", "jti")}
    return render_template("ui/me.html", claims=json.dumps(claims, indent=2, default=str))


@bp.get("/ui/guide")
@page()
def guide():
    return render_template("ui/guide.html")
