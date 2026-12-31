"""Server-rendered UI (Flask + Jinja), same look as the Java services' Thymeleaf pages and the other Phase 2 UIs.

Sign-in: OIDC authorization code + PKCE (S256) with the confidential client scm-agent-runtime-web, at the same paths
Spring Security uses (/oauth2/authorization/keycloak, /login/oauth2/code/keycloak, POST /logout). The access token is
verified like an API token (audience scm-agent-runtime). The session is kept server-side (in memory: a restart signs
everyone out); the browser only holds a random, signed session id. Every form carries a CSRF token. No inline scripts:
the Content-Security-Policy forbids them; the live view is static/js/run-live.js, which polls /ui/runs/<id>/live.json.

Pages: overview (the AI employees, what they are doing, what waits for a person), AI employees (each one's job, tools,
colleagues, instructions and versions; governors pause, resume and change them), schedules (an employee starts a set
task by itself at set times; governors create, change, switch on and off, and run them now), the chat with one employee (give it a
task, see your earlier tasks and its answers), runs, and the live view of one run (Claude's reasoning, every tool call,
the proposal and the person's decision, the colleague it asked, the final answer).
"""
from __future__ import annotations

import base64
import hashlib
import secrets
import threading
import time
import uuid
from functools import wraps
from urllib.parse import urlencode

import httpx
from flask import Blueprint, abort, current_app, g, jsonify, redirect, render_template, request, session, url_for

from . import api as ops
from .errors import ApiError, NotFound
from .queries import STATUSES
from .schedules import COMMON_ZONES
from .security import READER_ROLES, Actor, AuthError

bp = Blueprint("ui", __name__)


@bp.app_template_filter("reflow")
def reflow(text: str | None) -> str:
    """Instructions are stored wrapped at a fixed width: join those lines for display, keeping blank lines and "- " bullets."""
    import re
    return re.sub(r"(?<=[^\n])[ \t]*\n(?!\n|[ \t]*- )[ \t]*", " ", (text or "").strip())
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
    if request.path.startswith(("/api/", "/actuator", "/css/", "/img/", "/js/")):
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
    """The tenant this page shows: the user's own, or the one platform staff picked (the first active one until they pick)."""
    a = g.actor
    if a.tenant_id:
        t = scm().registry.tenant(a.tenant_id)
        if t is None:
            raise ApiError(403, "TENANT_NOT_PROVISIONED", "Your tenant is not registered at the agent runtime yet")
        return t
    if not a.is_staff:
        raise ApiError(403, "NO_TENANT", "Your sign-in names no tenant")
    chosen = g.store.get("tenant")
    if chosen and scm().registry.tenant(chosen):
        return scm().registry.tenant(chosen)
    live = [t for t in scm().registry.tenants() if t["status"] == "ACTIVE" and not t["platform"]]
    if live:
        g.store["tenant"] = live[0]["tenantId"]
        return live[0]
    return None


@bp.app_context_processor
def common():
    s = current_app.config["SCM"].settings
    store = getattr(g, "store", None)
    flash_msg = None
    if store is not None and store.get("flash"):
        flash_msg, store["flash"] = store["flash"], None
    actor = getattr(g, "actor", None)
    peers = scm().peers() if actor else {}
    return {"actor": actor, "csrf": store["csrf"] if store else "", "flash": flash_msg, "ui": s.ui_links, "settings": s,
            "current_path": request.path, "service_name": "agent-runtime", "environment": s.environment,
            "can_govern": ops.can_govern(actor) if actor else False, "peers": peers}


def _int(name: str, default: int = 0) -> int:
    try:
        return max(0, int(request.args.get(name, default)))
    except ValueError:
        return default


def _base(t, **kw):
    return dict(scope=t, scopes=scm().registry.tenants() if g.actor.is_staff else [], **kw)


def _back(default: str):
    return redirect(request.referrer if _same_origin(request.referrer) else default)


# ---------------------------------------------------------------------- pages
@bp.get("/")
def index():
    if g.actor is not None:
        return redirect(url_for("ui.dashboard"))
    return render_template("index.html")


@bp.post("/ui/scope")
@page()
def choose_scope():
    if not g.actor.is_staff:
        abort(403)
    tid = request.form.get("tenantId", "")
    if scm().registry.tenant(tid):
        g.store["tenant"] = tid
    return _back(url_for("ui.dashboard"))


@bp.get("/ui/dashboard")
@page()
def dashboard():
    t = scope()
    d = scm().queries.overview(t["tenantId"]) if t else None
    if d:
        for a in d["agents"]:
            p = scm().registry.profile(t["tenantId"], a["code"])
            a["mayGiveTasks"] = ops.can_assign(g.actor, p)
    return render_template("ui/dashboard.html", **_base(t, d=d))


