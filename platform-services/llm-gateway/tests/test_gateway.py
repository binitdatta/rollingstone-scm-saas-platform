"""The whole gateway in-process: agents call it with the official Anthropic SDK, governors use the REST API and the UI.

Needs the local MySQL (SCM_LOCAL_DB_USER / SCM_LOCAL_DB_PASSWORD from infrastructure/.env). Uses its own two databases,
created at the start and dropped at the end. The provider is the simulated Claude (no network, no cost); Keycloak is
replaced by a stand-in verifier: token "tok:<name>" is the caller of that name below. Nothing goes to Kafka.
"""
from __future__ import annotations

import dataclasses
import re
import secrets
import time
import uuid
from decimal import Decimal

import anthropic
import pytest
from starlette.testclient import TestClient

from llm_gateway import ui
from llm_gateway.config import load_settings
from llm_gateway.db import Database
from llm_gateway.main import build_app
from llm_gateway.security import Actor, AuthError

ACME = "7c9e6679-7425-40de-944b-e07fc1f90ae7"
GLOBEX = "3f2b8e1a-5d4c-4b9a-8e7f-1a2b3c4d5e6f"
GW_DB, COST_DB = "scm_llm_gateway_pytest_db", "scm_ai_cost_pytest_db"
A1, A2, A3 = "scm-test-llm-acme-agent-1", "scm-test-llm-acme-agent-2", "scm-test-llm-acme-agent-3"
CALLERS = {
    "agent1": {"azp": A1, "roles": ["ai-agent"], "tenant_id": ACME},
    "agent2": {"azp": A2, "roles": ["ai-agent"], "tenant_id": ACME},
    "agent3": {"azp": A3, "roles": ["ai-agent"], "tenant_id": ACME},
    "globex.agent": {"azp": "scm-test-llm-globex-agent", "roles": ["ai-agent"], "tenant_id": GLOBEX},
    "no-role": {"azp": "scm-test-llm-acme-no-role", "roles": [], "tenant_id": ACME},
    "acme.governor": {"roles": ["ai-governance-admin"], "tenant_id": ACME},
    "acme.viewer": {"roles": ["tenant-viewer"], "tenant_id": ACME},
    "acme.finance": {"roles": ["finance-analyst"], "tenant_id": ACME},
    "acme.orders": {"roles": ["order-manager"], "tenant_id": ACME},
    "globex.governor": {"roles": ["ai-governance-admin"], "tenant_id": GLOBEX},
    "platform.support": {"roles": ["platform-support"]},
    "platform.admin": {"roles": ["platform-admin"]},
}


def claims_of(name: str) -> dict:
    c = CALLERS[name]
    out = {"sub": str(uuid.uuid5(uuid.NAMESPACE_DNS, name)), "preferred_username": name if "azp" not in c else "service-account-" + c["azp"],
           "name": name.title(), "iss": "test", "azp": c.get("azp", "scm-llm-gateway-web"), "exp": int(time.time()) + 3600, "roles": c["roles"]}
    if c.get("tenant_id"):
        out["tenant_id"] = c["tenant_id"]
    return out


class FakeVerifier:
    def decode(self, token: str, audience):
        if not token.startswith("tok:") or token[4:] not in CALLERS:
            raise AuthError(401, "INVALID_TOKEN", "The bearer token is not valid: DecodeError")
        return claims_of(token[4:])

    def actor(self, token: str) -> Actor:
        return Actor.from_claims(self.decode(token, None))


def _drop(settings):
    db = Database(settings, "information_schema", settings.gateway_db_user, settings.gateway_db_password, size=1)
    with db.tx() as cur:
        for name in (GW_DB, COST_DB):
            cur.execute(f"DROP DATABASE IF EXISTS `{name}`")
    db.close()


@pytest.fixture(scope="module")
def gw():
    settings = dataclasses.replace(load_settings(), gateway_db=GW_DB, cost_db=COST_DB, tenant_sync_enabled=False, outbox_relay_enabled=False,
                                   provider_mode="SIMULATED", dev_seed=True)
    if not settings.gateway_db_password:
        pytest.skip("no local MySQL credentials")
    _drop(settings)
    app, ctx = build_app(settings, start_workers=False)
    ctx.verifier = FakeVerifier()
    with TestClient(app) as client:
        yield {"client": client, "ctx": ctx, "settings": settings}
    _drop(settings)


