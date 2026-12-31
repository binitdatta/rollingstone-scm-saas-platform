"""One process, one port (7122): the REST API, the pages and the case engines of the AI workers.

    /actuator/health      health (public), like the Java services
    everything else       Flask: /api/v1 (REST, bearer) and the UI (/, /ui/*, sign-in)

Each worker has its own database, tenant sync, outbox relay, case engine and service identity: Kai (stock differences),
Riley (shortages), Morgan (customer orders that wait for stock) and Quinn (orders that wait to be picked).
"""
from __future__ import annotations

import contextlib
import logging
import os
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
from .api import bp as api_bp
from .background import TenantSync
from .config import Settings, load_settings
from .db import conflict, Database
from .engine import Engine
from .errors import NotFound
from .kai import Kai
from .levels import Levels
from .migrations import migrate
from .morgan import Morgan
from .outbox import OutboxRelay, iso
from .peers import Peers
from .queries import Queries
from .quinn import Quinn
from .riley import Riley
from .security import JwtVerifier
from .ui import bp as ui_bp

log = logging.getLogger("ai_workers")
PKG = Path(__file__).resolve().parent
CSP = ("default-src 'self'; script-src 'self' https://cdn.jsdelivr.net; style-src 'self' https://cdn.jsdelivr.net; "
       "font-src 'self' https://cdn.jsdelivr.net; img-src 'self' data:; form-action 'self' {issuer}; frame-ancestors 'none'; "
       "base-uri 'self'; object-src 'none'")


class WorkerContext:
    """One AI worker: its database, engine and reads."""

    def __init__(self, settings: Settings, worker, db: Database, peers: Peers):
        self.db = db
        self.engine = Engine(worker, db, peers)
        self.queries = Queries(self.engine, settings.ui_links)
        self.levels = Levels(self.engine) if worker.code == Riley.code else None
        self.sync: TenantSync | None = None
        self.relay: OutboxRelay | None = None


class Context:
    """What the Flask side needs, kept on app.config['SCM']."""

    def __init__(self, settings: Settings, workers: list, verifier, peers: Peers | None = None):
        self.settings = settings
        self.verifier = verifier
        self.peers = peers or Peers(settings)
        self.workers = {w.code: WorkerContext(settings, w, Database(settings, settings.db_names[w.key]), self.peers) for w in workers}
        self.engine_on = False

    def worker(self, code: str) -> WorkerContext:
        if code not in self.workers:
            raise NotFound(f"No AI worker {code}", "WORKER_NOT_FOUND")
        return self.workers[code]

    @property
    def first(self) -> WorkerContext:
        return next(iter(self.workers.values()))

    def tenants(self) -> list[dict]:
        return self.first.queries.tenants()

    def tenant(self, tenant_id: str) -> dict | None:
        return self.first.queries.tenant(tenant_id)

    def sync_status(self) -> list[dict]:
        out = []
        for code, w in self.workers.items():
            rows = w.db.all("SELECT publish_status, COUNT(*) AS n FROM outbox_event GROUP BY publish_status ORDER BY publish_status")
            out.append({"worker": code, "engine": "running" if self.engine_on else "off", "engineLastPass": iso(w.engine.last_pass), "engineError": w.engine.last_error,
                        "tenantSync": "running" if w.sync else "off", "tenantSyncError": w.sync.last_error if w.sync else None,
                        "outbox": {r["publish_status"]: r["n"] for r in rows}, "outboxError": w.relay.last_error if w.relay else None})
        return out


def create_flask(ctx: Context) -> Flask:
    app = Flask(SERVICE_NAME, static_folder=str(PKG / "static"), static_url_path="", template_folder=str(PKG / "templates"))
    app.secret_key = ctx.settings.session_secret
    app.config.update(SCM=ctx, SESSION_COOKIE_NAME="AIWORKERS_SESSION", SESSION_COOKIE_HTTPONLY=True, SESSION_COOKIE_SAMESITE="Lax",
                      SESSION_COOKIE_SECURE=ctx.settings.public_url.startswith("https://"), PERMANENT_SESSION_LIFETIME=timedelta(hours=8),
                      MAX_CONTENT_LENGTH=64 * 1024, JSON_SORT_KEYS=False)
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


def build_app(settings: Settings | None = None, start_workers: bool = True, verifier=None):
    settings = settings or load_settings()
    ctx = Context(settings, [Kai(), Riley(), Morgan(), Quinn()], verifier or JwtVerifier(settings))
    state: dict = {}

    def prepare() -> None:
        for w in ctx.workers.values():
            w.db.create_database_if_missing()
            log.info("%s: %d migration script(s) applied", w.db.name, migrate(w.db, w.engine.worker.key, settings.dev_seed))
            if start_workers and settings.outbox_relay_enabled:
                w.relay = OutboxRelay(settings, w.db)
                w.relay.start()
            if start_workers and settings.tenant_sync_enabled:
                w.sync = TenantSync(settings, w.db, w.engine.worker.key)
                w.sync.start()
            if start_workers and settings.engine_enabled:
                w.engine.start()
                ctx.engine_on = True

    def finish() -> None:
        for w in ctx.workers.values():
            if ctx.engine_on:
                w.engine.stop()
            for x in (w.sync, w.relay):
                if x:
                    x.stop()
            w.db.close()

    @contextlib.asynccontextmanager
    async def lifespan(_app):
        await anyio.to_thread.run_sync(prepare)
        state["ready"] = True
        log.info("ai-workers %s ready on %s (profile %s)", VERSION, settings.public_url, settings.profile)
        try:
            yield
        finally:
            state["ready"] = False
            await anyio.to_thread.run_sync(finish)

    async def health(_req: Request):
        db_up = await anyio.to_thread.run_sync(lambda: all(w.db.ping() for w in ctx.workers.values()))
        up = db_up and state.get("ready", False)
        return JSONResponse({"status": "UP" if up else "DOWN", "components": {"db": {"status": "UP" if db_up else "DOWN"},
                                                                              "engine": {"status": "UP" if ctx.engine_on else "UNKNOWN"}}},
                            status_code=200 if up else 503)

    async def info(_req: Request):
        return JSONResponse({"service": SERVICE_NAME, "version": VERSION, "profile": settings.profile, "workers": list(ctx.workers),
                             "consumes": [settings.platform_topic], "publishes": [settings.audit_topic]})

    star = Starlette(routes=[Route("/actuator/health", health), Route("/actuator/info", info)], lifespan=lifespan)
    flask_app = create_flask(ctx)
    ctx.flask_app = flask_app
    return Root(star, WSGIMiddleware(flask_app, workers=16)), ctx


def main() -> None:
    logging.basicConfig(level=os.environ.get("SCM_LOG_LEVEL", "INFO"), format="%(asctime)s %(levelname)-5s [%(threadName)s] %(name)s - %(message)s")
    logging.getLogger("httpx").setLevel(logging.WARNING)
    settings = load_settings()
    app, _ = build_app(settings)
    uvicorn.run(app, host=settings.bind_host, port=settings.port, log_level="info", access_log=False, lifespan="on",
                proxy_headers=False, server_header=False)


if __name__ == "__main__":
    main()
