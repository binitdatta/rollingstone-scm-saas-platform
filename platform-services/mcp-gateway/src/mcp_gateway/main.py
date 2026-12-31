"""One process, one port (7117): three MCP servers, the REST API and the UI.

    /mcp/inventory | /mcp/orders | /mcp/procurement | /mcp/warehouse      MCP Streamable HTTP (stateless, JSON), bearer tokens of agents
    /.well-known/oauth-protected-resource/mcp/<server>   OAuth protected resource metadata (RFC 9728) of each server
    /actuator/health                                     health (public), like the Java services
    everything else                                      Flask: /api/v1 (REST, bearer) and the UI (/, /ui/*, sign-in)

Start-up: create the database if missing, run migrations, register the catalog for every ACTIVE tenant, then start the
outbox relay, the tenant sync consumer and the monitors.
"""
from __future__ import annotations

import contextlib
import logging
import os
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
from .background import ApprovalSync, Monitors, RunSync, TenantSync, provision_all
from .catalog import SERVERS
from .config import Settings, load_settings
from .db import conflict, Database
from .downstream import DownstreamClient, TokenExchanger
from .gateway import Gateway
from .governance import Governance
from .migrations import migrate
from .outbox import OutboxRelay
from .queries import Queries
from .security import JwtVerifier, McpTokenVerifier
from .tools import build_servers, manifests
from .ui import bp as ui_bp

log = logging.getLogger("mcp_gateway")
PKG = Path(__file__).resolve().parent
CSP = ("default-src 'self'; script-src 'self' https://cdn.jsdelivr.net; style-src 'self' https://cdn.jsdelivr.net; "
       "font-src 'self' https://cdn.jsdelivr.net; img-src 'self' data:; form-action 'self' {issuer}; frame-ancestors 'none'; "
       "base-uri 'self'; object-src 'none'")


class Context:
    """What the Flask side needs, kept on app.config['SCM']."""

    def __init__(self, settings: Settings, db: Database, verifier: JwtVerifier):
        self.settings = settings
        self.db = db
        self.verifier = verifier
        self.queries = Queries(db)
        self.governance = Governance(db, self.queries)
        self.monitors: Monitors | None = None
        self.tenant_sync: TenantSync | None = None
        self.approval_sync: ApprovalSync | None = None
        self.run_sync: RunSync | None = None
        self.relay: OutboxRelay | None = None

    def live_health(self) -> dict[str, str]:
        return dict(self.monitors.status) if self.monitors else {}

    def sync_status(self) -> dict:
        rows = self.db.all("SELECT publish_status, COUNT(*) AS n FROM outbox_event GROUP BY publish_status ORDER BY publish_status")
        ts, ap, rs = self.tenant_sync, self.approval_sync, self.run_sync
        return {"tenantSync": "running" if ts else "off", "applied": ts.applied if ts else 0, "lastError": ts.last_error if ts else None,
                "approvalSync": "running" if ap else "off", "approvalsApplied": ap.applied if ap else 0,
                "approvalLastError": ap.last_error if ap else None,
                "runSync": "running" if rs else "off", "runsApplied": rs.applied if rs else 0, "runLastError": rs.last_error if rs else None,
                "outbox": {r["publish_status"]: r["n"] for r in rows}}