def sdk(gw, who: str) -> anthropic.Anthropic:
    return anthropic.Anthropic(api_key="tok:" + who, base_url="http://testserver", http_client=gw["client"], max_retries=0)


def ask(gw, who: str, text: str, **kw):
    return sdk(gw, who).messages.with_raw_response.create(model=kw.pop("model", "claude-haiku-5-5"), max_tokens=kw.pop("max_tokens", 1024),
                                                         messages=[{"role": "user", "content": text}], **kw)


def api(gw, method: str, path: str, who: str | None, body=None, headers=None):
    h = dict(headers or {})
    if who:
        h["Authorization"] = "Bearer tok:" + who
    return gw["client"].request(method, path, json=body, headers=h)


def row(gw, which: str, sql: str, args=()):
    db = gw["ctx"].gateway_db if which == "gw" else gw["ctx"].cost_db
    return db.all(sql, args)


def signed_in(gw, who: str):
    sid, csrf = secrets.token_urlsafe(16), secrets.token_urlsafe(16)
    ui.SESSIONS[sid] = {"seen": time.time(), "csrf": csrf, "tenant": None, "flash": None, "claims": claims_of(who), "exp": int(time.time()) + 3600,
                        "access_token": "tok:" + who}
    flask_app = gw["ctx"].flask_app
    with flask_app.test_client() as c:
        with c.session_transaction() as s:
            s["sid"] = sid
        cookie = c.get_cookie("LLMGW_SESSION").value
    gw["client"].cookies.set("LLMGW_SESSION", cookie)
    return csrf


# ------------------------------------------------------------------------------------------------- the Messages API

def test_health_and_provisioning(gw):
    h = gw["client"].get("/actuator/health").json()
    assert h["status"] == "UP" and h["components"]["provider"]["details"]["mode"] == "SIMULATED"
    tenants = {r["tenant_code"] for r in row(gw, "gw", "SELECT tenant_code FROM tenant_registry WHERE status='ACTIVE'")}
    assert {"ACME", "GLOBEX"} <= tenants
    assert row(gw, "cost", "SELECT COUNT(*) AS n FROM budget_policy WHERE tenant_id=%s AND lifecycle_status='ACTIVE'", (ACME,))[0]["n"] == 2


def test_an_agent_calls_claude_through_the_gateway_and_pays_for_it(gw):
    raw = ask(gw, "agent1", "simulate:text Hello from the gateway", model="claude-haiku-5-5")
    msg = raw.parse()
    assert msg.content[0].text == "Hello from the gateway" and msg.stop_reason == "end_turn"
    assert msg.model == "claude-opus-5-5"                                  # routed to the agent's model, whatever the request named
    assert raw.headers["x-scm-routed-model"] == "claude-opus-5-5" and raw.headers["x-scm-provider"] == "SIMULATED"
    rid = raw.headers["x-scm-request-id"]
    [r] = row(gw, "gw", "SELECT * FROM model_request WHERE request_uuid=%s", (uuid.UUID(rid).bytes,))
    assert r["status"] == "COMPLETED" and r["requested_model"] == "claude-haiku-5-5" and r["served_model"] == "claude-opus-5-5"
    assert r["actual_cost"] > 0 and r["estimated_cost"] >= r["actual_cost"] and r["agent_client_id"] == A1
    u = msg.usage
    assert not u.cache_read_input_tokens and not u.cache_creation_input_tokens   # nothing marked for caching
    expected = (Decimal(u.input_tokens) * 4 + Decimal(u.output_tokens) * 20) / 1_000_000
    assert r["actual_cost"] == expected.quantize(Decimal("0.000001"))
    res = row(gw, "cost", "SELECT status, settled_amount FROM budget_reservation WHERE request_uuid=%s", (uuid.UUID(rid).bytes,))
    assert len(res) == 4 and {x["status"] for x in res} == {"SETTLED"} and {x["settled_amount"] for x in res} == {r["actual_cost"]}
    charges = row(gw, "cost", "SELECT SUM(rc.amount) AS s FROM rated_charge rc JOIN usage_component uc ON uc.id=rc.component_id "
                  "JOIN usage_event ue ON ue.id=uc.event_id WHERE ue.request_uuid=%s",
                  (uuid.UUID(rid).bytes,))
    assert charges[0]["s"] == r["actual_cost"]
    detail = api(gw, "GET", f"/api/v1/requests/{rid}", "acme.viewer").json()
    assert "fallbacks: default" in detail["routing"][0]["reason"] or detail["routing"][0]["model"] == "claude-opus-5-5"
    assert detail["status"] == "COMPLETED" and detail["attempts"][0]["usage"][0]["model"] == "claude-opus-5-5"


