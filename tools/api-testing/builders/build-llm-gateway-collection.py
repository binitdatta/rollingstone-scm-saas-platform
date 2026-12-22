#!/usr/bin/env python3
"""Generates postman/llm-gateway/ (the collection and the local environment) from this file.

Edit the requests here, not in the JSON: the JSON is overwritten.

    python3 tools/api-testing/builders/build-llm-gateway-collection.py
    cd tools/api-testing && ./run-llm-gateway.sh

What the run checks, with real Keycloak tokens against a running gateway (SIMULATED provider: no cost):
  1. the door: only clients with the ai-agent role and a tenant may call POST /v1/messages; errors in the Claude API's shape;
  2. calls: a plain reply, a tool call, a stream, a refusal, a refusal fallback billed per attempt, a provider error;
     every call is routed to the agent's model whatever the request names, and recorded with its usage and cost;
  3. governance: an AI governance admin gives an agent Sonnet 5.5 and resets it; the next calls follow;
  4. hard stop: a tiny daily budget refuses a call with 402 BUDGET_EXHAUSTED before it reaches the provider, an override
     lets the next call through, the budget is restored;
  5. reads per role and tenant, and the gateway's AI events in audit-service.
Re-runnable: it restores agent 2's model and daily budget; overrides expire after an hour. Python standard library only.
"""
import json, os, re, sys

ROOT = sys.argv[1] if len(sys.argv) > 1 else os.path.abspath(os.path.join(os.path.dirname(__file__), "..", "..", ".."))
OUT = os.path.join(ROOT, "postman", "llm-gateway")
ACME = "7c9e6679-7425-40de-944b-e07fc1f90ae7"
GLOBEX = "3f2b8e1a-5d4c-4b9a-8e7f-1a2b3c4d5e6f"
AUD = "scm-llm-gateway"
A1, A2 = "scm-test-llm-acme-agent-1", "scm-test-llm-acme-agent-2"


def body_of(b):
    if b is None:
        return None
    raw = b if isinstance(b, str) else json.dumps(b, indent=2)
    return {"mode": "raw", "raw": raw, "options": {"raw": {"language": "json"}}}


def req(name, method, path, token=None, body=None, tests=(), tenant=None, pre=None, base="{{baseUrl}}", headers=None, desc=None):
    h = []
    if tenant:
        h.append({"key": "X-Tenant-Id", "value": tenant})
    for k, v in (headers or {}).items():
        h.append({"key": k, "value": v})
    if body is not None:
        h.append({"key": "Content-Type", "value": "application/json"})
    r = {"method": method, "header": h,
         "auth": {"type": "bearer", "bearer": [{"key": "token", "value": "{{" + token + "}}", "type": "string"}]} if token else {"type": "noauth"},
         "url": base + path}
    if body is not None:
        r["body"] = body_of(body)
    if desc:
        r["description"] = desc
    ev = []
    if pre:
        ev.append({"listen": "prerequest", "script": {"type": "text/javascript", "exec": pre if isinstance(pre, list) else [pre]}})
    ev.append({"listen": "test", "script": {"type": "text/javascript", "exec": list(tests)}})
    return {"name": name, "request": r, "event": ev}


def st(code):
    return f'pm.test("HTTP {code}", () => pm.response.to.have.status({code}));'


def err(code):
    return f'pm.test("errorCode {code}", () => pm.expect(pm.response.json().errorCode).to.eql("{code}"));'


def ok(expr, label):
    expr = re.sub(r'"([^"]*\{\{[^"]*)"', lambda m: 'pm.variables.replaceIn("' + m.group(1) + '")', expr)
    return f'pm.test({json.dumps(label)}, () => pm.expect({expr}).to.be.true);'


def eq(expr, value, label=None):
    v = json.dumps(value)
    if isinstance(value, str) and "{{" in value:
        v = "pm.variables.replaceIn(" + json.dumps(value) + ")"
    return f'pm.test({json.dumps(label or (expr + " = " + str(value)))}, () => pm.expect({expr}).to.eql({v}));'


def setv(var, expr):
    return f'pm.collectionVariables.set("{var}", {expr});'


J = "const j = pm.response.json();"
PROBLEM = 'pm.test("RFC 9457 problem+json", () => pm.expect(pm.response.headers.get("Content-Type")).to.include("application/problem+json"));'