@bp.get("/ui/agents")
@page()
def agents():
    t = scope()
    cards = []
    if t:
        for p in scm().registry.profiles(t["tenantId"]):
            cards.append(dict(p.card(), mayGiveTasks=ops.can_assign(g.actor, p)))
    return render_template("ui/agents.html", **_base(t, agents=cards))


@bp.get("/ui/agents/<code>")
@page()
def agent(code: str):
    t = scope()
    if not t:
        raise NotFound("Choose a tenant first")
    d = scm().registry.detail(t["tenantId"], code)
    p = scm().registry.require(t["tenantId"], code)
    d["mayGiveTasks"] = ops.can_assign(g.actor, p)
    runs = scm().queries.runs(t["tenantId"], agent=code, size=10)["content"]
    names = {x.code: x for x in scm().registry.profiles(t["tenantId"])}
    return render_template("ui/agent.html", **_base(t, a=d, runs=runs, names=names, schedules=scm().schedules.list(t["tenantId"], code)))


@bp.post("/ui/agents/<code>/pause")
@page()
def agent_pause(code: str):
    t = scope()
    ops.require_govern(g.actor)
    scm().registry.set_active(t["tenantId"], code, False, g.actor, str(uuid.uuid4()), request.form.get("reason", ""),
                              _opt_int(request.form.get("rowVersion")))
    flash("success", f"{code} is paused: it takes no new tasks. Runs already going finish.")
    return redirect(url_for("ui.agent", code=code))


@bp.post("/ui/agents/<code>/resume")
@page()
def agent_resume(code: str):
    t = scope()
    ops.require_govern(g.actor)
    scm().registry.set_active(t["tenantId"], code, True, g.actor, str(uuid.uuid4()), request.form.get("reason", ""),
                              _opt_int(request.form.get("rowVersion")))
    flash("success", f"{code} is active again and takes tasks.")
    return redirect(url_for("ui.agent", code=code))


@bp.post("/ui/agents/<code>/change")
@page()
def agent_change(code: str):
    t = scope()
    ops.require_govern(g.actor)
    f = request.form
    body = {"instructions": f.get("instructions", ""), "effort": f.get("effort", ""), "maxSteps": f.get("maxSteps", ""),
            "maxRuntimeSeconds": f.get("maxRuntimeSeconds", ""), "maxParallelRuns": f.get("maxParallelRuns", ""), "reason": f.get("reason", ""),
            "rowVersion": f.get("rowVersion") or None}
    card = scm().registry.change(t["tenantId"], code, g.actor, str(uuid.uuid4()), body)
    flash("success", f"Version {card['version']} of {card['name']} is deployed. New tasks use it; runs already going keep their version.")
    return redirect(url_for("ui.agent", code=code))


@bp.post("/ui/agents/<code>/identity-check")
@page()
def agent_identity(code: str):
    t = scope()
    out = ops.check_identity(g.actor, t["tenantId"], code)
    if out["status"] == "HEALTHY":
        flash("success", f"{out['clientId']}: Keycloak gives it a token with both gateway audiences, the ai-agent role and its tenant.")
    else:
        flash("danger", f"{out['clientId']}: {out['status']}. " + " ".join(out["problems"]))
    return redirect(url_for("ui.agent", code=code))


# ---------------------------------------------------------------------- schedules
def _schedule_form(f) -> dict:
    return {k: f.get(k, "") for k in ("name", "task", "frequency", "intervalMinutes", "atMinute", "atTime", "timeZone", "reason")} | {
        "rowVersion": f.get("rowVersion") or None}


@bp.get("/ui/schedules")
@page()
def schedules():
    t = scope()
    items = scm().schedules.list(t["tenantId"]) if t else []
    agents_ = scm().registry.profiles(t["tenantId"]) if t else []
    return render_template("ui/schedules.html", **_base(t, items=items, agents=agents_, zones=COMMON_ZONES))


@bp.post("/ui/schedules")
@page()
def schedule_create():
    t = scope()
    ops.require_govern(g.actor)
    body = _schedule_form(request.form) | {"enabled": request.form.get("enabled") == "on"}
    out = scm().schedules.create(t["tenantId"], request.form.get("agent", ""), g.actor, str(uuid.uuid4()), body)
    flash("success", f"Schedule '{out['name']}' for {out['agent']['name']} is created and {'on: next run ' + out['nextRunLocal'] if out['enabled'] else 'off'}.")
    return redirect(url_for("ui.schedule", schedule_id=out["scheduleId"]))


