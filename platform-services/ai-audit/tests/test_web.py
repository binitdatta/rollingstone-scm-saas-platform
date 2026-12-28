"""The REST API and the UI pages through Flask's test client, on their own test schema, with a stand-in token verifier:
token "tok:<username>" is the person of that name below. Evidence is ingested directly, as in test_ai_audit.py."""
from __future__ import annotations

import dataclasses
import re
import secrets
import time
import uuid

import pytest

from ai_audit import ui
from ai_audit.config import load_settings
from ai_audit.db import Database
from ai_audit.evidence import ingest
from ai_audit.main import Context, create_flask
from ai_audit.migrations import migrate
from ai_audit.security import Actor, AuthError

from test_ai_audit import ACME, GLOBEX, a_whole_run, raw

TEST_DB = "scm_ai_audit_pytest_web_db"
PEOPLE = {
    "acme.auditor": {"roles": ["auditor"], "tenant_id": ACME},
    "acme.governor": {"roles": ["ai-governance-admin"], "tenant_id": ACME},
    "acme.operator": {"roles": ["ai-agent-operator"], "tenant_id": ACME},
    "acme.admin": {"roles": ["tenant-admin"], "tenant_id": ACME},
    "acme.viewer": {"roles": ["tenant-viewer"], "tenant_id": ACME},
    "globex.auditor": {"roles": ["auditor"], "tenant_id": GLOBEX},
    "platform.support": {"roles": ["platform-support"]},
    "platform.admin": {"roles": ["platform-admin"]},
    "security.admin": {"roles": ["security-admin"]},
    "lost.auditor": {"roles": ["auditor"], "tenant_id": "99999999-9999-4999-8999-999999999999"},
}


def claims_of(username: str) -> dict:
    c = {"sub": str(uuid.uuid5(uuid.NAMESPACE_DNS, username)), "preferred_username": username, "name": username.title(), "iss": "test",
         "azp": "scm-ai-audit-web", "exp": int(time.time()) + 3600, "roles": PEOPLE[username]["roles"]}
    if PEOPLE[username].get("tenant_id"):
        c["tenant_id"] = PEOPLE[username]["tenant_id"]
    return c


class FakeVerifier:
    def decode(self, token: str, audience):
        if not token.startswith("tok:") or token[4:] not in PEOPLE:
            raise AuthError(401, "INVALID_TOKEN", "The bearer token is not valid: DecodeError")
        return claims_of(token[4:])

    def actor(self, token: str):
        return Actor.from_claims(self.decode(token, None))


@pytest.fixture(scope="module")
def web():
    settings = dataclasses.replace(load_settings(), db_name=TEST_DB, dev_seed=True, tenant_sync_enabled=False, evidence_intake_enabled=False,
                                   outbox_relay_enabled=False, anchor_enabled=False)
    if not settings.db_password:
        pytest.skip("no local MySQL credentials")
    db = Database(settings)
    db.create_database_if_missing()
    with db.tx() as cur:
        cur.execute(f"DROP DATABASE IF EXISTS `{TEST_DB}`")
        cur.execute(f"CREATE DATABASE `{TEST_DB}` CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci")
    db.close()
    db = Database(settings)
    migrate(db, include_dev_seed=True)
    runs = {}
    for tenant in (ACME, GLOBEX):
        run, events = a_whole_run(tenant, f"Reorder for {tenant[:4]}")
        for e in events:
            ingest(db, raw(e))
        runs[tenant] = (run, events)
    ctx = Context(settings, db, FakeVerifier())
    app = create_flask(ctx)
    app.testing = True
    yield {"app": app, "ctx": ctx, "db": db, "settings": settings, "runs": runs}
    db.close()
    cleanup = Database(dataclasses.replace(settings, db_name="information_schema"))
    with cleanup.tx() as cur:
        cur.execute(f"DROP DATABASE IF EXISTS `{TEST_DB}`")
    cleanup.close()


def api(web, method: str, path: str, who: str | None, headers=None, body=None):
    h = dict(headers or {})
    if who:
        h["Authorization"] = "Bearer tok:" + who
    return web["app"].test_client().open(path, method=method, json=body, headers=h)


def signed_in(web, who: str):
    """A browser session of `who`, as the OIDC callback would leave it."""
    sid, csrf = secrets.token_urlsafe(16), secrets.token_urlsafe(16)
    ui.SESSIONS[sid] = {"seen": time.time(), "csrf": csrf, "tenant": None, "flash": None, "claims": claims_of(who), "exp": int(time.time()) + 3600,
                        "access_token": "tok:" + who}
    client = web["app"].test_client()
    with client.session_transaction() as s:
        s["sid"] = sid
    return client, csrf