def neg(name, method, path, token, code, error, body=None, **kw):
    return req("NEG " + name, method, path, token, body, [st(code), err(error), PROBLEM], **kw)


def poll(name, method, path, token, until, tests=(), base="{{baseUrl}}", tenant=None, tries=40):
    """Repeat (1 s apart, at most `tries` times) until the JS condition `until` holds on j (the JSON answer), then test."""
    return req(name, method, path, token, None,
               ["let j = {}; try { j = pm.response.json(); } catch (e) {}",
                "const polls = Number(pm.collectionVariables.get('polls') || 0);",
                f"if (!({until}) && polls < {tries}) {{ pm.collectionVariables.set('polls', polls + 1); const t = Date.now() + 1000; "
                "while (Date.now() < t) {} pm.execution.setNextRequest(pm.info.requestName); return; }",
                "pm.collectionVariables.set('polls', 0);",
                f"pm.test({json.dumps('reached: ' + until)}, () => pm.expect({until}).to.be.true);"] + list(tests), base=base, tenant=tenant)


# ----------------------------------------------------------------------------------------------- tokens
T = [  # (label, var, client suffix, role, tenant)
    ("ACME agent 1", "ag1", "acme-agent-1", "ai-agent", ACME),
    ("ACME agent 2", "ag2", "acme-agent-2", "ai-agent", ACME),
    ("ACME client without ai-agent", "noRole", "acme-no-role", "tenant-viewer", ACME),
    ("GLOBEX agent", "gxAgent", "globex-agent", "ai-agent", GLOBEX),
    ("platform admin", "pAdmin", "platform-admin", "platform-admin", None),
    ("platform support", "pSupport", "platform-support", "platform-support", None),
    ("ACME AI governance admin", "gov", "acme-governor", "ai-governance-admin", ACME),
    ("ACME AI agent operator", "op", "acme-operator", "ai-agent-operator", ACME),
    ("ACME tenant admin", "tAdmin", "acme-admin", "tenant-admin", ACME),
    ("ACME finance analyst", "fin", "acme-finance", "finance-analyst", ACME),
    ("ACME viewer", "viewer", "acme-viewer", "tenant-viewer", ACME),
    ("ACME order manager (no gateway role)", "orders", "acme-orders", "order-manager", ACME),
    ("GLOBEX AI governance admin", "gxGov", "globex-governor", "ai-governance-admin", GLOBEX),
]
TOKENS = [(l, v, "scm-test-llm-" + s, re.sub(r"-(\w)", lambda m: m.group(1).upper(), "llm-" + s) + "Secret", r, t, AUD) for l, v, s, r, t in T]
TOKENS.append(("audit reader (security-admin)", "tAudit", "scm-test-security-admin", "auditSecurityAdminSecret", None, None, None))

RUN_PRE = ['pm.collectionVariables.set("runId", Date.now().toString(36).toUpperCase());',
           'pm.collectionVariables.set("runUuid", pm.variables.replaceIn("{{$guid}}"));']


def token(label, var, cid, secret, role, tenant, audience, first=False):
    tests = [st(200), "const t = pm.response.json().access_token;", setv(var, "t")]
    if audience:
        tests += ["const claims = JSON.parse(Buffer.from(t.split('.')[1], 'base64').toString());",
                  f'pm.test("audience includes {audience}", () => pm.expect([].concat(claims.aud)).to.include("{audience}"));',
                  f'pm.test("roles include {role}", () => pm.expect(claims.roles).to.include("{role}"));']
        tests.append(eq("claims.tenant_id", tenant, "tenant_id claim") if tenant else
                     'pm.test("no tenant_id claim", () => pm.expect(claims.tenant_id).to.be.undefined);')
    return {"name": "Token: " + label,
            "request": {"method": "POST", "header": [{"key": "Content-Type", "value": "application/x-www-form-urlencoded"}],
                        "body": {"mode": "urlencoded", "urlencoded": [
                            {"key": "grant_type", "value": "client_credentials"}, {"key": "client_id", "value": cid},
                            {"key": "client_secret", "value": "{{" + secret + "}}"}]},
                        "url": {"raw": "{{tokenUrl}}", "host": ["{{tokenUrl}}"]}, "auth": {"type": "noauth"},
                        "description": f"client_credentials token for `{cid}`. The secret is injected from infrastructure/.env by "
                                       "tools/api-testing/run-llm-gateway.sh."},
            "event": ([{"listen": "prerequest", "script": {"type": "text/javascript", "exec": RUN_PRE}}] if first else [])
                     + [{"listen": "test", "script": {"type": "text/javascript", "exec": tests}}]}