@bp.get("/ui/schedules/<schedule_id>")
@page()
def schedule(schedule_id: str):
    t = scope()
    if not t:
        raise NotFound("Choose a tenant first")
    return render_template("ui/schedule.html", **_base(t, s=scm().schedules.get(t["tenantId"], schedule_id), zones=COMMON_ZONES))


@bp.post("/ui/schedules/<schedule_id>/change")
@page()
def schedule_change(schedule_id: str):
    t = scope()
    ops.require_govern(g.actor)
    out = scm().schedules.change(t["tenantId"], schedule_id, g.actor, str(uuid.uuid4()), _schedule_form(request.form))
    flash("success", f"Saved. {out['when']}" + (f"; next run {out['nextRunLocal']}." if out["enabled"] else "; it is switched off."))
    return redirect(url_for("ui.schedule", schedule_id=schedule_id))


@bp.post("/ui/schedules/<schedule_id>/<action>")
@page()
def schedule_action(schedule_id: str, action: str):
    t = scope()
    ops.require_govern(g.actor)
    s = scm().schedules
    f = _schedule_form(request.form)
    corr = str(uuid.uuid4())
    if action in ("enable", "disable"):
        out = s.set_enabled(t["tenantId"], schedule_id, action == "enable", g.actor, corr, f)
        flash("success", f"Switched on: next run {out['nextRunLocal']}." if out["enabled"] else "Switched off: it does not run until someone switches it on.")
    elif action == "archive":
        s.archive(t["tenantId"], schedule_id, g.actor, corr, f)
        flash("info", "Archived: it no longer runs. Its history stays.")
    elif action == "run-now":
        out = s.run_now(t["tenantId"], schedule_id, g.actor, corr)
        return redirect(url_for("ui.run", run_id=out["runId"]))
    else:
        abort(404)
    return redirect(url_for("ui.schedule", schedule_id=schedule_id))


def _opt_int(v) -> int | None:
    try:
        return int(v) if v not in (None, "") else None
    except ValueError:
        return None


@bp.get("/ui/chat/<code>")
@page()
def chat(code: str):
    t = scope()
    if not t:
        raise NotFound("Choose a tenant first")
    p = scm().registry.require(t["tenantId"], code)
    convo = scm().queries.conversation(t["tenantId"], code, g.actor.display)
    others = [x.card() for x in scm().registry.profiles(t["tenantId"]) if x.code != code]
    acme = t["tenantCode"] == "ACME"           # the suggested tasks use codes from the ACME demo data
    simulated = (scm().peers().get("llmGateway") or {}).get("providerMode") != "LIVE"
    return render_template("ui/chat.html", **_base(t, a=dict(p.card(), mayGiveTasks=ops.can_assign(g.actor, p)), convo=convo, others=others,
                                                   examples=EXAMPLES.get(code, []) if acme else [],
                                                   scripted=scripted_demos(code) if acme and simulated else []))


@bp.post("/ui/chat/<code>")
@page()
def chat_send(code: str):
    t = scope()
    if not t:
        raise NotFound("Choose a tenant first")
    out = ops.give_task(g.actor, t["tenantId"], code, request.form.get("task", ""), str(uuid.uuid4()))
    return redirect(url_for("ui.run", run_id=out["runId"]))


@bp.get("/ui/runs")
@page()
def runs():
    t = scope()
    agent_f = request.args.get("agent") or None
    status_f = request.args.get("status") or None
    mine = request.args.get("mine") == "1"
    p = scm().queries.runs(t["tenantId"], agent_f, status_f, g.actor.display if mine else None, False, _int("page"), 20) if t else None
    names = scm().registry.profiles(t["tenantId"]) if t else []
    q = "&".join(f"{k}={v}" for k, v in (("agent", agent_f), ("status", status_f), ("mine", "1" if mine else None)) if v)
    return render_template("ui/runs.html", **_base(t, p=p, agents=names, statuses=STATUSES, agent_f=agent_f, status_f=status_f, mine=mine,
                                                   base="/ui/runs" + ("?" + q if q else "")))


@bp.get("/ui/runs/<run_id>")
@page()
def run(run_id: str):
    t = scope()
    if not t:
        raise NotFound("Choose a tenant first")
    r = scm().queries.run(t["tenantId"], run_id)
    p = scm().registry.profile(t["tenantId"], r["agent"]["code"])
    parent = scm().queries.live(t["tenantId"], r["parentRunId"]) if r["parentRunId"] else None
    return render_template("ui/run.html", **_base(t, r=r, a=p.card() if p else None, parent=parent, **_run_actions(r, p)))