def test_streaming_through_the_sdk(gw):
    with sdk(gw, "agent1").messages.stream(model="claude-opus-5-5", max_tokens=512,
                                           messages=[{"role": "user", "content": "simulate:text streamed words here"}]) as s:
        text = "".join(s.text_stream)
        final = s.get_final_message()
    assert text == "streamed words here" and final.stop_reason == "end_turn" and final.usage.output_tokens > 0
    [r] = row(gw, "gw", "SELECT status, stream_mode, actual_cost FROM model_request WHERE agent_client_id=%s ORDER BY id DESC LIMIT 1", (A1,))
    assert r["status"] == "COMPLETED" and r["stream_mode"] == 1 and r["actual_cost"] > 0


def test_tool_use_comes_back_as_the_api_shapes_it(gw):
    msg = ask(gw, "agent1", 'simulate:tool check_stock {"sku": "COLA-330-CAN"}',
              tools=[{"name": "check_stock", "description": "Stock of a SKU", "input_schema": {"type": "object", "properties": {"sku": {"type": "string"}}}}]).parse()
    assert msg.stop_reason == "tool_use"
    [tool] = [b for b in msg.content if b.type == "tool_use"]
    assert tool.name == "check_stock" and tool.input == {"sku": "COLA-330-CAN"}


def test_the_gateway_adds_refusal_fallbacks_and_bills_each_attempt(gw):
    raw = ask(gw, "agent1", "simulate:fallback")
    msg = raw.parse()
    assert msg.model == "claude-opus-4-8"
    rid = uuid.UUID(raw.headers["x-scm-request-id"]).bytes
    [r] = row(gw, "gw", "SELECT * FROM model_request WHERE request_uuid=%s", (rid,))
    assert r["routed_model"] == "claude-opus-5-5" and r["served_model"] == "claude-opus-4-8"
    usage = row(gw, "gw", "SELECT u.iteration_type, u.model_code, u.cost_amount FROM model_usage u JOIN model_attempt a ON a.id=u.attempt_id "
                          "WHERE a.request_id=%s ORDER BY u.iteration_no", (r["id"],))
    assert [(u["iteration_type"], u["model_code"]) for u in usage] == [("message", "claude-opus-5-5"), ("fallback_message", "claude-opus-4-8")]
    assert sum(u["cost_amount"] for u in usage) == r["actual_cost"]


def test_a_refusal_is_recorded(gw):
    msg = ask(gw, "agent1", "simulate:refusal").parse()
    assert msg.stop_reason == "refusal"
    [r] = row(gw, "gw", "SELECT status, stop_reason FROM model_request WHERE agent_client_id=%s ORDER BY id DESC LIMIT 1", (A1,))
    assert r["status"] == "REFUSAL" and r["stop_reason"] == "refusal"


def test_a_provider_error_releases_the_reservation(gw):
    with pytest.raises(anthropic.APIStatusError) as e:
        ask(gw, "agent1", "simulate:error 529")
    assert e.value.status_code == 529 and e.value.response.headers.get("retry-after") == "1"
    rid = uuid.UUID(e.value.response.headers["x-scm-request-id"]).bytes
    [r] = row(gw, "gw", "SELECT status, http_status, actual_cost FROM model_request WHERE request_uuid=%s", (rid,))
    assert r["status"] == "PROVIDER_ERROR" and r["http_status"] == 529 and not r["actual_cost"]
    assert {x["status"] for x in row(gw, "cost", "SELECT status FROM budget_reservation WHERE request_uuid=%s", (rid,))} == {"RELEASED"}