tokens = [token(*t, first=(i == 0)) for i, t in enumerate(TOKENS)]

# ----------------------------------------------------------------------------------------------- the Messages API
AH = {"anthropic-version": "2023-06-01", "X-Agent-Run-Id": "{{runUuid}}", "X-Correlation-Id": "nm-llm-{{runId}}"}


def msg(text, model="claude-haiku-5-5", max_tokens=1024, **extra):
    return {"model": model, "max_tokens": max_tokens, "messages": [{"role": "user", "content": text}], **extra}


def claude(name, token, body, tests, headers=None):
    return req(name, "POST", "/v1/messages", token, body, list(tests), headers={**AH, **(headers or {})})


def claude_err(name, token, body, code, etype, error_code=None, headers=None):
    t = [st(code), J, eq("j.type", "error"), eq("j.error.type", etype)]
    if error_code:
        t.append(eq("j.error.errorCode", error_code))
    return claude("NEG " + name, token, body, t, headers)


ROUTED = 'pm.test("routed by the gateway", () => pm.expect(pm.response.headers.get("x-scm-request-id")).to.match(/^[0-9a-f-]{36}$/));'


def keep(var):
    return setv(var, 'pm.response.headers.get("x-scm-request-id")')


door = [
    claude_err("no token", None, msg("hi"), 401, "authentication_error", "UNAUTHENTICATED"),
    claude_err("a person, not an agent", "gov", msg("hi"), 403, "permission_error", "NOT_AN_AGENT"),
    claude_err("a client without ai-agent", "noRole", msg("hi"), 403, "permission_error", "NOT_AN_AGENT"),
    claude_err("max_tokens missing", "ag1", {"model": "claude-opus-5-5", "messages": [{"role": "user", "content": "hi"}]}, 400,
               "invalid_request_error"),
    claude_err("no messages", "ag1", {"model": "claude-opus-5-5", "max_tokens": 10, "messages": []}, 400, "invalid_request_error"),
    req("NEG other Claude endpoints are not served", "GET", "/v1/models", "ag1", None, [st(404), J, eq("j.error.type", "not_found_error")]),
    req("Health (public)", "GET", "/actuator/health", None, None, [st(200), J, eq("j.status", "UP"), eq("j.components.provider.details.mode", "SIMULATED")]),
]