def _run_actions(r: dict, p) -> dict:
    """What the reader may do with this run (p: the employee's profile)."""
    may_assign = bool(p and ops.can_assign(g.actor, p))
    return {"may_assign": may_assign,
            "may_cancel": not r["final"] and (g.actor.display == r["initiator"] or may_assign or ops.can_govern(g.actor))}


@bp.get("/ui/runs/<run_id>/live.json")
def run_live(run_id: str):
    if g.actor is None:
        return jsonify({"error": "signed out"}), 401
    if not g.actor.has_any(READER_ROLES):
        return jsonify({"error": "forbidden"}), 403
    try:
        t = scope()
        out = scm().queries.live(t["tenantId"], run_id, _int("after"))
        # the side panels change only together with the timeline or at the end, so most polls stay one cheap read
        full = scm().queries.run(t["tenantId"], run_id) if out["events"] or out["final"] else None
        profile = scm().registry.profile(t["tenantId"], full["agent"]["code"]) if full and full["final"] else None
    except ApiError as e:
        return jsonify({"error": e.code, "message": str(e)}), e.status
    from markupsafe import escape

    status_html = f'<span class="scm-status scm-status-{escape(out["status"])}">{escape(out["status"])}</span>'
    children = "".join(render_template("ui/_child.html", c=c) for c in out["children"])
    panels = {}
    if full:
        panels = {"checkpoints": full["checkpoints"], "attempts": full["attempts"], "toolsHtml": render_template("ui/_run_tools.html", r=full)}
        if full["final"]:           # whole panel: end time, no cancel form, "give another task"
            panels["infoHtml"] = render_template("ui/_run_info.html", r=full, **_run_actions(full, profile))
    resp = jsonify({**panels, "status": out["status"], "final": out["final"], "waiting": out["status"].startswith("WAITING"),
                    "lastSeq": out["events"][-1]["seq"] if out["events"] else _int("after"), "steps": out["steps"],
                    "tokens": f'{(out["inputTokens"] or 0) + (out["outputTokens"] or 0):,}', "statusHtml": status_html,
                    "eventsHtml": render_template("ui/_events.html", events=out["events"]) if out["events"] else "",
                    "childrenHtml": children})
    resp.headers["Cache-Control"] = "no-store"
    return resp


@bp.post("/ui/runs/<run_id>/cancel")
@page()
def run_cancel(run_id: str):
    t = scope()
    ops.cancel_run(g.actor, t["tenantId"], run_id, request.form.get("reason", ""), str(uuid.uuid4()))
    flash("info", "The run is cancelled (a run in the middle of a step stops after that step). A proposal it still had in the approval inbox is withdrawn.")
    return redirect(url_for("ui.run", run_id=run_id))


@bp.get("/ui/tenants")
@page({"platform-admin", "platform-support"})
def tenants():
    return render_template("ui/tenants.html", tenants=[t for t in scm().registry.tenants() if not t["platform"]], sync=scm().sync_status())


@bp.get("/ui/me")
@page()
def me():
    a = g.actor
    t = None
    may = []
    try:
        t = scope()
        if t and a.tenant_id:
            may = [p.card() for p in scm().registry.profiles(t["tenantId"]) if ops.can_assign(a, p)]
    except ApiError:
        pass
    claims = {k: v for k, v in (g.store.get("claims") or {}).items() if k in ("sub", "azp", "aud", "preferred_username", "name", "tenant_id",
                                                                              "roles", "iss", "exp", "iat")}
    return render_template("ui/me.html", scope=t, may=may, claims=claims)


@bp.get("/ui/guide")
@page()
def guide():
    return render_template("ui/guide.html")