def test_only_agents_with_a_tenant_may_call(gw):
    with pytest.raises(anthropic.AuthenticationError):
        sdk(gw, "x").messages.create(model="m", max_tokens=5, messages=[{"role": "user", "content": "hi"}])
    with pytest.raises(anthropic.PermissionDeniedError) as e:
        ask(gw, "no-role", "hi")
    assert e.value.body["error"]["errorCode"] == "NOT_AN_AGENT"
    with pytest.raises(anthropic.PermissionDeniedError):
        ask(gw, "acme.governor", "hi")
    r = gw["client"].post("/v1/messages", content=b"{}", headers={"Authorization": "Bearer tok:agent1", "content-type": "application/json"})
    assert r.status_code == 400 and r.json()["type"] == "error" and r.json()["error"]["type"] == "invalid_request_error"
    r = gw["client"].get("/v1/models", headers={"Authorization": "Bearer tok:agent1"})
    assert r.status_code == 404 and r.json()["error"]["type"] == "not_found_error"


def test_budgets_stop_a_call_before_it_costs_anything_and_overrides_lift_it(gw):
    ask(gw, "agent2", "simulate:text first call creates the budget")
    r = api(gw, "PUT", f"/api/v1/budgets/agents/{A2}", "acme.governor", {"daily": "0.01", "monthly": "5", "reason": "test the hard stop"})
    assert r.status_code == 200, r.text
    with pytest.raises(anthropic.APIStatusError) as e:
        ask(gw, "agent2", "simulate:text this one is refused", max_tokens=4096)
    assert e.value.status_code == 402 and e.value.body["error"]["type"] == "billing_error"
    assert e.value.body["error"]["errorCode"] == "BUDGET_EXHAUSTED" and e.value.response.headers.get("x-should-retry") == "false"
    rid = uuid.UUID(e.value.response.headers["x-scm-request-id"]).bytes
    [rq] = row(gw, "gw", "SELECT status FROM model_request WHERE request_uuid=%s", (rid,))
    assert rq["status"] == "REFUSED_BUDGET"
    assert not row(gw, "cost", "SELECT id FROM budget_reservation WHERE request_uuid=%s", (rid,))
    assert row(gw, "cost", "SELECT COUNT(*) AS n FROM budget_alert a JOIN budget_threshold t ON t.id=a.threshold_id "
                          "WHERE a.tenant_id=%s AND t.action_code='BLOCK'", (ACME,))[0]["n"] >= 1
    r = api(gw, "POST", "/api/v1/budgets/overrides", "acme.governor",
            {"scope": "AGENT", "agentClientId": A2, "period": "DAY", "extraUsd": "2", "hours": 2, "reason": "month-end close"})
    assert r.status_code == 201, r.text
    assert ask(gw, "agent2", "simulate:text now it passes", max_tokens=4096).parse().content[0].text == "now it passes"


def test_governors_choose_each_agents_model(gw):
    r = api(gw, "PUT", f"/api/v1/agents/{A3}/model", "acme.governor", {"model": "claude-haiku-5-5", "reason": "simple lookups"})
    assert r.status_code == 200 and r.json()["model"] == "claude-haiku-5-5"
    raw = ask(gw, "agent3", "simulate:text cheap", model="claude-opus-5-5")
    assert raw.parse().model == "claude-haiku-5-5"
    [rq] = row(gw, "gw", "SELECT routed_model FROM model_request WHERE request_uuid=%s", (uuid.UUID(raw.headers["x-scm-request-id"]).bytes,))
    assert rq["routed_model"] == "claude-haiku-5-5"
    assert api(gw, "PUT", f"/api/v1/agents/{A3}/model", "acme.viewer", {"model": "claude-sonnet-5-5", "reason": "not allowed"}).status_code == 403
    assert api(gw, "PUT", f"/api/v1/agents/{A3}/model", "acme.governor", {"model": "gpt-9", "reason": "nope nope"}).status_code == 400
    assert api(gw, "PUT", f"/api/v1/agents/{A3}/model", "acme.governor", {"model": "claude-sonnet-5-5", "reason": "x"}).status_code == 400
    r = api(gw, "DELETE", f"/api/v1/agents/{A3}/model?reason=back%20to%20default", "acme.governor")
    assert r.status_code == 200 and r.json()["model"] == "claude-opus-5-5"
    assert ask(gw, "agent3", "simulate:text default again").parse().model == "claude-opus-5-5"
    hist = api(gw, "GET", f"/api/v1/agents/{A3}", "acme.viewer").json()["routingHistory"]
    assert [(h["version"], h["model"], h["status"]) for h in hist] == [(1, "claude-haiku-5-5", "ARCHIVED")]   # a reset archives, no new version