calls = [
    claude("Plain reply, routed to Opus 5.5 whatever the request names", "ag1", msg("simulate:text Hello from newman"),
           [st(200), J, ROUTED, eq("j.type", "message"), eq("j.content[0].text", "Hello from newman"), eq("j.model", "claude-opus-5-5"),
            eq('pm.response.headers.get("x-scm-routed-model")', "claude-opus-5-5"), ok("Number(pm.response.headers.get('x-scm-reserved-usd')) > 0", "reserved"),
            ok("j.usage.input_tokens > 0 && j.usage.output_tokens > 0", "usage"), keep("plainId")]),
    req("The call is recorded with its cost and settled reservations", "GET", "/api/v1/requests/{{plainId}}", "viewer", None,
        [st(200), J, eq("j.status", "COMPLETED"), eq("j.requestedModel", "claude-haiku-5-5"), eq("j.routedModel", "claude-opus-5-5"),
         eq("j.agentClientId", A1), eq("j.agentRunId", "{{runUuid}}"), ok("Number(j.costUsd) > 0", "cost"),
         ok("Number(j.reservedUsd) >= Number(j.costUsd)", "reserved >= cost"), eq("j.reservations.length", 4),
         ok("j.reservations.every(r => r.status === 'SETTLED')", "4 settled reservations (agent and tenant, day and month)"),
         ok("j.charges.some(c => c.category === 'OUTPUT')", "an OUTPUT charge"),
         ok("Math.abs(j.charges.reduce((s, c) => s + Number(c.amount), 0) - Number(j.costUsd)) < 0.000002", "charges add up to the cost"),
         ok("j.routing[0].reason.includes('claude-haiku-5-5')", "the decision says what the request named"), eq("j.inputHash.length", 64)]),
    claude("Tool use", "ag1", msg('simulate:tool check_stock {"sku": "COLA-330-CAN"}',
                                  tools=[{"name": "check_stock", "description": "Stock on hand of a SKU",
                                          "input_schema": {"type": "object", "properties": {"sku": {"type": "string"}}, "required": ["sku"]}}]),
           [st(200), J, eq("j.stop_reason", "tool_use"), ok("j.content.some(b => b.type === 'tool_use' && b.name === 'check_stock' && b.input.sku === 'COLA-330-CAN')",
                                                           "a tool_use block with the input")]),
    claude("Streaming (server-sent events)", "ag1", msg("simulate:text streamed through", stream=True),
           [st(200), ROUTED, 'pm.test("event stream", () => pm.expect(pm.response.headers.get("Content-Type")).to.include("text/event-stream"));',
            'pm.test("ends with message_stop", () => pm.expect(pm.response.text()).to.include("event: message_stop"));',
            'pm.test("carries the text", () => pm.expect(pm.response.text()).to.include("streamed through"));', keep("streamId")]),
    req("The stream was metered", "GET", "/api/v1/requests/{{streamId}}", "viewer", None,
        [st(200), J, eq("j.status", "COMPLETED"), eq("j.stream", True), ok("Number(j.costUsd) > 0", "cost"), eq("j.stopReason", "end_turn")]),
    claude("A refusal", "ag1", msg("simulate:refusal"), [st(200), J, eq("j.stop_reason", "refusal"), keep("refusalId")]),
    req("The refusal is recorded", "GET", "/api/v1/requests/{{refusalId}}", "viewer", None, [st(200), J, eq("j.status", "REFUSAL")]),
    claude("A refusal fallback answers on another model", "ag1", msg("simulate:fallback"),
           [st(200), J, eq("j.model", "claude-opus-4-8"), eq("j.usage.iterations.length", 2), keep("fallbackId")]),
    req("Each attempt is billed at its own model", "GET", "/api/v1/requests/{{fallbackId}}", "viewer", None,
        [st(200), J, eq("j.routedModel", "claude-opus-5-5"), eq("j.servedModel", "claude-opus-4-8"),
         eq("j.attempts[0].usage.map(u => u.type)", ["message", "fallback_message"]),
         eq("j.attempts[0].usage.map(u => u.model)", ["claude-opus-5-5", "claude-opus-4-8"]),
         ok("[...new Set(j.charges.map(c => c.model))].length === 2", "charges on both models")]),
    claude("A provider error is passed through", "ag1", msg("simulate:error 529"),
           [st(529), J, eq("j.error.type", "overloaded_error"), eq('pm.response.headers.get("retry-after")', "1"), keep("errorId")]),
    req("The failed call is recorded and its reservation released", "GET", "/api/v1/requests/{{errorId}}", "viewer", None,
        [st(200), J, eq("j.status", "PROVIDER_ERROR"), eq("j.httpStatus", 529), ok("j.reservations.every(r => r.status === 'RELEASED')", "released"),
         eq("j.charges.length", 0)]),
]

