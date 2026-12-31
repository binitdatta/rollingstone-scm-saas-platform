"""One process, one port (7120): the REST API, the UI, the agent workers and the background consumers.

    /actuator/health      health (public), like the Java services
    /actuator/info        what the runtime is and what it talks to
    everything else       Flask: /api/v1 (REST, bearer) and the UI (/, /ui/*, sign-in)

Start-up: create both databases if missing, run their migrations, give every ACTIVE tenant its AI employees and the
agent workflow, check each employee's identity once, then start the outbox relays, the tenant sync, the decision
consumers (approval inbox, MCP gateway), the sweeper and the agent workers.
"""
from __future__ import annotations

import contextlib
import logging
import os
import threading
import time
from datetime import timedelta
from pathlib import Path

import anyio
import httpx
import uvicorn
from a2wsgi import WSGIMiddleware
from flask import Flask, request
from starlette.applications import Starlette
from starlette.requests import Request
from starlette.responses import JSONResponse
from starlette.routing import Route
from pymysql.err import MySQLError

from . import SERVICE_NAME, VERSION
from .api import bp as api_bp
from .background import DecisionSync, ProposalSync, Sweeper, TenantSync, check_identities, provision_all
from .brain import ClaudeBrain
from .config import Settings, load_settings
from .db import conflict, Database
from .identity import TokenSource
from .migrations import migrate
from .outbox import OutboxRelay
from .queries import Queries
from .registry import Registry
from .runs import Runtime
from .schedules import Scheduler, Schedules
from .security import JwtVerifier
from .tools import McpTools
from .ui import bp as ui_bp

log = logging.getLogger("agent_runtime")
PKG = Path(__file__).resolve().parent
CSP = ("default-src 'self'; script-src 'self' https://cdn.jsdelivr.net; style-src 'self' https://cdn.jsdelivr.net; "
       "font-src 'self' https://cdn.jsdelivr.net; img-src 'self' data:; connect-src 'self'; form-action 'self' {issuer}; "
       "frame-ancestors 'none'; base-uri 'self'; object-src 'none'")


class Context:
    """What both sides need, kept on app.config['SCM']."""

    def __init__(self, settings: Settings, registry_db: Database, orch_db: Database, verifier, tools=None, brain=None, tokens=None):
        self.settings = settings
        self.registry_db = registry_db
        self.orch_db = orch_db
        self.verifier = verifier
        self.registry = Registry(registry_db)
        self.tokens = tokens or TokenSource(settings)
        self.runtime = Runtime(settings, orch_db, self.registry, self.tokens, tools or McpTools(settings), brain or ClaudeBrain(settings))
        self.queries = Queries(orch_db, self.registry)
        self.schedules = Schedules(registry_db, self.registry, self.runtime, orch_db, settings.issuer)
        self.scheduler: Scheduler | None = None
        self.consumers: list = []
        self.relays: list[OutboxRelay] = []
        self.sweeper: Sweeper | None = None
        self.flask_app: Flask | None = None
        self._peers: tuple[float, dict] | None = None
        self._lock = threading.Lock()

    def peers(self) -> dict:
        """llm-gateway's provider mode and whether mcp-gateway answers (cached 20 s): the UI says if Claude is simulated."""
        with self._lock:
            if self._peers and time.monotonic() - self._peers[0] < 20:
                return self._peers[1]
        out = {"llmGateway": {"status": "DOWN", "providerMode": None}, "mcpGateway": {"status": "DOWN"}}
        try:
            r = httpx.get(self.settings.llm_gateway_url.rstrip("/") + "/actuator/info", timeout=2)
            if r.status_code == 200:
                out["llmGateway"] = {"status": "UP", "providerMode": r.json().get("providerMode"), "defaultModel": r.json().get("defaultModel")}
        except (httpx.HTTPError, ValueError):
            pass
        try:
            r = httpx.get(self.settings.mcp_gateway_url.rstrip("/") + "/actuator/health", timeout=2)
            out["mcpGateway"] = {"status": "UP" if r.status_code == 200 else "DOWN"}
        except httpx.HTTPError:
            pass
        with self._lock:
            self._peers = (time.monotonic(), out)
        return out

    def sync_status(self) -> dict:
        out = {}
        for name, db in (("registry", self.registry_db), ("orchestration", self.orch_db)):
            rows = db.all("SELECT publish_status, COUNT(*) AS n FROM outbox_event GROUP BY publish_status ORDER BY publish_status")
            out[name] = {r["publish_status"]: r["n"] for r in rows}
        return {"consumers": {c._name: {"applied": c.applied, "lastError": c.last_error} for c in self.consumers}, "outbox": out,
                "relayErrors": [r.last_error for r in self.relays if r.last_error], "sweeper": self.sweeper.totals if self.sweeper else {},
                "scheduler": {"totals": self.scheduler.totals, "lastError": self.scheduler.last_error} if self.scheduler else {},
                "workers": {"count": len(self.runtime._threads), "processed": self.runtime.processed, "lastError": self.runtime.last_error}}