# ------------------------------------------------------------------------------------------------------------ API

def test_api_needs_a_valid_token_and_a_reader_role(web):
    r = api(web, "GET", "/api/v1/traces", None)
    assert r.status_code == 401 and r.json["errorCode"] == "UNAUTHENTICATED" and r.mimetype == "application/problem+json"
    assert r.headers["WWW-Authenticate"].startswith("Bearer")
    assert api(web, "GET", "/api/v1/traces", "nobody").status_code == 401
    r = api(web, "GET", "/api/v1/traces", "acme.viewer")
    assert r.status_code == 403 and r.json["errorCode"] == "FORBIDDEN"
    r = api(web, "GET", "/api/v1/traces", "platform.support")
    assert r.status_code == 400 and r.json["errorCode"] == "TENANT_REQUIRED"
    r = api(web, "GET", "/api/v1/traces", "acme.auditor", {"X-Tenant-Id": GLOBEX})
    assert r.status_code == 403 and r.json["errorCode"] == "TENANT_MISMATCH"
    assert api(web, "GET", "/api/v1/traces", "lost.auditor").json["errorCode"] == "TENANT_NOT_PROVISIONED"
    r = api(web, "GET", "/api/v1/traces?status=NOPE", "acme.auditor")
    assert r.status_code == 400 and r.json["errorCode"] == "VALIDATION_FAILED" and r.json["violations"][0]["field"] == "status"
    assert api(web, "GET", "/api/v1/traces?size=500", "acme.auditor").status_code == 400
    assert api(web, "GET", "/api/v1/nothing", "acme.auditor").status_code == 404
    assert api(web, "GET", "/api/v1/traces", "acme.auditor").headers["X-Correlation-Id"]


def test_api_reads_a_run_and_its_evidence(web):
    run, events = web["runs"][ACME]
    me = api(web, "GET", "/api/v1/me", "acme.operator").json
    assert me["tenantId"] == ACME and me["canVerify"] is False and me["platform"] is False
    lst = api(web, "GET", "/api/v1/traces?denied=true", "acme.operator").json
    assert [r["runId"] for r in lst["content"]] == [run]
    t = api(web, "GET", f"/api/v1/traces/{run}", "acme.operator").json
    assert t["counts"]["events"] == 13 and len(t["spans"]) == 6 and t["policyDecisions"][0]["reasonCode"] == "TOOL_NOT_GRANTED"
    assert api(web, "GET", f"/api/v1/traces/{run}", "globex.auditor").status_code == 404
    assert api(web, "GET", "/api/v1/traces/not-a-uuid", "acme.auditor").json["errorCode"] == "TRACE_NOT_FOUND"
    ev = api(web, "GET", f"/api/v1/events?run={run}&service=llm-gateway", "acme.auditor").json
    assert ev["totalElements"] == 2 and {e["type"] for e in ev["content"]} == {"ModelCallCompleted"}
    one = api(web, "GET", f"/api/v1/events/{events[0]['eventId']}", "acme.auditor").json
    assert one["contentIntact"] and one["evidence"]["eventType"] == "AgentRunQueued" and one["chain"]["sequence"] == 1
    assert api(web, "GET", "/api/v1/events?service=billing", "acme.auditor").status_code == 400
    ov = api(web, "GET", "/api/v1/overview", "acme.auditor").json
    assert ov["totals"]["runs"] == 1 and ov["chain"]["headSequence"] == 13
    assert {s["service"]: s["events"] for s in api(web, "GET", "/api/v1/sources", "acme.auditor").json} == \
        {"agent-runtime": 5, "llm-gateway": 2, "mcp-gateway": 3, "approval-inbox": 3}
    staff = api(web, "GET", f"/api/v1/traces/{run}", "platform.support", {"X-Tenant-Id": ACME})
    assert staff.status_code == 200
    assert api(web, "GET", "/api/v1/tenants", "acme.auditor").status_code == 403
    assert {t["tenantCode"] for t in api(web, "GET", "/api/v1/tenants", "security.admin").json["tenants"]} >= {"ACME", "GLOBEX"}