R2 = f"/api/v1/agents/{A2}/model"
governance = [
    req("Start clean: agent 2 on the tenant default", "DELETE", R2 + "?reason=newman%20start%20clean", "gov", None,
        ['pm.test("200 or 404 NO_AGENT_POLICY", () => pm.expect([200, 404]).to.include(pm.response.code));']),
    neg("a viewer cannot change a model", "PUT", R2, "viewer", 403, "FORBIDDEN", {"model": "claude-sonnet-5-5", "reason": "viewer tries"}),
    neg("platform support cannot change a model", "PUT", R2, "pSupport", 403, "FORBIDDEN", {"model": "claude-sonnet-5-5", "reason": "support tries"},
        tenant=ACME),
    neg("unknown model", "PUT", R2, "gov", 400, "VALIDATION_FAILED", {"model": "claude-unknown-1", "reason": "not a model"}),
    neg("reason too short", "PUT", R2, "gov", 400, "VALIDATION_FAILED", {"model": "claude-sonnet-5-5", "reason": "x"}),
    req("The governor gives agent 2 Sonnet 5.5", "PUT", R2, "gov", {"model": "claude-sonnet-5-5", "reason": "routine work, newman {{runId}}"},
        [st(200), J, eq("j.model", "claude-sonnet-5-5"), eq("j.policyCode", "AGENT:" + A2)]),
    claude("Agent 2's next call goes to Sonnet 5.5", "ag2", msg("simulate:text on sonnet", model="claude-opus-5-5"),
           [st(200), J, eq("j.model", "claude-sonnet-5-5"), eq('pm.response.headers.get("x-scm-routed-model")', "claude-sonnet-5-5")]),
    claude("Agent 1 still uses the default", "ag1", msg("simulate:text still opus"), [st(200), J, eq("j.model", "claude-opus-5-5")]),
    req("Agent 2's page shows the model and its history", "GET", f"/api/v1/agents/{A2}", "op", None,
        [st(200), J, eq("j.model", "claude-sonnet-5-5"), eq("j.modelSource", "agent policy"),
         ok("j.routingHistory[0].status === 'ACTIVE' && j.routingHistory[0].model === 'claude-sonnet-5-5'", "the active version first")]),
    req("Back to the tenant default", "DELETE", R2, "gov", {"reason": "newman done, back to default"},
        [st(200), J, eq("j.model", "claude-opus-5-5"), eq("j.previousModel", "claude-sonnet-5-5")]),
    claude("Agent 2 is on Opus 5.5 again", "ag2", msg("simulate:text default again"), [st(200), J, eq("j.model", "claude-opus-5-5")]),
    req("Routing policies list both kinds", "GET", "/api/v1/routing-policies", "viewer", None,
        [st(200), J, ok("j.some(p => p.policyCode === 'TENANT-DEFAULT' && p.status === 'ACTIVE')", "the tenant default"),
         ok("j.some(p => p.policyCode === 'AGENT:" + A2 + "' && p.status === 'ARCHIVED')", "agent 2's archived policy")]),
]

B2 = f"/api/v1/budgets/agents/{A2}"
budgets = [
    req("Start clean: agent 2's daily budget is 10 USD", "PUT", B2, "gov", {"daily": "10", "reason": "newman start clean"},
        ['pm.test("200 or 409 NO_CHANGE", () => pm.expect([200, 409]).to.include(pm.response.code));']),
    neg("daily larger than monthly", "PUT", B2, "gov", 400, "VALIDATION_FAILED", {"daily": "500", "monthly": "100", "reason": "inverted"}),
    neg("a finance analyst reads but does not change budgets", "PUT", B2, "fin", 403, "FORBIDDEN", {"daily": "1", "reason": "finance tries"}),
    req("The governor sets agent 2's daily budget to one cent", "PUT", B2, "gov", {"daily": "0.01", "reason": "newman hard-stop test {{runId}}"},
        [st(200), J, eq("j.DAY.limit", "0.01")]),
    claude_err("a call whose worst case breaks the budget is refused", "ag2", msg("simulate:text too dear", max_tokens=128000), 402, "billing_error",
               "BUDGET_EXHAUSTED"),
    req("The refused call is recorded, without reservations", "GET", f"/api/v1/requests?agent={A2}&status=REFUSED_BUDGET&size=1", "viewer", None,
        [st(200), J, ok("j.content.length === 1", "a REFUSED_BUDGET call"), setv("refusedId", "j.content[0].requestId")]),
    req("Refused before the provider: no attempt, no charge", "GET", "/api/v1/requests/{{refusedId}}", "viewer", None,
        [st(200), J, eq("j.errorCode", "BUDGET_EXHAUSTED"), eq("j.httpStatus", 402), eq("j.attempts.length", 0), eq("j.reservations.length", 0)]),
    req("The governor grants 50 cents for an hour", "POST", "/api/v1/budgets/overrides", "gov",
        {"scope": "AGENT", "agentClientId": A2, "period": "DAY", "extraUsd": "0.50", "hours": 1, "reason": "newman override {{runId}}"},
        [st(201), J, eq("j.extra", "0.50"), eq("j.period", "DAY")]),
    claude("A small call now passes", "ag2", msg("simulate:text within the override", max_tokens=512), [st(200), J, eq("j.content[0].text", "within the override")]),
    req("Budgets show the override and the block alert", "GET", "/api/v1/budgets", "fin", None,
        [st(200), J, "const a = j.agents.find(x => x.agentClientId === '" + A2 + "');",
         ok("a && a.day.overrides.some(o => o.active)", "an active override"), ok("j.alerts.some(x => x.action === 'BLOCK')", "a BLOCK alert")]),
    req("Restore agent 2's daily budget", "PUT", B2, "gov", {"daily": "10", "reason": "newman done, restored"}, [st(200), J, eq("j.DAY.limit", "10.00")]),
    neg("same value again is no change", "PUT", B2, "gov", 409, "NO_CHANGE", {"daily": "10", "reason": "newman no change"}),
]

