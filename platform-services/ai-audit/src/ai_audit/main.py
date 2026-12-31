"""One process, one port (7121): the REST API, the UI and the Kafka consumers of ai-audit.

    /actuator/health      health (public), like the Java services
    everything else       Flask: /api/v1 (REST, bearer) and the UI (/, /ui/*, sign-in)

Start-up: create the database if missing, run migrations, then start the outbox relay, the tenant sync, the evidence
intake (scm.audit.events.v1, from the beginning on the first start) and the daily anchorer.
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
from .background import EvidenceIntake, TenantSync
from .config import Settings, load_settings
from .db import conflict, Database
from .integrity import Anchorer
from .migrations import migrate
from .outbox import OutboxRelay, iso
from .queries import Queries
from .security import JwtVerifier
from .ui import bp as ui_bp

log = logging.getLogger("ai_audit")
PKG = Path(__file__).resolve().parent
CSP = ("default-src 'self'; script-src 'self' https://cdn.jsdelivr.net; style-src 'self' https://cdn.jsdelivr.net; "
       "font-src 'self' https://cdn.jsdelivr.net; img-src 'self' data:; form-action 'self' {issuer}; frame-ancestors 'none'; "
       "base-uri 'self'; object-src 'none'")


class Context:
    """What the Flask side needs, kept on app.config['SCM']."""

    def __init__(self, settings: Settings, db: Database, verifier):
        self.settings = settings
        self.db = db
        self.verifier = verifier
        self.queries = Queries(db, settings)
        self.tenant_sync: TenantSync | None = None
        self.intake: EvidenceIntake | None = None
        self.relay: OutboxRelay | None = None
        self.anchorer: Anchorer | None = None

    def sync_status(self) -> dict:
        rows = self.db.all("SELECT publish_status, COUNT(*) AS n FROM outbox_event GROUP BY publish_status ORDER BY publish_status")
        ts, ei, an = self.tenant_sync, self.intake, self.anchorer
        return {"tenantSync": "running" if ts else "off", "tenantEvents": ts.applied if ts else 0, "tenantSyncError": ts.last_error if ts else None,
                "evidenceIntake": "running" if ei else "off", "intakeOutcomes": dict(ei.outcomes) if ei else {},
                "intakeError": ei.last_error if ei else None, "anchorer": "running" if an else "off",
                "anchorerLastRun": iso(an.last_run) if an and an.last_run else None, "anchorerError": an.last_error if an else None,
                "outbox": {r["publish_status"]: r["n"] for r in rows}}


def create_flask(ctx: Context) -> Flask:
    app = Flask(SERVICE_NAME, static_folder=str(PKG / "static"), static_url_path="", template_folder=str(PKG / "templates"))
    app.secret_key = ctx.settings.session_secret
    app.config.update(SCM=ctx, SESSION_COOKIE_NAME="AIAUDIT_SESSION", SESSION_COOKIE_HTTPONLY=True, SESSION_COOKIE_SAMESITE="Lax",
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
    db = Database(settings)
    ctx = Context(settings, db, verifier or JwtVerifier(settings))
    state: dict = {}

    @contextlib.asynccontextmanager
    async def lifespan(_app):
        await anyio.to_thread.run_sync(db.create_database_if_missing)
        n = await anyio.to_thread.run_sync(migrate, db, settings.dev_seed)
        log.info("Migrations: %d script(s) applied", n)
        if start_workers:
            if settings.outbox_relay_enabled:
                ctx.relay = OutboxRelay(settings, db)
                ctx.relay.start()
            if settings.tenant_sync_enabled:
                ctx.tenant_sync = TenantSync(settings, db)
                ctx.tenant_sync.start()
            if settings.evidence_intake_enabled:
                ctx.intake = EvidenceIntake(settings, db)
                ctx.intake.start()
            if settings.anchor_enabled:
                ctx.anchorer = Anchorer(settings, db)
                ctx.anchorer.start()
        state["ready"] = True
        log.info("ai-audit %s ready on %s (profile %s, reading %s as group %s)", VERSION, settings.public_url, settings.profile,
                 settings.audit_topic, settings.evidence_group)
        try:
            yield
        finally:
            state["ready"] = False
            for worker in (ctx.anchorer, ctx.intake, ctx.tenant_sync, ctx.relay):
                if worker:
                    await anyio.to_thread.run_sync(worker.stop)
            db.close()

    async def health(_req: Request):
        db_up = await anyio.to_thread.run_sync(db.ping)
        up = db_up and state.get("ready", False)
        intake_up = ctx.intake is not None or not (settings.evidence_intake_enabled and start_workers)
        body = {"status": "UP" if up and intake_up else "DOWN",
                "components": {"db": {"status": "UP" if db_up else "DOWN"},
                               "evidenceIntake": {"status": "UP" if intake_up else "DOWN",
                                                  "details": {"topic": settings.audit_topic, "group": settings.evidence_group}}}}
        return JSONResponse(body, status_code=200 if body["status"] == "UP" else 503)

    async def info(_req: Request):
        return JSONResponse({"service": SERVICE_NAME, "version": VERSION, "profile": settings.profile,
                             "consumes": [settings.audit_topic, settings.platform_topic], "publishes": [settings.audit_topic]})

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