def test_api_verify_and_anchor_need_a_checker_role(web):
    for who, h in (("acme.operator", None), ("platform.support", {"X-Tenant-Id": ACME})):
        r = api(web, "POST", "/api/v1/chain/verify", who, h)
        assert r.status_code == 403 and r.json["errorCode"] == "FORBIDDEN", who
    v = api(web, "POST", "/api/v1/chain/verify", "acme.auditor")
    assert v.status_code == 201 and v.json["result"] == "PASSED" and v.json["entriesChecked"] == 13
    x = api(web, "GET", f"/api/v1/checks/{v.json['checkId']}", "acme.operator").json
    assert x["result"] == "PASSED" and x["by"] == "acme.auditor"
    assert api(web, "GET", f"/api/v1/checks/{v.json['checkId']}", "globex.auditor").status_code == 404
    a = api(web, "POST", "/api/v1/chain/anchor", "security.admin", {"X-Tenant-Id": GLOBEX})
    assert a.status_code == 201 and a.json["sequence"] == 13
    again = api(web, "POST", "/api/v1/chain/anchor", "globex.auditor")
    assert again.status_code == 409 and again.json["errorCode"] == "NOTHING_NEW"
    c = api(web, "GET", "/api/v1/chain", "globex.auditor").json
    assert c["lastAnchor"]["sequence"] == 13 and c["lastAnchor"]["by"] == "security.admin"
    assert api(web, "POST", "/api/v1/chain/verify", "acme.governor").status_code == 201
    assert api(web, "POST", "/api/v1/chain/verify", "acme.admin").status_code == 201


# ------------------------------------------------------------------------------------------------------------ UI

def test_ui_pages_render_for_a_tenant_auditor(web):
    run, events = web["runs"][ACME]
    client, _ = signed_in(web, "acme.auditor")
    pages = {"/ui/dashboard": "Evidence chain", "/ui/runs": "Reorder for 7c9e", f"/ui/runs/{run}": "Timeline across the services",
             "/ui/events": "ToolCallDenied", f"/ui/events/{events[4]['eventId']}": "As received", f"/ui/events?run={run}": "of run",
             "/ui/integrity": "Verify the whole chain now", "/ui/me": "Verify and anchor", "/ui/guide": "Words you will meet"}
    for path, text in pages.items():
        r = client.get(path)
        html = r.get_data(as_text=True)
        assert r.status_code == 200, path
        assert text in html, path
        assert "Content-Security-Policy" in r.headers and not re.search(r"<script>|\sstyle=\"|\son\w+=\"", html), path
    run_page = client.get(f"/ui/runs/{run}").get_data(as_text=True)
    assert re.search(r'class="bar bar-agent-runtime o-0 w-\d+', run_page) and "TOOL_NOT_GRANTED" in run_page
    assert client.get("/ui/runs/" + str(uuid.uuid4())).status_code == 404
    assert client.get("/ui/tenants").status_code == 403


def test_ui_verify_and_anchor_buttons(web):
    client, csrf = signed_in(web, "acme.governor")
    assert client.post("/ui/integrity/verify", data={}).status_code == 403  # no CSRF token
    r = client.post("/ui/integrity/verify", data={"_csrf": csrf})
    assert r.status_code == 302 and "/ui/checks/" in r.headers["Location"]
    page = client.get(r.headers["Location"]).get_data(as_text=True)
    assert "All evidence is as it was received" in page and "Verified: all" in page
    r = client.post("/ui/integrity/anchor", data={"_csrf": csrf})
    assert r.status_code == 302 and "Anchored entry #13" in client.get("/ui/integrity").get_data(as_text=True)
    r = client.post("/ui/integrity/anchor", data={"_csrf": csrf}, follow_redirects=True)
    assert "already anchored" in r.get_data(as_text=True)
    op, op_csrf = signed_in(web, "acme.operator")
    assert "Verify the whole chain now" not in op.get("/ui/integrity").get_data(as_text=True)
    checks = web["db"].one("SELECT COUNT(*) AS n FROM integrity_check")["n"]
    refused = op.post("/ui/integrity/verify", data={"_csrf": op_csrf}, follow_redirects=True).get_data(as_text=True)
    assert "FORBIDDEN" in refused and "Verifying and anchoring are for" in refused
    assert web["db"].one("SELECT COUNT(*) AS n FROM integrity_check")["n"] == checks


def test_ui_platform_people_choose_the_tenant(web):
    client, csrf = signed_in(web, "platform.support")
    first = client.get("/ui/runs").get_data(as_text=True)
    assert "Switch" in first
    client.post("/ui/scope", data={"_csrf": csrf, "tenantId": GLOBEX})
    page = client.get("/ui/runs").get_data(as_text=True)
    assert "Reorder for 3f2b" in page and "Reorder for 7c9e" not in page
    assert "ACME" in client.get("/ui/tenants").get_data(as_text=True)
    viewer, _ = signed_in(web, "acme.viewer")
    assert viewer.get("/ui/dashboard").status_code == 403
    anon = web["app"].test_client()
    assert anon.get("/").status_code == 200
    r = anon.get("/ui/runs")
    assert r.status_code == 302 and "/oauth2/authorization/keycloak" in r.headers["Location"]