def scripted_demos(code: str) -> list[dict]:
    """While llm-gateway runs Simulated Claude, one-click demos for the chat page. The stand-in Claude does what the task's
    "simulate:tool <name> <json>" line says, so each demo makes real calls through the real gateways at no cost: an MCP
    tool call, a proposal that waits in the approval inbox, a question to a colleague (who runs a tool of their own)."""
    import json
    from datetime import date, timedelta
    key = uuid.uuid4().hex[:12]                    # a new request key per page view: each click is a new proposal
    po = {"supplier": "SUP-CANCO", "facility": "DC-CHI", "need_by_date": (date.today() + timedelta(days=7)).isoformat(),
          "lines": [{"item": "COLA-330-CAN", "quantity": 10, "uom": "CS24", "unit_price": 9.75}],
          "rationale": "COLA-330-CAN at DC-CHI: 138 on hand, all allocated, 0 available. 10 cases restore cover for next week.",
          "request_key": "ui-demo-" + key}

    def tool(name, args):
        return f"simulate:tool {name} {json.dumps(args)}"

    def ask(colleague, question, then):
        return tool("ask_colleague", {"colleague": colleague, "question": question + "\n" + then})

    demos = {
        "buyer": [
            ("Look something up", "Riley calls one MCP tool through mcp-gateway with its own identity and reports the answer.",
             "How much COLA-330-CAN is available at DC-CHI?", tool("get_item_availability", {"facility": "DC-CHI", "owner": "ACME-US", "item": "COLA-330-CAN"})),
            ("Propose a purchase order", "Riley proposes 10 cases of COLA-330-CAN from SUP-CANCO. The run waits for a buyer to approve it in the "
             "approval inbox, then reports the purchase order that was created.",
             "Nothing of COLA-330-CAN is available at DC-CHI. Propose a purchase order of 10 cases from SUP-CANCO.", tool("propose_purchase_order", po)),
            ("Ask a colleague", "Riley asks Kai, the AI inventory controller, about holds. Kai works in a run of its own with Kai's own tools.",
             "Before we order COLA-330-CAN, ask Kai whether any of it is on hold at DC-CHI.",
             ask("inventory-controller", "Is any COLA-330-CAN on hold at DC-CHI?", tool("list_inventory_holds", {}))),
            ("Try a tool Riley is not given", "Riley tries a sales-order tool. The runtime refuses it, because only Morgan has it.",
             "Show me the open sales orders.", tool("list_sales_orders", {})),
        ],
        "order-desk": [
            ("Look something up", "Morgan lists the backorders through mcp-gateway.", "Any backorders today?", tool("list_backorders", {})),
            ("Ask a colleague", "Morgan asks Riley, the AI buyer, about open purchase orders. Riley answers in a run of its own.",
             "Ask the buyer whether purchase orders are open for DC-CHI.",
             ask("buyer", "Which purchase orders are open for DC-CHI?", tool("list_purchase_orders", {}))),
        ],
        "inventory-controller": [
            ("Look something up", "Kai lists the active inventory holds through mcp-gateway.", "List the active inventory holds.",
             tool("list_inventory_holds", {})),
            ("Check availability", "Kai checks COLA-330-CAN at DC-CHI: on hand, allocated and available.",
             "How much COLA-330-CAN is available at DC-CHI?", tool("get_item_availability", {"facility": "DC-CHI", "owner": "ACME-US", "item": "COLA-330-CAN"})),
        ],
        "wave-planner": [
            ("Look something up", "Quinn lists the orders that wait to be picked at DC-CHI through mcp-gateway.", "Which orders wait at DC-CHI?",
             tool("list_waiting_orders", {"facility": "DC-CHI"})),
            ("Look at past waves", "Quinn lists the latest waves of DC-CHI.", "Show me the latest waves of DC-CHI.", tool("list_waves", {"facility": "DC-CHI", "size": 5})),
        ],
    }
    return [{"label": label, "explain": explain, "task": question + "\n" + script} for label, explain, question, script in demos.get(code, [])]


EXAMPLES = {  # codes from the ACME demo data
    "buyer": ["Check how much COLA-330-CAN is available at DC-CHI and whether a purchase order for it is already open or expected. "
              "If nothing is available and nothing is coming, propose a purchase order of 240 from supplier SUP-CANCO for delivery in 7 days.",
              "Which purchase orders are expected to arrive at DC-CHI in the next 7 days?",
              "Ask the inventory controller whether any COLA-330-CAN at DC-CHI is on hold or in QA, then tell me if we need to order more."],
    "order-desk": ["Are any sales orders backordered right now? If so, ask the buyer whether more stock is on order for those items.",
                   "Show me the five most recent sales orders and their status.",
                   "Can we promise 50 CLOTH-MICROFIBER-3PK from DC-CHI today? Check availability before you answer."],
    "inventory-controller": ["What is the stock of COLA-330-CAN at DC-CHI by location, status and lot? Explain why available is lower than on hand.",
                             "List the active inventory holds and what caused them.",
                             "Show the last 10 inventory transactions at DC-CHI and point out anything unusual."],
    "wave-planner": ["Which orders wait to be picked at DC-CHI, and which of them must leave within 24 hours? Do not propose anything.",
                     "How far is the latest wave at DC-CHI?",
                     "Would a wave at DC-CHI make sense now, given the pick work that is still open? Propose one if so."],
}