def create_flask(ctx: Context) -> Flask:
    app = Flask(SERVICE_NAME, static_folder=str(PKG / "static"), static_url_path="", template_folder=str(PKG / "templates"))
    app.secret_key = ctx.settings.session_secret
    app.config.update(SCM=ctx, SESSION_COOKIE_NAME="AGENTRT_SESSION", SESSION_COOKIE_HTTPONLY=True, SESSION_COOKIE_SAMESITE="Lax",
                      SESSION_COOKIE_SECURE=ctx.settings.public_url.startswith("https://"), PERMANENT_SESSION_LIFETIME=timedelta(hours=8),
                      MAX_CONTENT_LENGTH=256 * 1024, JSON_SORT_KEYS=False)
    app.json.sort_keys = False
    app.register_blueprint(api_bp)
    app.register_blueprint(ui_bp)
    csp = CSP.format(issuer=ctx.settings.issuer.split("/realms/")[0])

    @app.after_request
    def headers(resp):
        resp.headers.setdefault("X-Content-Type-Options", "nosniff")
        resp.headers.setdefault("Referrer-Policy", "same-origin")
        resp.headers.setdefault("X-Frame-Options", "DENY")
        if resp.mimetype == "text/html":
            resp.headers["Content-Security-Policy"] = csp
            resp.headers["Cache-Control"] = "no-store"
        return resp

    @app.errorhandler(404)
    def not_found(_e):
        if request.path.startswith("/api/"):
            from .api import problem
            return problem(404, "NOT_FOUND", f"No resource at {request.path}")
        from flask import render_template
        return render_template("error.html", status=404, title="Not found", detail=f"There is no page at {request.path}."), 404

    @app.errorhandler(MySQLError)
    def database_error(e):
        faster = conflict(e)
        if faster is None:
            raise e          # the general error page, with the full error in the log
        from flask import render_template
        return render_template("error.html", status=409, title="Somebody was faster", detail=faster[1]), 409

    return app


class Root:
    """ASGI entry: /actuator and lifespan to Starlette, the rest to Flask."""

    def __init__(self, star: Starlette, wsgi):
        self.star = star
        self.wsgi = wsgi

    async def __call__(self, scope, receive, send):
        if scope["type"] == "http" and not scope["path"].startswith("/actuator"):
            return await self.wsgi(scope, receive, send)
        return await self.star(scope, receive, send)