def create_flask(ctx: Context) -> Flask:
    app = Flask(SERVICE_NAME, static_folder=str(PKG / "static"), static_url_path="", template_folder=str(PKG / "templates"))
    app.secret_key = ctx.settings.session_secret
    app.config.update(SCM=ctx, SESSION_COOKIE_NAME="MCPGW_SESSION", SESSION_COOKIE_HTTPONLY=True, SESSION_COOKIE_SAMESITE="Lax",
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
    """ASGI entry: MCP paths to their server's app (exact path, no slash redirect), /actuator and lifespan to Starlette,
    the rest to Flask."""

    def __init__(self, mcp_apps: dict[str, object], star: Starlette, wsgi):
        self.mcp = mcp_apps
        self.star = star
        self.wsgi = wsgi

    async def __call__(self, scope, receive, send):
        if scope["type"] == "http":
            path = scope["path"].rstrip("/") or "/"
            for code, app in self.mcp.items():
                if path == f"/mcp/{code}" or path == f"/.well-known/oauth-protected-resource/mcp/{code}":
                    return await app(dict(scope, path=path), receive, send)
            if not path.startswith("/actuator"):
                return await self.wsgi(scope, receive, send)
        return await self.star(scope, receive, send)


def build_app(settings: Settings | None = None):
    settings = settings or load_settings()
    db = Database(settings)
    verifier = JwtVerifier(settings)
    ctx = Context(settings, db, verifier)
    http = httpx.AsyncClient(timeout=httpx.Timeout(10.0, connect=3.0), limits=httpx.Limits(max_connections=50, max_keepalive_connections=20),
                             headers={"User-Agent": f"{SERVICE_NAME}/{VERSION}"})
    gw = Gateway(settings, db, TokenExchanger(settings, http), DownstreamClient(http))
    servers = build_servers(gw, settings, McpTokenVerifier(verifier))
    mcp_apps = {code: s.streamable_http_app(streamable_http_path=f"/mcp/{code}", stateless_http=True, json_response=True)
                for code, s in servers.items()}
    state: dict = {}

    @contextlib.asynccontextmanager
    async def lifespan(_app):
        await anyio.to_thread.run_sync(db.create_database_if_missing)
        n = await anyio.to_thread.run_sync(migrate, db, settings.dev_seed)
        log.info("Migrations: %d script(s) applied", n)
        state["manifests"] = await manifests(servers)
        await anyio.to_thread.run_sync(provision_all, db, settings, state["manifests"])
        if settings.outbox_relay_enabled:
            ctx.relay = OutboxRelay(settings, db)
            ctx.relay.start()
        if settings.tenant_sync_enabled:
            ctx.tenant_sync = TenantSync(settings, db, state["manifests"])
            ctx.tenant_sync.start()
        if settings.approval_sync_enabled:
            ctx.approval_sync = ApprovalSync(settings, db)
            ctx.approval_sync.start()
        if settings.run_sync_enabled:
            ctx.run_sync = RunSync(settings, db)
            ctx.run_sync.start()
        stop = anyio.Event()
        async with contextlib.AsyncExitStack() as stack:
            for s in servers.values():
                await stack.enter_async_context(s.session_manager.run())
            async with anyio.create_task_group() as tg:
                if settings.monitors_enabled:
                    ctx.monitors = Monitors(settings, db, DownstreamClient(http))
                    tg.start_soon(ctx.monitors.run, stop)
                state["ready"] = True
                log.info("mcp-gateway %s ready on %s (profile %s)", VERSION, settings.public_url, settings.profile)
                try:
                    yield
                finally:
                    state["ready"] = False
                    stop.set()
        if ctx.tenant_sync:
            await anyio.to_thread.run_sync(ctx.tenant_sync.stop)
        if ctx.approval_sync:
            await anyio.to_thread.run_sync(ctx.approval_sync.stop)
        if ctx.run_sync:
            await anyio.to_thread.run_sync(ctx.run_sync.stop)
        if ctx.relay:
            await anyio.to_thread.run_sync(ctx.relay.stop)
        await http.aclose()
        db.close()

    async def health(_req: Request):
        db_up = await anyio.to_thread.run_sync(db.ping)
        up = db_up and state.get("ready", False)
        body = {"status": "UP" if up else "DOWN",
                "components": {"db": {"status": "UP" if db_up else "DOWN"},
                               "mcpServers": {"status": "UP" if state.get("ready") else "DOWN", "details": {"servers": list(SERVERS)}},
                               "domainServices": {"status": "UP", "details": ctx.live_health()}}}
        return JSONResponse(body, status_code=200 if up else 503)

    async def info(_req: Request):
        return JSONResponse({"service": SERVICE_NAME, "version": VERSION, "profile": settings.profile,
                             "mcpEndpoints": {c: f"{settings.public_url}/mcp/{c}" for c in SERVERS}})

    star = Starlette(routes=[Route("/actuator/health", health), Route("/actuator/info", info)], lifespan=lifespan)
    return Root(mcp_apps, star, WSGIMiddleware(create_flask(ctx), workers=16)), ctx


def main() -> None:
    logging.basicConfig(level=os.environ.get("SCM_LOG_LEVEL", "INFO"), format="%(asctime)s %(levelname)-5s [%(threadName)s] %(name)s - %(message)s")
    logging.getLogger("httpx").setLevel(logging.WARNING)
    settings = load_settings()
    app, _ = build_app(settings)
    uvicorn.run(app, host=settings.bind_host, port=settings.port, log_level="info", access_log=False, lifespan="on",
                proxy_headers=False, server_header=False)


if __name__ == "__main__":
    main()