reads = [
    neg("admin API without a token", "GET", "/api/v1/dashboard", None, 401, "UNAUTHENTICATED"),
    neg("an order manager has no gateway role", "GET", "/api/v1/dashboard", "orders", 403, "FORBIDDEN"),
    neg("an agent uses /v1/messages, not the admin API", "GET", "/api/v1/dashboard", "ag1", 403, "FORBIDDEN"),
    neg("platform support must name a tenant", "GET", "/api/v1/requests", "pSupport", 400, "TENANT_REQUIRED"),
    neg("a tenant user cannot look at another tenant", "GET", "/api/v1/requests", "viewer", 403, "TENANT_MISMATCH", tenant=GLOBEX),
    neg("bad status filter", "GET", "/api/v1/requests?status=NOPE", "viewer", 400, "INVALID_PARAMETER"),
    req("Me", "GET", "/api/v1/me", "gov", None, [st(200), J, eq("j.tenantId", ACME), eq("j.canGovern", True)]),
    req("Me (viewer)", "GET", "/api/v1/me", "viewer", None, [st(200), J, eq("j.canGovern", False)]),
    req("Dashboard (finance)", "GET", "/api/v1/dashboard", "fin", None,
        [st(200), J, ok("j.callsToday >= 10", "calls today"), eq("j.defaultModel", "claude-opus-5-5"), ok("!!j.tenantBudget.day && !!j.tenantBudget.month", "tenant budgets"),
         ok("j.agents.some(a => a.agentClientId === '" + A1 + "')", "agent 1 listed")]),
    req("Dashboard (tenant admin)", "GET", "/api/v1/dashboard", "tAdmin", None, [st(200)]),
    req("Models and prices", "GET", "/api/v1/models", "viewer", None,
        [st(200), J, eq("j.filter(m => m.deployable).map(m => m.model)", ["claude-opus-5-5", "claude-sonnet-5-5", "claude-haiku-5-5"]),
         "const opus = j.find(m => m.model === 'claude-opus-5-5');", eq("Number(opus.pricesUsdPerMTok.INPUT)", 4), eq("Number(opus.pricesUsdPerMTok.OUTPUT)", 20),
         ok("opus.deployments.some(d => d.inUse && d.provider === 'SIMULATED')", "the simulated deployment is in use")]),
    req("Agents", "GET", "/api/v1/agents", "op", None, [st(200), J, ok("j.some(a => a.agentClientId === '" + A2 + "' && a.refusedForBudget >= 1)", "agent 2 refused once")]),
    req("Requests by agent and model", "GET", f"/api/v1/requests?agent={A2}&model=claude-sonnet-5-5", "viewer", None,
        [st(200), J, ok("j.content.length >= 1 && j.content.every(x => x.routedModel === 'claude-sonnet-5-5')", "only Sonnet calls")]),
    claude("GLOBEX agent call", "gxAgent", msg("simulate:text globex"), [st(200), J]),
    req("GLOBEX sees only its own calls", "GET", "/api/v1/requests?size=100", "gxGov", None,
        [st(200), J, ok("j.content.length >= 1 && j.content.every(x => x.agentClientId === 'scm-test-llm-globex-agent')", "only GLOBEX")]),
    req("ACME sees none of GLOBEX's calls", "GET", "/api/v1/requests?size=100", "viewer", None,
        [st(200), J, ok("j.content.every(x => x.agentClientId.startsWith('scm-test-llm-acme') || x.agentClientId.startsWith('scm-agent-acme'))", "only ACME")]),
    req("Platform support reads GLOBEX with X-Tenant-Id", "GET", "/api/v1/requests", "pSupport", None, [st(200), J, ok("j.totalElements >= 1", "rows")], tenant=GLOBEX),
    req("Tenants (platform admin)", "GET", "/api/v1/tenants", "pAdmin", None,
        [st(200), J, ok("j.some(t => t.tenantCode === 'ACME' && t.status === 'ACTIVE')", "ACME active")]),
    neg("tenants are for platform staff", "GET", "/api/v1/tenants", "viewer", 403, "FORBIDDEN"),
]

