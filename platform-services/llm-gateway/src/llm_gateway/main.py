"""One process, one port (7119): the Messages API for agents, the REST API, the UI and the background workers.

    POST /v1/messages     Starlette (async, streams): agents call Claude through here
    /actuator/health      health (public), like the Java services
    everything else       Flask: /api/v1 (REST, bearer) and the UI (/, /ui/*, sign-in)

Start-up: create both databases if missing, run their migrations, give every ACTIVE tenant its catalog, prices and
budgets, then start the two outbox relays, the tenant sync and the reservation sweeper.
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
import uvicorn
from a2wsgi import WSGIMiddleware
from flask import Flask, request
from starlette.applications import Starlette
from starlette.requests import Request
from starlette.responses import JSONResponse
from starlette.routing import Route
from pymysql.err import MySQLError

from . import SERVICE_NAME, VERSION
from . import budgets as B
from .api import bp as api_bp
from .background import Sweeper, TenantSync, anthropic_versions, provision_all
from .config import Settings, load_settings
from .db import conflict, Database
from .migrations import migrate
from .models import Prices
from .outbox import OutboxRelay
from .providers import AnthropicProvider, SimulatedProvider
from .proxy import Proxy, anth_error
from .queries import Queries
from .security import JwtVerifier
from .ui import bp as ui_bp

log = logging.getLogger("llm_gateway")
PKG = Path(__file__).resolve().parent
CSP = ("default-src 'self'; script-src 'self' https://cdn.jsdelivr.net; style-src 'self' https://cdn.jsdelivr.net; "
       "font-src 'self' https://cdn.jsdelivr.net; img-src 'self' data:; form-action 'self' {issuer}; frame-ancestors 'none'; "
       "base-uri 'self'; object-src 'none'")


class Context:
    """What both sides need, kept on app.config['SCM']."""

    def __init__(self, settings: Settings, gateway_db: Database, cost_db: Database, verifier: JwtVerifier):
        self.settings = settings
        self.gateway_db = gateway_db
        self.cost_db = cost_db
        self.verifier = verifier
        self.queries = Queries(gateway_db, cost_db, settings)
        self.providers = {"ANTHROPIC": AnthropicProvider(settings), "SIMULATED": SimulatedProvider()}
        self.tenant_sync: TenantSync | None = None
        self.relays: list[OutboxRelay] = []
        self.sweeper: Sweeper | None = None
        self.flask_app: Flask | None = None
        self._cache: dict[tuple[str, str], tuple[float, object]] = {}
        self._lock = threading.Lock()

    def _cached(self, key: tuple[str, str], load, ttl: float = 30.0):
        with self._lock:
            hit = self._cache.get(key)
            if hit and time.monotonic() - hit[0] < ttl:
                return hit[1]
        value = load()
        with self._lock:
            self._cache[key] = (time.monotonic(), value)
        return value

    def version_ids(self, tenant_id: str) -> dict[str, int]:
        return self._cached(("versions", tenant_id), lambda: anthropic_versions(self.gateway_db, tenant_id), ttl=300)

    def prices(self, tenant_id: str) -> dict[str, Prices]:
        def load():
            reverse = {v: k for k, v in self.version_ids(tenant_id).items()}
            with self.cost_db.tx() as cur:
                return B.price_book(cur, tenant_id, reverse)
        return self._cached(("prices", tenant_id), load)

    def sync_status(self) -> dict:
        out = {}
        for name, db in (("gateway", self.gateway_db), ("cost", self.cost_db)):
            rows = db.all("SELECT publish_status, COUNT(*) AS n FROM outbox_event GROUP BY publish_status ORDER BY publish_status")
            out[name] = {r["publish_status"]: r["n"] for r in rows}
        ts = self.tenant_sync
        return {"tenantSync": "running" if ts else "off", "applied": ts.applied if ts else 0, "lastError": ts.last_error if ts else None,
                "outbox": out, "relayErrors": [r.last_error for r in self.relays if r.last_error],
                "expiredReservations": self.sweeper.expired if self.sweeper else 0, "providerMode": self.settings.provider_mode}


def create_flask(ctx: Context) -> Flask:
    app = Flask(SERVICE_NAME, static_folder=str(PKG / "static"), static_url_path="", template_folder=str(PKG / "templates"))
    app.secret_key = ctx.settings.session_secret
    app.config.update(SCM=ctx, SESSION_COOKIE_NAME="LLMGW_SESSION", SESSION_COOKIE_HTTPONLY=True, SESSION_COOKIE_SAMESITE="Lax",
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
    """ASGI entry: /v1, /actuator and lifespan to Starlette, the rest to Flask."""

    def __init__(self, star: Starlette, wsgi):
        self.star = star
        self.wsgi = wsgi

    async def __call__(self, scope, receive, send):
        if scope["type"] == "http" and not scope["path"].startswith(("/actuator", "/v1/", "/v1")):
            return await self.wsgi(scope, receive, send)
        return await self.star(scope, receive, send)


def build_app(settings: Settings | None = None, start_workers: bool = True):
    settings = settings or load_settings()
    gw = Database(settings, settings.gateway_db, settings.gateway_db_user, settings.gateway_db_password, size=16)
    cost = Database(settings, settings.cost_db, settings.cost_db_user, settings.cost_db_password, size=16)
    verifier = JwtVerifier(settings)
    ctx = Context(settings, gw, cost, verifier)
    proxy = Proxy(ctx)
    state: dict = {}

    @contextlib.asynccontextmanager
    async def lifespan(_app):
        for db, folder in ((gw, "gateway"), (cost, "cost")):
            await anyio.to_thread.run_sync(db.create_database_if_missing)
            n = await anyio.to_thread.run_sync(migrate, db, folder, settings.dev_seed)
            log.info("Migrations of %s: %d script(s) applied", db.name, n)
        await anyio.to_thread.run_sync(provision_all, settings, gw, cost)
        if start_workers and settings.outbox_relay_enabled:
            for db in (gw, cost):
                relay = OutboxRelay(settings, db)
                relay.start()
                ctx.relays.append(relay)
        if start_workers and settings.tenant_sync_enabled:
            ctx.tenant_sync = TenantSync(settings, gw, cost)
            ctx.tenant_sync.start()
        stop = anyio.Event()
        async with anyio.create_task_group() as tg:
            ctx.sweeper = Sweeper(cost)
            if start_workers:
                tg.start_soon(ctx.sweeper.run, stop)
            state["ready"] = True
            log.info("llm-gateway %s ready on %s (profile %s, provider mode %s)", VERSION, settings.public_url, settings.profile,
                     settings.provider_mode)
            try:
                yield
            finally:
                state["ready"] = False
                stop.set()
        for worker in [ctx.tenant_sync, *ctx.relays]:
            if worker:
                await anyio.to_thread.run_sync(worker.stop)
        gw.close()
        cost.close()

    async def health(_req: Request):
        g_up = await anyio.to_thread.run_sync(gw.ping)
        c_up = await anyio.to_thread.run_sync(cost.ping)
        up = g_up and c_up and state.get("ready", False)
        body = {"status": "UP" if up else "DOWN",
                "components": {"gatewayDb": {"status": "UP" if g_up else "DOWN"}, "costDb": {"status": "UP" if c_up else "DOWN"},
                               "provider": {"status": "UP", "details": {"mode": settings.provider_mode}}}}
        return JSONResponse(body, status_code=200 if up else 503)

    async def info(_req: Request):
        return JSONResponse({"service": SERVICE_NAME, "version": VERSION, "profile": settings.profile, "providerMode": settings.provider_mode,
                             "defaultModel": settings.default_model, "consumes": [settings.platform_topic],
                             "publishes": [settings.domain_topic, settings.audit_topic]})

    async def other(req: Request):
        return anth_error(404, f"The gateway serves POST /v1/messages only, not {req.method} {req.url.path}")

    star = Starlette(routes=[Route("/actuator/health", health), Route("/actuator/info", info),
                             Route("/v1/messages", proxy.messages, methods=["POST"]),
                             Route("/v1/{rest:path}", other, methods=["GET", "POST", "PUT", "DELETE", "PATCH"])], lifespan=lifespan)
    ctx.flask_app = create_flask(ctx)
    return Root(star, WSGIMiddleware(ctx.flask_app, workers=16)), ctx


def main() -> None:
    logging.basicConfig(level=os.environ.get("SCM_LOG_LEVEL", "INFO"), format="%(asctime)s %(levelname)-5s [%(threadName)s] %(name)s - %(message)s")
    logging.getLogger("httpx").setLevel(logging.WARNING)
    settings = load_settings()
    app, _ = build_app(settings)
    uvicorn.run(app, host=settings.bind_host, port=settings.port, log_level="info", access_log=False, lifespan="on",
                proxy_headers=False, server_header=False)


if __name__ == "__main__":
    main()
