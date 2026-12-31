"""Server-rendered UI (Flask + Jinja), same look as the Java services' Thymeleaf pages and mcp-gateway's UI.

Sign-in: OIDC authorization code + PKCE (S256) with the confidential client scm-approval-inbox-web, at the same paths
Spring Security uses (/oauth2/authorization/keycloak, /login/oauth2/code/keycloak, POST /logout). The access token is
verified like an API token (audience scm-approval-inbox). The session is kept server-side (in memory: a restart signs
everyone out); the browser only holds a random, signed session id. Unlike mcp-gateway, the session keeps the access
token itself: an approval that completes a request is carried out with it (token exchange), so the domain service
sees the approving person. Every form carries a CSRF token. No inline scripts: the Content-Security-Policy forbids them.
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

from .api import ApiError
from .inbox import InboxError
from .policies import ACTIONS, RISK_TIERS, PolicyError
from .queries import STATUSES, NotFound
from .security import APPROVER_ROLES, GOVERNOR_ROLES, READER_ROLES, Actor, AuthError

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


def _end_session() -> None:
    with _LOCK:
        SESSIONS.pop(session.get("sid"), None)
    session.clear()
    g.actor = g.store = None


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
        # 60 s of margin: an approval exchanges this token and then calls the domain service with the new one.
        due = store["exp"] - 60 < time.time()
        if (due and not _refresh(store)) or (not due and request.method == "GET" and _ended(store)):
            _end_session()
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
    return v if v and v.startswith("/ui/") and "//" not in v and "\\" not in v else "/ui/inbox"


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
            except (ApiError, InboxError, PolicyError) as e:
                if request.method == "POST":
                    flash("danger", f"{e.code}: {e}" + ("".join(f" {v['field']}: {v['message']}." for v in e.violations or [])))
                    return redirect(request.referrer if _same_origin(request.referrer) else url_for("ui.inbox"))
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
            raise ApiError(403, "TENANT_NOT_PROVISIONED", "Your tenant is not registered at the approval inbox yet")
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
            "current_path": request.path, "service_name": "approval-inbox", "environment": s.environment,
            "can_change": can_change() if actor else False,
            # the roles mcp-gateway lets in: nobody gets a link that ends in 403
            "can_gateway": bool(actor) and actor.has_any(READER_ROLES - APPROVER_ROLES),
            "actions": ACTIONS}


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


@bp.get("/ui/dashboard")
@page()
def dashboard():
    t = scope()
    if t is None:
        return render_template("ui/dashboard.html", scope=None, scopes=scm().queries.tenants(), d=None)
    d = scm().queries.dashboard(t["tenantId"], g.actor.subject, set(g.actor.roles) if g.actor.tenant_id else set())
    return render_template("ui/dashboard.html", d=d, targets=scm().live_health(), metrics=scm().queries.metrics(t["tenantId"], 168), **_ctx(t))


@bp.get("/ui/inbox")
@page()
def inbox():
    t = scope()
    if t is None:
        return redirect(url_for("ui.dashboard"))
    if g.actor.tenant_id is None:
        flash("info", "Platform staff have no inbox of their own: these are the tenant's pending requests.")
        return redirect(url_for("ui.requests", status="PENDING"))
    p = scm().queries.requests(t["tenantId"], queue_for=(g.actor.subject, set(g.actor.roles)), page_no=_int("page"), size=25)
    stages = [(pol, s) for pol in scm().queries.policies(t["tenantId"]) for s in pol["stages"] if g.actor.has_any(set(s["roles"]))]
    return render_template("ui/inbox.html", p=p, stages=stages, base=url_for("ui.inbox"), **_ctx(t))


@bp.get("/ui/requests")
@page()
def requests():
    t = scope()
    if t is None:
        return redirect(url_for("ui.dashboard"))
    f = {"status": request.args.get("status") or None, "commandType": request.args.get("commandType") or None,
         "agent": request.args.get("agent") or None}
    if f["status"] not in STATUSES:
        f["status"] = None
    if f["commandType"] not in ACTIONS:
        f["commandType"] = None
    p = scm().queries.requests(t["tenantId"], status=f["status"], command=f["commandType"], agent=f["agent"], page_no=_int("page"), size=25)
    return render_template("ui/requests.html", p=p, f=f, statuses=STATUSES, base=url_for("ui.requests", **{k: v for k, v in f.items() if v}),
                           **_ctx(t))


def _decision_rights(r: dict) -> dict:
    """What the signed-in person may do on this request, with the reason when not."""
    a = g.actor
    out = {"decide": False, "retry": False, "comment": a.tenant_id is not None, "why": None}
    if a.tenant_id is None:
        out["why"] = "Platform staff read the inbox; the tenant's own people decide."
        return out
    if r["status"] == "PENDING":
        stage = r["currentStage"]
        if a.subject in r["decidedBy"]:
            out["why"] = "You already decided this request; another person decides the rest."
        elif not a.has_any(set(stage["roles"])):
            out["why"] = f"Stage {stage['sequenceNo']} ({stage['name']}) is decided by: " + ", ".join(stage["roles"]) + "."
        else:
            out["decide"] = True
    elif r["status"] in ("APPROVED", "EXECUTION_FAILED"):
        last = r["stages"][-1]
        out["retry"] = a.has_any(set(last["roles"]))
        if not out["retry"]:
            out["why"] = f"Retrying needs a role of the last stage ({last['name']}): " + ", ".join(last["roles"]) + "."
    return out


@bp.get("/ui/requests/<approval_id>")
@page()
def request_detail(approval_id):
    t = scope()
    if t is None:
        return redirect(url_for("ui.dashboard"))
    r = scm().queries.request(t["tenantId"], approval_id)
    intended = (r["payload"] or {}).get("intendedCall") or {}
    facts = {k: v for k, v in (r["payload"] or {}).items() if k != "intendedCall"}
    return render_template("ui/request.html", r=r, rights=_decision_rights(r), intended=intended,
                           intended_body=json.dumps(intended.get("body"), indent=2, default=str),
                           facts=json.dumps(facts, indent=2, default=str), **_ctx(t))


@bp.get("/ui/proposals/<proposal_id>")
@page()
def by_proposal(proposal_id):
    t = scope()
    if t is None:
        return redirect(url_for("ui.dashboard"))
    return redirect(url_for("ui.request_detail", approval_id=scm().queries.by_proposal(t["tenantId"], proposal_id)))


def _outcome_flash(out: dict, verb: str):
    status = out.get("status")
    if status == "EXECUTED":
        flash("success", f"{verb} and carried out as you: {out.get('resultRef')}.")
    elif status == "EXECUTION_FAILED":
        flash("danger", f"{verb}, but the service did not do it: {out.get('reason')} {out.get('detail') or ''} "
                        "Fix the cause and press Retry.")
    elif status == "REJECTED":
        flash("success", "Rejected. Nothing was changed; the agent's proposal is closed.")
    else:
        flash("success", f"{verb}. The request waits for the next approval.")


@bp.post("/ui/requests/<approval_id>/<decision>")
@page()
def decide(approval_id, decision):
    if decision not in ("approve", "reject", "retry", "comment"):
        abort(404)
    t = scope()
    if g.actor.tenant_id is None:
        raise ApiError(403, "FORBIDDEN", "Platform staff read the inbox; the tenant's own people decide")
    if decision == "comment":
        scm().inbox.comment(t["tenantId"], approval_id, g.actor, request.form.get("comment", ""), _corr())
        flash("success", "Comment added.")
    elif not _refresh(g.store):
        # Signed out in another service: Keycloak ended the session, this page does not know it yet. Ask before the
        # decision is recorded; afterwards the approval would stand while carrying it out is refused.
        _end_session()
        return _page_expired()
    elif decision == "retry":
        _outcome_flash(scm().inbox.retry(t["tenantId"], approval_id, g.actor, g.store.get("access_token"), _corr()), "Retried")
    else:
        out = scm().inbox.decide(t["tenantId"], approval_id, g.actor, g.store.get("access_token"), decision.upper(),
                                 request.form.get("justification"), request.form.get("actionHash"), _corr())
        _outcome_flash(out, "Approved")
    return redirect(url_for("ui.request_detail", approval_id=approval_id))


@bp.get("/ui/policies")
@page()
def policies():
    t = scope()
    if t is None:
        return redirect(url_for("ui.dashboard"))
    return render_template("ui/policies.html", policies=scm().queries.policies(t["tenantId"]), **_ctx(t))


@bp.get("/ui/policies/<code>")
@page()
def policy(code):
    t = scope()
    if t is None:
        return redirect(url_for("ui.dashboard"))
    p = scm().queries.policy(t["tenantId"], code)
    rows = p["stages"] + [{"sequenceNo": len(p["stages"]) + i + 1, "name": "", "roles": [], "quorum": 1} for i in range(5 - len(p["stages"]))]
    return render_template("ui/policy.html", p=p, rows=rows, tiers=RISK_TIERS, **_ctx(t))


@bp.post("/ui/policies/<code>")
@page(GOVERNOR_ROLES)
def policy_edit(code):
    t = scope()
    if not can_change():
        raise ApiError(403, "FORBIDDEN", "Platform support reads; it does not change tenants' approval policies")
    stages = []
    for i in range(5):
        name = (request.form.get(f"stageName{i}") or "").strip()
        roles = (request.form.get(f"stageRoles{i}") or "").strip()
        if not name and not roles:
            continue
        stages.append({"name": name, "roles": roles, "quorum": request.form.get(f"stageQuorum{i}") or "1"})
    try:
        timeout = int(float(request.form.get("timeoutHours", "72")) * 3600)
    except ValueError:
        raise ApiError(400, "VALIDATION_FAILED", "The timeout must be a number of hours")
    body = {"name": request.form.get("name"), "riskTier": request.form.get("riskTier"), "minMagnitude": request.form.get("minMagnitude"),
            "timeoutSeconds": timeout, "stages": stages, "rowVersion": request.form.get("rowVersion")}
    version = scm().inbox.edit_policy(t["tenantId"], code, body, g.actor, _corr())
    flash("success", f"Policy {code} saved as version {version}. Requests already open keep the version they started with.")
    return redirect(url_for("ui.policy", code=code))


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
    t = scope() if (g.actor.tenant_id or g.actor.is_staff) else None
    stages = [(pol, s) for pol in scm().queries.policies(t["tenantId"]) for s in pol["stages"]] if t else []
    return render_template("ui/me.html", claims=json.dumps(claims, indent=2, default=str), stages=stages)


@bp.get("/ui/guide")
@page()
def guide():
    return render_template("ui/guide.html", public_url=scm().settings.public_url, issuer=scm().settings.issuer)