def test_tenants_are_kept_apart(gw):
    ask(gw, "globex.agent", "simulate:text globex call")
    acme = api(gw, "GET", "/api/v1/requests?size=100", "acme.viewer").json()
    assert all(x["agentClientId"].startswith("scm-test-llm-acme") for x in acme["content"])
    globex = api(gw, "GET", "/api/v1/requests", "globex.governor").json()
    assert globex["totalElements"] == 1
    assert api(gw, "GET", "/api/v1/requests", "acme.viewer", headers={"X-Tenant-Id": GLOBEX}).status_code == 403
    assert api(gw, "GET", "/api/v1/requests", "platform.support").status_code == 400
    assert api(gw, "GET", "/api/v1/requests", "platform.support", headers={"X-Tenant-Id": GLOBEX}).json()["totalElements"] == 1


def test_rest_api_roles_and_reads(gw):
    assert api(gw, "GET", "/api/v1/dashboard", None).status_code == 401
    assert api(gw, "GET", "/api/v1/dashboard", "acme.orders").status_code == 403
    assert api(gw, "GET", "/api/v1/dashboard", "agent1").json()["errorCode"] == "FORBIDDEN"      # agents use /v1/messages only
    d = api(gw, "GET", "/api/v1/dashboard", "acme.finance").json()
    assert d["callsToday"] >= 8 and d["tenantBudget"]["day"]["committed"]
    assert api(gw, "GET", "/api/v1/requests?status=NOPE", "acme.viewer").json()["errorCode"] == "INVALID_PARAMETER"
    models = api(gw, "GET", "/api/v1/models", "acme.viewer").json()
    assert {m["model"] for m in models if m["deployable"]} == {"claude-opus-5-5", "claude-sonnet-5-5", "claude-haiku-5-5"}
    b = api(gw, "GET", "/api/v1/budgets", "acme.viewer").json()
    assert b["tenant"]["day"]["limit"] and any(a["agentClientId"] == A2 for a in b["agents"])
    assert api(gw, "PUT", "/api/v1/budgets/tenant", "acme.governor", {"daily": "50", "monthly": "10", "reason": "daily over monthly"}).status_code == 400
    assert api(gw, "PUT", "/api/v1/budgets/tenant", "platform.support", {"daily": "50", "reason": "support cannot"},
               {"X-Tenant-Id": ACME}).status_code == 403
    r = api(gw, "PUT", "/api/v1/budgets/tenant", "acme.governor", {"daily": "40", "reason": "more agents this quarter"})
    assert r.status_code == 200 and r.json()["DAY"]["limit"] == "40.00"
    assert api(gw, "PUT", "/api/v1/budgets/tenant", "acme.governor", {"daily": "40", "reason": "same again"}).status_code == 409
    assert api(gw, "GET", "/api/v1/me", "acme.governor").json()["canGovern"] is True


def test_evidence_is_append_only_and_events_are_written(gw):
    with pytest.raises(Exception):
        with gw["ctx"].gateway_db.tx() as cur:
            cur.execute("UPDATE model_usage SET output_tokens=0")
    with pytest.raises(Exception):
        with gw["ctx"].cost_db.tx() as cur:
            cur.execute("DELETE FROM rated_charge")
    types = {r["event_type"] for r in row(gw, "gw", "SELECT DISTINCT event_type FROM outbox_event")}
    assert {"ModelCallCompleted", "ModelCallFailed", "ModelCallRefused", "ModelRoutingChanged", "ModelRoutingReset"} <= types
    ctypes = {r["event_type"] for r in row(gw, "cost", "SELECT DISTINCT event_type FROM outbox_event")}
    assert {"BudgetChanged", "BudgetOverrideGranted", "BudgetExhausted"} <= ctypes
    # the audit envelope meets audit-service's AI contract (AuditEnvelope.Ai): agentId and executionId are required
    import json as _json
    for r in row(gw, "gw", "SELECT payload FROM outbox_event WHERE event_type IN ('ModelCallCompleted','ModelCallFailed','ModelCallRefused')"):
        ai = _json.loads(r["payload"])["audit"]["ai"]
        assert ai["agentId"].startswith("scm-test-llm-") and uuid.UUID(ai["executionId"]) and ai["currency"] == "USD"
        assert re.fullmatch(r"[0-9a-f]{64}", ai["promptHash"]) and ai["modelName"].startswith("claude-")
        assert "responseHash" not in ai or re.fullmatch(r"[0-9a-f]{64}", ai["responseHash"])
    # no prompt text anywhere: the simulated reply echoes "simulate:", so look for the request's words in every text column
    assert not row(gw, "gw", "SELECT event_type FROM outbox_event WHERE payload LIKE %s", ("%globex call%",))