WANT = ["ModelCallCompleted", "ModelCallFailed", "ModelCallRefused", "ModelRoutingChanged", "ModelRoutingReset", "BudgetChanged",
        "BudgetOverrideGranted", "BudgetExhausted"]
audit = [
    req("The gateway's AI events reached audit-service", "GET", "/api/v1/audit-events?sourceService=llm-gateway&category=AI&size=200", "tAudit", None,
        [st(200), "const items = pm.response.json().content || [];", "const types = items.map(i => i.eventType);",
         "const wanted = " + json.dumps(WANT) + ";", "const missing = wanted.filter(w => !types.includes(w));",
         "const polls = Number(pm.collectionVariables.get('polls') || 0);",
         "if (missing.length && polls < 30) { pm.collectionVariables.set('polls', polls + 1); const until = Date.now() + 1000; while (Date.now() < until) {} pm.execution.setNextRequest(pm.info.requestName); return; }",
         "pm.collectionVariables.set('polls', 0);",
         "pm.test('in the audit trail: ' + wanted.join(', '), () => pm.expect(missing, 'missing').to.eql([]));",
         "pm.test('no prompt text in the audit trail', () => pm.expect(JSON.stringify(items)).to.not.include('Hello from newman'));"],
        base="{{auditUrl}}"),
]

folders = [("0 Tokens", tokens), ("1 The door", door), ("2 Calls", calls), ("3 A model per agent", governance), ("4 Budgets: the hard stop", budgets),
           ("5 Reads, roles, tenancy", reads), ("6 Audit evidence", audit)]

coll = {"info": {"name": "llm-gateway",
                 "description": "Rollingstone SCM LLM gateway: AI agents call Claude through POST /v1/messages (the Claude API's shape) with "
                                "their Keycloak tokens; the gateway routes each call to the agent's model, reserves the worst case on four "
                                "budgets and refuses at the hard stop, meters usage per attempt and records it. Run against the SIMULATED "
                                "provider (no cost) with tools/api-testing/run-llm-gateway.sh (secrets from infrastructure/.env).",
                 "schema": "https://schema.getpostman.com/json/collection/v2.1.0/collection.json"},
        "item": [{"name": n, "item": items} for n, items in folders],
        "variable": [{"key": "runId", "value": ""}, {"key": "runUuid", "value": ""}, {"key": "polls", "value": "0"}]}

env = {"name": "llm-gateway local", "values": [
    {"key": "baseUrl", "value": "http://localhost:7119", "enabled": True},
    {"key": "auditUrl", "value": "http://localhost:7102", "enabled": True},
    {"key": "tokenUrl", "value": "http://localhost:8080/realms/rollingstone-scm/protocol/openid-connect/token", "enabled": True}]
    + [{"key": t[3], "value": "", "type": "secret", "enabled": True} for t in TOKENS]}

names = [r["name"] for _, items in folders for r in items]
dupes = sorted({n for n in names if names.count(n) > 1})
if dupes:
    sys.exit("duplicate request names: " + ", ".join(dupes))

os.makedirs(OUT, exist_ok=True)
with open(os.path.join(OUT, "llm-gateway.postman_collection.json"), "w") as f:
    json.dump(coll, f, indent=1)
    f.write("\n")
with open(os.path.join(OUT, "local.postman_environment.json"), "w") as f:
    json.dump(env, f, indent=2)
    f.write("\n")
print(sum(len(i) for _, i in folders), "requests in", len(folders), "folders")
for t in TOKENS[:-1]:
    print("  secret var", t[3], "<-", "SCM_TEST_LLM_" + t[2][len("scm-test-llm-"):].upper().replace("-", "_") + "_SECRET")