def build_app(settings: Settings | None = None, start_workers: bool = True, tools=None, brain=None, tokens=None, verifier=None):
    settings = settings or load_settings()
    reg = Database(settings, settings.registry_db, settings.registry_db_user, settings.registry_db_password, size=12)
    orch = Database(settings, settings.orchestration_db, settings.orchestration_db_user, settings.orchestration_db_password, size=24)
    ctx = Context(settings, reg, orch, verifier or JwtVerifier(settings), tools, brain, tokens)
    state: dict = {}

    @contextlib.asynccontextmanager
    async def lifespan(_app):
        for db, folder in ((reg, "registry"), (orch, "orchestration")):
            await anyio.to_thread.run_sync(db.create_database_if_missing)
            n = await anyio.to_thread.run_sync(migrate, db, folder, settings.dev_seed)
            log.info("Migrations of %s: %d script(s) applied", db.name, n)
        await anyio.to_thread.run_sync(provision_all, settings, reg, orch)
        if start_workers:
            try:
                health = await anyio.to_thread.run_sync(check_identities, ctx.registry, ctx.tokens)
                log.info("AI employee identities: %s", ", ".join(f"{k}={v}" for k, v in health.items()) or "none")
            except Exception as e:  # Keycloak down at start: the employees page can check again
                log.warning("Identity check skipped: %s", type(e).__name__)
            if settings.outbox_relay_enabled:
                for db in (reg, orch):
                    relay = OutboxRelay(settings, db)
                    relay.start()
                    ctx.relays.append(relay)
            if settings.tenant_sync_enabled:
                ctx.consumers.append(TenantSync(settings, reg, orch))
            if settings.approval_sync_enabled:
                ctx.consumers += [DecisionSync(settings, ctx.runtime), ProposalSync(settings, ctx.runtime)]
            for c in ctx.consumers:
                c.start()
            ctx.sweeper = Sweeper(ctx.runtime)
            ctx.sweeper.start()
            if settings.scheduler_enabled:
                ctx.scheduler = Scheduler(ctx.schedules)
                ctx.scheduler.start()
            ctx.runtime.start_workers()
        state["ready"] = True
        log.info("agent-runtime %s ready on %s (profile %s, %d workers, llm-gateway %s, mcp-gateway %s)", VERSION, settings.public_url,
                 settings.profile, settings.workers if start_workers else 0, settings.llm_gateway_url, settings.mcp_gateway_url)
        try:
            yield
        finally:
            state["ready"] = False
            await anyio.to_thread.run_sync(ctx.runtime.stop_workers)
            for worker in [ctx.scheduler, ctx.sweeper, *ctx.consumers, *ctx.relays]:
                if worker:
                    await anyio.to_thread.run_sync(worker.stop)
            reg.close()
            orch.close()

    async def health(_req: Request):
        r_up = await anyio.to_thread.run_sync(reg.ping)
        o_up = await anyio.to_thread.run_sync(orch.ping)
        up = r_up and o_up and state.get("ready", False)
        body = {"status": "UP" if up else "DOWN",
                "components": {"registryDb": {"status": "UP" if r_up else "DOWN"}, "orchestrationDb": {"status": "UP" if o_up else "DOWN"},
                               "workers": {"status": "UP", "details": {"count": len(ctx.runtime._threads)}}}}
        return JSONResponse(body, status_code=200 if up else 503)

    async def info(_req: Request):
        return JSONResponse({"service": SERVICE_NAME, "version": VERSION, "profile": settings.profile, "workers": settings.workers,
                             "llmGateway": settings.llm_gateway_url, "mcpGateway": settings.mcp_gateway_url, "requestedModel": settings.requested_model,
                             "effort": settings.effort, "consumes": [settings.platform_topic, settings.approval_topic, settings.mcp_topic],
                             "publishes": [settings.domain_topic, settings.audit_topic]})

    star = Starlette(routes=[Route("/actuator/health", health), Route("/actuator/info", info)], lifespan=lifespan)
    ctx.flask_app = create_flask(ctx)
    return Root(star, WSGIMiddleware(ctx.flask_app, workers=16)), ctx


def main() -> None:
    logging.basicConfig(level=os.environ.get("SCM_LOG_LEVEL", "INFO"), format="%(asctime)s %(levelname)-5s [%(threadName)s] %(name)s - %(message)s")
    logging.getLogger("httpx").setLevel(logging.WARNING)
    logging.getLogger("httpx2").setLevel(logging.WARNING)
    logging.getLogger("mcp").setLevel(logging.WARNING)
    settings = load_settings()
    app, _ = build_app(settings)
    uvicorn.run(app, host=settings.bind_host, port=settings.port, log_level="info", access_log=False, lifespan="on",
                proxy_headers=False, server_header=False)


if __name__ == "__main__":
    main()