# ---------------------------------------------------------------------------------------------------------- the UI

PAGES = ["/ui/dashboard", "/ui/agents", f"/ui/agents/{A1}", "/ui/requests", f"/ui/requests?agent={A2}&status=COMPLETED", "/ui/budgets",
         "/ui/models", "/ui/routing", "/ui/me", "/ui/guide"]


def test_ui_pages_render_for_a_governor(gw):
    signed_in(gw, "acme.governor")
    for p in PAGES:
        r = gw["client"].get(p)
        assert r.status_code == 200, (p, r.status_code, r.text[:500])
        assert "Content-Security-Policy" in r.headers and 'style="' not in r.text, p
    rid = api(gw, "GET", "/api/v1/requests?size=1", "acme.viewer").json()["content"][0]["requestId"]
    assert gw["client"].get(f"/ui/requests/{rid}").status_code == 200
    assert gw["client"].get("/").status_code == 200 and gw["client"].get("/ui/guide").status_code == 200
    gw["client"].cookies.clear()


def test_ui_forms_change_models_and_budgets(gw):
    csrf = signed_in(gw, "acme.governor")
    c = gw["client"]
    r = c.post(f"/ui/agents/{A1}/model", data={"_csrf": csrf, "model": "claude-sonnet-5-5", "reason": "routine work"}, follow_redirects=True)
    assert r.status_code == 200 and "now uses claude-sonnet-5-5" in r.text
    r = c.post(f"/ui/agents/{A1}/model", data={"_csrf": csrf, "model": "__default__", "reason": "back again"}, follow_redirects=True)
    assert "tenant default" in r.text
    r = c.post(f"/ui/agents/{A1}/budget", data={"_csrf": csrf, "daily": "3", "monthly": "30", "reason": "set from the UI"}, follow_redirects=True)
    assert "Budget changed" in r.text
    r = c.post("/ui/budgets/overrides", data={"_csrf": csrf, "scope": "TENANT", "period": "MONTH", "extraUsd": "10", "hours": "24",
                                              "reason": "quarter end"}, follow_redirects=True)
    assert "Override granted" in r.text
    r = c.post(f"/ui/agents/{A1}/budget", data={"_csrf": "wrong", "daily": "4", "reason": "no csrf"})
    assert r.status_code in (400, 403)
    c.cookies.clear()
    signed_in(gw, "acme.viewer")
    page = c.get(f"/ui/agents/{A1}").text
    assert "Change the model" not in page
    r = c.post(f"/ui/agents/{A1}/budget", data={"_csrf": re.search(r'name="_csrf" value="([^"]+)"', page).group(1), "daily": "4", "reason": "viewer tries"},
               follow_redirects=True)
    assert "needs one of the roles" in r.text
    c.cookies.clear()


def test_ui_staff_pages(gw):
    signed_in(gw, "platform.support")
    c = gw["client"]
    assert c.get("/ui/tenants").status_code == 200
    page = c.get("/ui/dashboard").text
    assert "Tenant <strong>ACME</strong>" in page                         # staff start on the first active tenant
    csrf = re.search(r'name="_csrf" value="([^"]+)"', page).group(1)
    r = c.post("/ui/scope", data={"_csrf": csrf, "tenantId": GLOBEX}, follow_redirects=True)
    assert r.status_code == 200 and "Tenant <strong>GLOBEX</strong>" in r.text and "read only" in r.text
    c.cookies.clear()
    signed_in(gw, "acme.viewer")
    assert c.get("/ui/tenants").status_code == 403
    c.cookies.clear()
    assert c.get("/ui/dashboard", follow_redirects=False).status_code in (302, 303)
