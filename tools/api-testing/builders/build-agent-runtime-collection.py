#!/usr/bin/env python3
"""Generates postman/agent-runtime/ (the collection and the local environment) from this file.

Edit the requests here, not in the JSON: the JSON is overwritten.

    python3 tools/api-testing/builders/build-agent-runtime-collection.py
    cd tools/api-testing && ./run-agent-runtime.sh

What the run checks, with real Keycloak tokens against the running runtime and the real Phase 2 services. llm-gateway
must be in SIMULATED mode (no cost): the tasks carry "simulate:" lines that make the stand-in Claude call tools, so
every other hop is real:
  1. the door: roles, tenants, platform staff; every AI employee's Keycloak identity holds both gateway audiences;
  2. a task with a tool: the runtime thinks through llm-gateway (the call is recorded there under the run's id) and calls
     an MCP tool through mcp-gateway with the employee's own token;
  3. a proposal: the run waits; the proposal arrives in the approval inbox (Kafka); the test buyer approves; the inbox
     creates the purchase order; the decision comes back over Kafka and the run finishes with the result;
  4. a rejection, a colleague question (a second, linked run), refused tools, a refused Claude call, a cancel;
  5. governance: pause, resume, a new version; reads and filters;
  6. schedules: only AI governance creates, changes, switches on and off, archives and runs one now; a run started by a
     schedule; the runtime's events in audit-service.
Re-runnable: each run uses its own request keys; the cancelled run's proposal is withdrawn by the system.
Creates one DRAFT purchase order (10 cases) per run in purchase-order-service. Python standard library only.
"""
import json, os, re, sys

ROOT = sys.argv[1] if len(sys.argv) > 1 else os.path.abspath(os.path.join(os.path.dirname(__file__), "..", "..", ".."))
OUT = os.path.join(ROOT, "postman", "agent-runtime")
ACME = "7c9e6679-7425-40de-944b-e07fc1f90ae7"
GLOBEX = "3f2b8e1a-5d4c-4b9a-8e7f-1a2b3c4d5e6f"
AUD = "scm-agent-runtime"
RUN = "{{runId}}"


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


def poll(name, method, path, token, until, tests=(), base="{{baseUrl}}", tenant=None, tries=60):
    """Repeat (1 s apart, at most `tries` times) until the JS condition `until` holds on j (the JSON answer), then test."""
    return req(name, method, path, token, None,
               ["let j = {}; try { j = pm.response.json(); } catch (e) {}",
                "const polls = Number(pm.collectionVariables.get('polls') || 0);",
                f"if (!({until}) && polls < {tries}) {{ pm.collectionVariables.set('polls', polls + 1); const t = Date.now() + 1000; "
                "while (Date.now() < t) {} pm.execution.setNextRequest(pm.info.requestName); return; }",
                "pm.collectionVariables.set('polls', 0);",
                f"pm.test({json.dumps('reached: ' + until)}, () => pm.expect({until}).to.be.true);"] + list(tests), base=base, tenant=tenant)


def ev(kind):
    """The detail of the run's last timeline entry of this kind (in a poll's j)."""
    return f"(j.events.filter(e => e.kind === '{kind}').slice(-1)[0] || {{detail: {{}}}}).detail"


# ----------------------------------------------------------------------------------------------- tokens
T = [  # (label, var, client suffix, role, tenant)
    ("ACME AI agent operator", "op", "acme-operator", "ai-agent-operator", ACME),
    ("ACME AI governance admin", "gov", "acme-governor", "ai-governance-admin", ACME),
    ("ACME procurement buyer", "buyer", "acme-buyer", "procurement-buyer", ACME),
    ("ACME order manager", "orders", "acme-orders", "order-manager", ACME),
    ("ACME viewer", "viewer", "acme-viewer", "tenant-viewer", ACME),
    ("ACME client without a runtime role", "noRole", "acme-no-role", "offline_access", ACME),
    ("ACME AI agent (refused)", "agent", "acme-agent", "ai-agent", ACME),
    ("GLOBEX AI agent operator", "gxOp", "globex-operator", "ai-agent-operator", GLOBEX),
    ("platform admin", "pAdmin", "platform-admin", "platform-admin", None),
    ("platform support", "pSupport", "platform-support", "platform-support", None),
]
TOKENS = [(l, v, "scm-test-agentrt-" + s, re.sub(r"-(\w)", lambda m: m.group(1).upper(), "agentrt-" + s) + "Secret", r, t, AUD) for l, v, s, r, t in T]
TOKENS += [
    ("approval inbox: ACME buyer (approves purchase orders)", "hBuyer", "scm-test-hitl-acme-buyer", "hitlAcmeBuyerSecret", "procurement-buyer", ACME,
     "scm-approval-inbox"),
    ("llm-gateway: ACME viewer", "lViewer", "scm-test-llm-acme-viewer", "llmAcmeViewerSecret", "tenant-viewer", ACME, "scm-llm-gateway"),
    ("purchase-order cleanup (procurement manager)", "cPo", "scm-test-po-acme-manager", "poManagerSecret", "procurement-manager", ACME,
     "scm-purchase-order-service"),
    ("audit reader (security-admin)", "tAudit", "scm-test-security-admin", "auditSecurityAdminSecret", None, None, None),
]

RUN_PRE = ['pm.collectionVariables.set("runId", Date.now().toString(36).toUpperCase());']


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
                                       "tools/api-testing/run-agent-runtime.sh."},
            "event": ([{"listen": "prerequest", "script": {"type": "text/javascript", "exec": RUN_PRE}}] if first else [])
                     + [{"listen": "test", "script": {"type": "text/javascript", "exec": tests}}]}


tokens = [token(*t, first=(i == 0)) for i, t in enumerate(TOKENS)]


# ----------------------------------------------------------------------------------------------- helpers for runs
def give(name, agent, task, var, who="op"):
    return req(name, "POST", f"/api/v1/agents/{agent}/runs", who, {"task": task},
               [st(202), J, eq("j.status", "QUEUED"), eq("j.agent.code", agent), ok("/^[0-9a-f-]{36}$/.test(j.runId)", "a run id"),
                ok("pm.response.headers.get('Location').endsWith(j.runId)", "Location header"), setv(var, "j.runId")],
               headers={"X-Correlation-Id": "nm-agentrt-" + RUN})


def until_status(name, var, statuses, tests=(), who="viewer"):
    cond = "[" + ",".join(f"'{s}'" for s in statuses) + "].includes(j.status)"
    return poll(name, "GET", "/api/v1/runs/{{" + var + "}}", who, cond, list(tests))


AVAIL = 'simulate:tool get_item_availability {"facility": "DC-CHI", "owner": "ACME-US", "item": "COLA-330-CAN"}'


def propose(key):
    po = {"supplier": "SUP-CANCO", "facility": "DC-CHI", "need_by_date": "2099-03-15", "lines": [{"item": "COLA-330-CAN", "quantity": 10, "uom": "CS24", "unit_price": 9.75}],
          "rationale": "Nothing available at DC-CHI and nothing on order (newman agent-runtime run)", "request_key": f"agentrt-{key}-{RUN}"}
    return "simulate:tool propose_purchase_order " + json.dumps(po)


# ----------------------------------------------------------------------------------------------- 1 the door
door = [
    req("Health (public)", "GET", "/actuator/health", None, None,
        [st(200), J, eq("j.status", "UP"), eq("j.components.registryDb.status", "UP"), eq("j.components.orchestrationDb.status", "UP")]),
    req("Info (public)", "GET", "/actuator/info", None, None,
        [st(200), J, eq("j.service", "agent-runtime"), ok("j.consumes.includes('scm.approval-inbox.events.v1')", "listens to the inbox")]),
    req("llm-gateway is simulated (no cost)", "GET", "/actuator/info", None, None, [st(200), J, eq("j.providerMode", "SIMULATED")], base="{{llmUrl}}"),
    neg("no token", "GET", "/api/v1/agents", None, 401, "UNAUTHENTICATED"),
    neg("a client without a runtime role", "GET", "/api/v1/agents", "noRole", 403, "FORBIDDEN"),
    neg("an AI agent does not call the runtime's API", "GET", "/api/v1/agents", "agent", 403, "FORBIDDEN"),
    neg("platform support must name a tenant", "GET", "/api/v1/runs", "pSupport", 400, "TENANT_REQUIRED"),
    neg("a tenant user cannot look at another tenant", "GET", "/api/v1/runs", "viewer", 403, "TENANT_MISMATCH", tenant=GLOBEX),
    neg("tenants are for platform staff", "GET", "/api/v1/tenants", "viewer", 403, "FORBIDDEN"),
    req("Tenants (platform admin)", "GET", "/api/v1/tenants", "pAdmin", None,
        [st(200), J, ok("j.some(t => t.tenantCode === 'ACME' && t.status === 'ACTIVE')", "ACME active")]),
    req("Me (procurement buyer): may give the AI Buyer tasks, no one else", "GET", "/api/v1/me", "buyer", None,
        [st(200), J, eq("j.mayGiveTasksTo", ["buyer"]), eq("j.canGovern", False), eq("j.tenantId", ACME)]),
    req("Me (operator): may give every ACME employee tasks", "GET", "/api/v1/me", "op", None,
        [st(200), J, eq("j.mayGiveTasksTo", ["buyer", "order-desk", "inventory-controller", "wave-planner"])]),
    req("AI employees of ACME", "GET", "/api/v1/agents", "viewer", None,
        [st(200), J, eq("j.map(a => a.code)", ["buyer", "order-desk", "inventory-controller", "wave-planner"]),
         eq("j.map(a => a.clientId)", ["scm-agent-acme-buyer", "scm-agent-acme-order-desk", "scm-agent-acme-inventory-controller", "scm-agent-acme-wave-planner"]),
         ok("j.every(a => a.status === 'ACTIVE' || a.status === 'PAUSED')", "statuses"), eq("j.find(a => a.code === 'buyer').name", "Riley"),
         ok("j.find(a => a.code === 'buyer').tools.some(t => t.name === 'propose_purchase_order' && t.proposal)", "the buyer may propose purchase orders"),
         eq("j.find(a => a.code === 'buyer').colleagues", ["inventory-controller"]), eq("j.every(a => a.mayGiveTasks === false)", True, "a viewer gives no tasks")]),
    req("AI employee detail: versions, deployments, scopes", "GET", "/api/v1/agents/buyer", "viewer", None,
        [st(200), J, ok("j.versions.length >= 1 && j.versions.some(v => v.active)", "an active version"),
         ok("j.deployments.some(d => d.status === 'ACTIVE')", "deployed"), ok("j.scopes.some(s => s.type === 'MCP_SERVER' && s.ref === 'procurement')", "scoped to its MCP servers"),
         ok("j.instructions.includes('propose')", "its instructions")]),
    neg("unknown employee", "GET", "/api/v1/agents/nobody", "viewer", 404, "AGENT_NOT_FOUND"),
    req("GLOBEX has its own buyer only", "GET", "/api/v1/agents", "gxOp", None,
        [st(200), J, eq("j.map(a => a.clientId)", ["scm-agent-globex-buyer"])]),
    req("Platform support reads ACME's employees with X-Tenant-Id", "GET", "/api/v1/agents", "pSupport", None, [st(200), J, eq("j.length", 4)], tenant=ACME),
]

identity = [
    neg("a viewer cannot check identities", "POST", "/api/v1/agents/buyer/identity-check", "viewer", 403, "FORBIDDEN"),
] + [req(f"{code}: Keycloak gives it both gateway audiences, ai-agent and its tenant", "POST", f"/api/v1/agents/{code}/identity-check", "gov", None,
         [st(200), J, eq("j.status", "HEALTHY"), eq("j.problems", []), ok("j.claims.aud.includes('scm-llm-gateway') && j.claims.aud.includes('scm-mcp-gateway')", "both audiences"),
          ok("j.claims.roles.includes('ai-agent')", "ai-agent"), eq("j.claims.tenant_id", ACME)])
     for code in ("buyer", "order-desk", "inventory-controller", "wave-planner")]

# ----------------------------------------------------------------------------------------------- 2 a task with a tool
tool_run = [
    neg("a viewer gives no tasks", "POST", "/api/v1/agents/buyer/runs", "viewer", 403, "FORBIDDEN", {"task": "Check stock please"}),
    neg("a procurement buyer gives the order desk no tasks", "POST", "/api/v1/agents/order-desk/runs", "buyer", 403, "FORBIDDEN", {"task": "Check orders please"}),
    neg("platform admin gives no tasks", "POST", "/api/v1/agents/buyer/runs", "pAdmin", 403, "FORBIDDEN", {"task": "Check stock please"}, tenant=ACME),
    req("NEG task too short", "POST", "/api/v1/agents/buyer/runs", "op", {"task": "hi"}, [st(400), err("VALIDATION_FAILED"), J, eq("j.violations[0].field", "task")]),
    req("NEG a task needs JSON: 415", "POST", "/api/v1/agents/buyer/runs", "op", None, [st(415), err("UNSUPPORTED_MEDIA_TYPE")]),
    give("A procurement buyer gives Riley a task that needs a tool", "buyer", "How much COLA-330-CAN is available at DC-CHI?\n" + AVAIL, "r1", who="buyer"),
    until_status("Riley thinks, calls the tool, answers", "r1", ["COMPLETED", "FAILED"],
                 [eq("j.status", "COMPLETED"), eq("j.initiator", "scm-test-agentrt-acme-buyer"), eq("j.trigger", "PERSON"),
                  eq("j.events.map(e => e.kind).filter(k => k === 'MODEL_CALL').length", 2, "two Claude calls"),
                  eq("j.toolCalls.map(t => t.tool)", ["get_item_availability"]), eq("j.toolCalls[0].server", "inventory"),
                  eq("j.toolCalls[0].isError", False, "the tool answered"),
                  ok(f"{ev('TOOL_RESULT')}.text.includes('COLA-330-CAN')", "inventory-service's answer reached Claude"),
                  ok("j.events.some(e => e.kind === 'FINAL')", "a final answer"), ok("j.checkpoints >= 3", "LangGraph checkpoints in MySQL"),
                  eq("j.correlationId", "nm-agentrt-" + RUN), eq("j.history.map(h => h.status)", ["QUEUED", "RUNNING", "COMPLETED"]),
                  setv("r1Llm", "j.modelCalls[0].llmRequestId")]),
    req("llm-gateway recorded the call under Riley's identity and the run", "GET", "/api/v1/requests/{{r1Llm}}", "lViewer", None,
        [st(200), J, eq("j.agentClientId", "scm-agent-acme-buyer"), eq("j.agentRunId", "{{r1}}"), eq("j.status", "COMPLETED"),
         ok("Number(j.costUsd) > 0", "costed")], base="{{llmUrl}}"),
    req("Timeline after entry 3 only", "GET", "/api/v1/runs/{{r1}}/events?after=3", "viewer", None,
        [st(200), J, ok("j.events.length > 0 && j.events.every(e => e.seq > 3)", "only newer entries"), eq("j.final", True)]),
]

# ----------------------------------------------------------------------------------------------- 3 a proposal approved by a person
approval = [
    give("Riley is asked to reorder and proposes a purchase order", "buyer", "Reorder COLA-330-CAN for DC-CHI.\n" + propose("ok"), "r2"),
    until_status("The run waits for a person", "r2", ["WAITING_APPROVAL", "COMPLETED", "FAILED"],
                 [eq("j.status", "WAITING_APPROVAL"), ok("j.events.slice(-2).map(e => e.kind).join() === 'PROPOSAL,WAITING'", "proposal, then waiting"),
                  ok(f"{ev('WAITING')}.inboxUrl.includes('/ui/requests/')", "a link to the inbox"),
                  setv("r2P", f"{ev('PROPOSAL')}.proposalId"), eq("j.approvalWaits[0].status", "WAITING")]),
    poll("The proposal arrives in the approval inbox (Kafka)", "GET", "/api/v1/proposals/{{r2P}}", "hBuyer",
         "pm.response.code === 200 && j.status === 'PENDING'", [setv("r2A", "j.approvalId"), setv("r2Hash", "j.actionHash")], base="{{inboxUrl}}"),
    req("The buyer approves in the inbox: the purchase order is created", "POST", "/api/v1/requests/{{r2A}}/approve", "hBuyer",
        {"actionHash": "{{r2Hash}}", "justification": "Matches the reorder plan (newman " + RUN + ")"},
        [st(200), J, eq("j.status", "EXECUTED"), ok("!!j.result.poNumber", "a PO number"), setv("r2Po", "j.result.poNumber")], base="{{inboxUrl}}"),
    until_status("The decision comes back over Kafka and Riley finishes", "r2", ["COMPLETED", "FAILED"],
                 [eq("j.status", "COMPLETED"), eq("j.approvalWaits[0].decision", "EXECUTED"),
                  eq("j.approvalWaits[0].decidedBy", "scm-test-hitl-acme-buyer"),
                  ok(f"{ev('DECISION')}.resultRef.includes(pm.collectionVariables.get('r2Po'))", "the decision names the purchase order"),
                  ok(f"{ev('DECISION')}.resultUrl.endsWith('/ui/orders/' + pm.collectionVariables.get('r2Po'))", "a link to it"),
                  eq("j.history.map(h => h.status)", ["QUEUED", "RUNNING", "WAITING_APPROVAL", "RUNNING", "COMPLETED"])]),
    req("Clean up: cancel the DRAFT purchase order", "POST", "/api/v1/purchase-orders/{{r2Po}}/cancel", "cPo",
        {"comment": "agent-runtime API test cleanup " + RUN}, [st(200), J, eq("j.status", "CANCELLED")], base="{{poUrl}}"),
    give("Another proposal", "buyer", "Reorder COLA-330-CAN again.\n" + propose("no"), "r3"),
    until_status("It waits", "r3", ["WAITING_APPROVAL", "COMPLETED", "FAILED"], [eq("j.status", "WAITING_APPROVAL"), setv("r3P", f"{ev('PROPOSAL')}.proposalId")]),
    poll("It arrives in the inbox", "GET", "/api/v1/proposals/{{r3P}}", "hBuyer", "pm.response.code === 200 && j.status === 'PENDING'",
         [setv("r3A", "j.approvalId"), setv("r3Hash", "j.actionHash")], base="{{inboxUrl}}"),
    req("The buyer rejects it", "POST", "/api/v1/requests/{{r3A}}/reject", "hBuyer", {"actionHash": "{{r3Hash}}", "justification": "Enough stock on order"},
        [st(200), J, eq("j.status", "REJECTED")], base="{{inboxUrl}}"),
    until_status("Riley hears the rejection and finishes; nothing was created", "r3", ["COMPLETED", "FAILED"],
                 [eq("j.status", "COMPLETED"), eq("j.approvalWaits[0].decision", "REJECTED"), ok(f"{ev('DECISION')}.note === 'Enough stock on order'", "the reason")]),
]

# ----------------------------------------------------------------------------------------------- 4 colleagues, refusals, cancel
ASK = 'simulate:tool ask_colleague ' + json.dumps({"colleague": "inventory-controller",
                                                    "question": "Is any COLA-330-CAN on hold at DC-CHI? simulate:tool list_inventory_holds {}"})
more = [
    give("Riley asks Kai (the inventory controller) a question", "buyer", "Should we order COLA-330-CAN? Ask Kai about holds first.\n" + ASK, "r4"),
    until_status("Kai answers in a run of their own and Riley finishes", "r4", ["COMPLETED", "FAILED"],
                 [eq("j.status", "COMPLETED"), eq("j.children.length", 1), eq("j.children[0].agent.code", "inventory-controller"),
                  eq("j.children[0].status", "COMPLETED"), ok("j.events.some(e => e.kind === 'COLLEAGUE_ASK')", "asked"),
                  ok("j.events.some(e => e.kind === 'COLLEAGUE_ANSWER')", "answered"), setv("r4c", "j.children[0].runId")]),
    req("Kai's run: asked by Riley, used Kai's own tool and identity", "GET", "/api/v1/runs/{{r4c}}", "viewer", None,
        [st(200), J, eq("j.parentRunId", "{{r4}}"), eq("j.trigger", "COLLEAGUE"), eq("j.initiator", "scm-agent-acme-buyer"),
         eq("j.agentClientId", "scm-agent-acme-inventory-controller"), eq("j.toolCalls.map(t => t.tool)", ["list_inventory_holds"]),
         eq("j.toolCalls[0].isError", False)]),
    give("Riley is asked to use a tool it does not have", "buyer",
         'Put sales order SO-1 on hold.\nsimulate:tool propose_order_hold {"order_number": "SO-1"}', "r5"),
    until_status("The runtime refuses the tool; nothing reaches mcp-gateway", "r5", ["COMPLETED", "FAILED"],
                 [eq("j.status", "COMPLETED"), eq("j.toolCalls.length", 0), ok(f"{ev('TOOL_RESULT')}.isError === true", "an error result")]),
    give("Claude refuses a task", "buyer", "Do something unsafe.\nsimulate:refusal", "r6"),
    until_status("The run fails with REFUSED", "r6", ["COMPLETED", "FAILED"], [eq("j.status", "FAILED"), eq("j.errorCode", "REFUSED")]),
    give("A task that will be cancelled while it waits", "buyer", "Reorder COLA-330-CAN.\n" + propose("cancel"), "r7"),
    until_status("It waits for approval", "r7", ["WAITING_APPROVAL", "COMPLETED", "FAILED"], [eq("j.status", "WAITING_APPROVAL"), setv("r7P", f"{ev('PROPOSAL')}.proposalId")]),
    neg("a viewer cannot cancel", "POST", "/api/v1/runs/{{r7}}/cancel", "viewer", 403, "FORBIDDEN", {"reason": "viewer tries"}),
    req("The operator cancels it", "POST", "/api/v1/runs/{{r7}}/cancel", "op", {"reason": "newman: no longer needed"}, [st(200), J, eq("j.status", "CANCELLED")]),
    req("Cancelled: the wait is closed", "GET", "/api/v1/runs/{{r7}}", "viewer", None,
        [st(200), J, eq("j.status", "CANCELLED"), eq("j.approvalWaits[0].status", "CANCELLED"), eq("j.errorMessage", "newman: no longer needed")]),
    neg("cancel twice", "POST", "/api/v1/runs/{{r7}}/cancel", "op", 409, "RUN_FINISHED", {}),
    poll("The cancelled run's proposal is withdrawn: the inbox cancels the request", "GET", "/api/v1/proposals/{{r7P}}", "hBuyer",
         "pm.response.code === 200 && j.status === 'CANCELLED'", [], base="{{inboxUrl}}"),
    neg("GLOBEX cannot see an ACME run", "GET", "/api/v1/runs/{{r1}}", "gxOp", 404, "RUN_NOT_FOUND"),
    neg("not a run id", "GET", "/api/v1/runs/nope", "viewer", 404, "RUN_NOT_FOUND"),
]

# ----------------------------------------------------------------------------------------------- 5 governance and reads
governance = [
    req("Order desk: current row version", "GET", "/api/v1/agents/order-desk", "viewer", None, [st(200), J, setv("odRv", "j.rowVersion"),
        'if (j.status === "PAUSED") { pm.collectionVariables.set("odPaused", "1"); }']),
    neg("an operator cannot pause", "POST", "/api/v1/agents/order-desk/pause", "op", 403, "FORBIDDEN", {"reason": "operator tries"}),
    neg("a reason is required", "POST", "/api/v1/agents/order-desk/pause", "gov", 400, "VALIDATION_FAILED", {"reason": "x"}),
    req("The governor pauses Morgan (order desk)", "POST", "/api/v1/agents/order-desk/pause", "gov", {"reason": "newman review " + RUN, "rowVersion": "{{odRv}}"},
        [st(200), J, eq("j.status", "PAUSED")]),
    neg("a paused employee takes no tasks", "POST", "/api/v1/agents/order-desk/runs", "orders", 409, "AGENT_PAUSED", {"task": "Any backorders today?"}),
    neg("stale row version", "POST", "/api/v1/agents/order-desk/resume", "gov", 409, "STALE_VERSION", {"reason": "newman resume", "rowVersion": "{{odRv}}"}),
    req("The governor resumes Morgan", "POST", "/api/v1/agents/order-desk/resume", "gov", {"reason": "newman review done"}, [st(200), J, eq("j.status", "ACTIVE")]),
    neg("already active", "POST", "/api/v1/agents/order-desk/resume", "gov", 409, "NO_CHANGE", {"reason": "newman again"}),
    req("An order manager gives Morgan a task", "POST", "/api/v1/agents/order-desk/runs", "orders", {"task": "Any backorders today?\nsimulate:tool list_backorders {}"},
        [st(202), J, setv("r8", "j.runId")]),
    until_status("Morgan answers", "r8", ["COMPLETED", "FAILED"], [eq("j.status", "COMPLETED"), eq("j.toolCalls.map(t => t.tool)", ["list_backorders"])]),
    req("Kai: current version", "GET", "/api/v1/agents/inventory-controller", "viewer", None,
        [st(200), J, setv("icRv", "j.rowVersion"), setv("icVersion", "j.version"), setv("icSteps", "j.limits.maxSteps === 16 ? 15 : 16"), setv("icInstr", "JSON.stringify(j.instructions)")]),
    neg("an operator cannot change an employee", "PUT", "/api/v1/agents/inventory-controller", "op", 403, "FORBIDDEN", {"reason": "operator tries"}),
    req("NEG change validation", "PUT", "/api/v1/agents/inventory-controller", "gov",
        {"instructions": "too short", "effort": "extreme", "maxSteps": 99, "maxRuntimeSeconds": 5, "maxParallelRuns": 0, "reason": "x"},
        [st(400), err("VALIDATION_FAILED"), J, ok("['instructions', 'effort', 'maxSteps', 'maxRuntimeSeconds', 'maxParallelRuns', 'reason'].every(f => j.violations.some(v => v.field === f))",
                                                  "every field named")]),
    req("The governor deploys a new version of Kai", "PUT", "/api/v1/agents/inventory-controller", "gov",
        '{"instructions": {{icInstr}}, "effort": "medium", "maxSteps": {{icSteps}}, "maxRuntimeSeconds": 900, "maxParallelRuns": 3, '
        '"reason": "newman ' + RUN + ': step limit 16 <-> 15, new version", "rowVersion": {{icRv}}}',
        [st(200), J, ok("j.version === Number(pm.collectionVariables.get('icVersion')) + 1", "version + 1")]),
    req("Kai's versions: the new one is active", "GET", "/api/v1/agents/inventory-controller", "viewer", None,
        [st(200), J, ok("j.versions[0].active && j.versions[0].version === j.version", "newest is active"), ok("j.versions.length >= 2", "history kept")]),
    req("Runs: Riley's completed runs", "GET", "/api/v1/runs?agent=buyer&status=COMPLETED&size=5", "viewer", None,
        [st(200), J, ok("j.content.length >= 1 && j.content.every(r => r.agent.code === 'buyer' && r.status === 'COMPLETED')", "filtered"), eq("j.size", 5)]),
    req("Runs: only top-level tasks", "GET", "/api/v1/runs?topLevel=true&size=50", "viewer", None,
        [st(200), J, ok("j.content.every(r => r.parentRunId === null)", "no colleague runs")]),
    neg("bad status filter", "GET", "/api/v1/runs?status=NOPE", "viewer", 400, "VALIDATION_FAILED"),
    neg("page size too large", "GET", "/api/v1/runs?size=1000", "viewer", 400, "VALIDATION_FAILED"),
    req("Overview", "GET", "/api/v1/overview", "viewer", None,
        [st(200), J, eq("j.agents.length", 4), ok("j.recent.length > 0", "recent runs"), ok("j.statuses24h.COMPLETED >= 1", "completed today")]),
    req("Platform support reads ACME's runs", "GET", "/api/v1/runs?size=1", "pSupport", None, [st(200), J, ok("j.totalElements >= 1", "rows")], tenant=ACME),
    req("Correlation id is echoed", "GET", "/api/v1/me", "viewer", None,
        ['pm.test("X-Correlation-Id echoed", () => pm.expect(pm.response.headers.get("X-Correlation-Id")).to.eql("nm-echo"));'], headers={"X-Correlation-Id": "nm-echo"}),
]

# ----------------------------------------------------------------------------------------------- 7 schedules
SCH = "newman check " + RUN
SCH_BODY = {"name": SCH, "task": "Scheduled check (newman " + RUN + ").\n" + AVAIL, "frequency": "EVERY_N_MINUTES", "intervalMinutes": 5,
            "timeZone": "America/Chicago", "enabled": False, "reason": "newman " + RUN}
schedules = [
    req("Schedules: the seeded ones, switched off", "GET", "/api/v1/schedules", "viewer", None,
        [st(200), J, ok("['Morning stock check', 'Backorder review', 'Holds review'].every(n => j.some(s => s.name === n))", "the three demo schedules"),
         ok("j.filter(s => ['Morning stock check', 'Backorder review', 'Holds review'].includes(s.name)).every(s => s.when && s.agent.code)", "each says when, and whose")]),
    req("Riley's schedules", "GET", "/api/v1/agents/buyer/schedules", "buyer", None,
        [st(200), J, ok("j.every(s => s.agent.code === 'buyer')", "only Riley's"), ok("j.some(s => s.name === 'Morning stock check')", "the seeded one")]),
    neg("an operator cannot create a schedule", "POST", "/api/v1/agents/inventory-controller/schedules", "op", 403, "FORBIDDEN", SCH_BODY),
    req("NEG schedule validation", "POST", "/api/v1/agents/inventory-controller/schedules", "gov",
        {"name": "x", "task": "do", "frequency": "MONTHLY", "timeZone": "Mars/Base", "reason": "x"},
        [st(400), err("VALIDATION_FAILED"), J, ok("['name', 'task', 'frequency', 'timeZone', 'reason'].every(f => j.violations.some(v => v.field === f))", "every field named")]),
    req("NEG every 3 minutes is too often", "POST", "/api/v1/agents/inventory-controller/schedules", "gov", dict(SCH_BODY, intervalMinutes=3),
        [st(400), err("VALIDATION_FAILED"), J, eq("j.violations.map(v => v.field)", ["intervalMinutes"])]),
    req("The governor creates a schedule for Kai (off)", "POST", "/api/v1/agents/inventory-controller/schedules", "gov", SCH_BODY,
        [st(201), J, eq("j.name", SCH), eq("j.enabled", False), eq("j.nextRunAt", None), eq("j.when", "Every 5 minutes (America/Chicago)"),
         ok("pm.response.headers.get('Location').endsWith('/' + j.scheduleId)", "Location header"), setv("schId", "j.scheduleId"), setv("schRv", "j.rowVersion")]),
    neg("the name is taken", "POST", "/api/v1/agents/inventory-controller/schedules", "gov", 409, "SCHEDULE_NAME_TAKEN", SCH_BODY),
    req("Run now: the switched-off schedule starts Kai's task", "POST", "/api/v1/schedules/{{schId}}/run-now", "gov", None,
        [st(202), J, eq("j.status", "QUEUED"), eq("j.agent.code", "inventory-controller"), setv("sr1", "j.runId")]),
    until_status("Kai finishes the scheduled task", "sr1", ["COMPLETED", "FAILED", "TIMED_OUT"],
                 [eq("j.status", "COMPLETED"), eq("j.toolCalls.map(t => t.tool)", ["get_item_availability"]),
                  eq("j.events[0].title", "Task from Schedule: " + SCH), eq("j.events[0].detail.trigger", "SCHEDULE")]),
    req("The schedule remembers the run", "GET", "/api/v1/schedules/{{schId}}", "viewer", None,
        [st(200), J, eq("j.lastOutcome", "STARTED"), eq("j.lastRunId", "{{sr1}}"), eq("j.startedCount", 1), eq("j.fires[0].kind", "RUN_NOW"),
         eq("j.fires[0].runId", "{{sr1}}"), eq("j.enabled", False), eq("j.nextRunAt", None)]),
    neg("an operator cannot switch it on", "POST", "/api/v1/schedules/{{schId}}/enable", "op", 403, "FORBIDDEN", {"reason": "operator tries"}),
    req("The governor switches it on", "POST", "/api/v1/schedules/{{schId}}/enable", "gov", {"reason": "newman on", "rowVersion": "{{schRv}}"},
        [st(200), J, eq("j.enabled", True), ok("j.nextRunAt && new Date(j.nextRunAt) > new Date()", "next run in the future"), ok("!!j.nextRunLocal", "local time shown"),
         setv("schRvOld", "pm.collectionVariables.get('schRv')"), setv("schRv", "j.rowVersion")]),
    neg("already on", "POST", "/api/v1/schedules/{{schId}}/enable", "gov", 409, "NO_CHANGE", {"reason": "newman again"}),
    req("The governor changes it to hourly at :45", "PUT", "/api/v1/schedules/{{schId}}", "gov",
        {"frequency": "HOURLY", "atMinute": 45, "reason": "newman hourly", "rowVersion": "{{schRv}}"},
        [st(200), J, eq("j.when", "Every hour at :45 (America/Chicago)"), ok("j.nextRunAt.substr(14, 2) === '45'", "next run at minute 45")]),
    neg("stale schedule row version", "PUT", "/api/v1/schedules/{{schId}}", "gov", 409, "STALE_VERSION", {"atMinute": 50, "reason": "newman stale", "rowVersion": "{{schRvOld}}"}),
    req("The governor switches it off", "POST", "/api/v1/schedules/{{schId}}/disable", "gov", {"reason": "newman off"},
        [st(200), J, eq("j.enabled", False), eq("j.nextRunAt", None)]),
    neg("GLOBEX cannot see an ACME schedule", "GET", "/api/v1/schedules/{{schId}}", "gxOp", 404, "SCHEDULE_NOT_FOUND"),
    req("Platform support reads ACME's schedules", "GET", "/api/v1/schedules", "pSupport", None,
        [st(200), J, ok("j.some(s => s.name === 'Holds review')", "ACME's schedules")], tenant=ACME),
    neg("platform support cannot run one", "POST", "/api/v1/schedules/{{schId}}/run-now", "pSupport", 403, "FORBIDDEN", tenant=ACME),
    req("The governor archives it", "POST", "/api/v1/schedules/{{schId}}/archive", "gov", {"reason": "newman done"}, [st(200), J, eq("j.status", "ARCHIVED")]),
    neg("an archived schedule does not run", "POST", "/api/v1/schedules/{{schId}}/run-now", "gov", 409, "SCHEDULE_ARCHIVED"),
    req("Archived schedules are listed only when asked", "GET", "/api/v1/schedules?archived=true", "viewer", None,
        [st(200), J, ok("j.some(s => s.scheduleId === Number(pm.collectionVariables.get('schId')) && s.status === 'ARCHIVED')", "listed")]),
]

WANT = ["AgentScheduleCreated", "AgentScheduleFired", "AgentScheduleEnabled", "AgentScheduleChanged", "AgentScheduleDisabled", "AgentScheduleArchived",
        "AgentRunQueued", "AgentRunStarted", "AgentRunWaiting", "AgentRunResumed", "AgentRunCompleted", "AgentRunFailed", "AgentRunCancelled",
        "AiEmployeePaused", "AiEmployeeResumed", "AiEmployeeVersionDeployed"]
audit = [
    req("The runtime's events reached audit-service", "GET", "/api/v1/audit-events?sourceService=agent-runtime&size=200", "tAudit", None,
        [st(200), "const items = pm.response.json().content || [];", "const types = items.map(i => i.eventType);",
         "const wanted = " + json.dumps(WANT) + ";", "const missing = wanted.filter(w => !types.includes(w));",
         "const polls = Number(pm.collectionVariables.get('polls') || 0);",
         "if (missing.length && polls < 30) { pm.collectionVariables.set('polls', polls + 1); const until = Date.now() + 1000; while (Date.now() < until) {} pm.execution.setNextRequest(pm.info.requestName); return; }",
         "pm.collectionVariables.set('polls', 0);",
         "pm.test('in the audit trail: ' + wanted.join(', '), () => pm.expect(missing, 'missing').to.eql([]));"],
        base="{{auditUrl}}"),
]

folders = [("0 Tokens", tokens), ("1 The door", door), ("2 Identities", identity), ("3 A task with a tool", tool_run),
           ("4 A proposal and a person", approval), ("5 Colleagues, refusals, cancel", more), ("6 Governance and reads", governance),
           ("7 Schedules", schedules), ("8 Audit evidence", audit)]

coll = {"info": {"name": "agent-runtime",
                 "description": "Rollingstone SCM agent runtime: people give AI employees tasks; each run thinks with Claude through "
                                "llm-gateway, acts through mcp-gateway tools with the employee's own token, waits for people in the approval "
                                "inbox and for colleagues, and finishes. Run with tools/api-testing/run-agent-runtime.sh against a SIMULATED "
                                "llm-gateway (no cost); secrets come from infrastructure/.env.",
                 "schema": "https://schema.getpostman.com/json/collection/v2.1.0/collection.json"},
        "item": [{"name": n, "item": items} for n, items in folders],
        "variable": [{"key": "runId", "value": ""}, {"key": "polls", "value": "0"}]}

env = {"name": "agent-runtime local", "values": [
    {"key": "baseUrl", "value": "http://localhost:7120", "enabled": True},
    {"key": "llmUrl", "value": "http://localhost:7119", "enabled": True},
    {"key": "inboxUrl", "value": "http://localhost:7118", "enabled": True},
    {"key": "poUrl", "value": "http://localhost:7112", "enabled": True},
    {"key": "auditUrl", "value": "http://localhost:7102", "enabled": True},
    {"key": "tokenUrl", "value": "http://localhost:8080/realms/rollingstone-scm/protocol/openid-connect/token", "enabled": True}]
    + [{"key": t[3], "value": "", "type": "secret", "enabled": True} for t in TOKENS]}

names = [r["name"] for _, items in folders for r in items]
dupes = sorted({n for n in names if names.count(n) > 1})
if dupes:
    sys.exit("duplicate request names: " + ", ".join(dupes))

os.makedirs(OUT, exist_ok=True)
with open(os.path.join(OUT, "agent-runtime.postman_collection.json"), "w") as f:
    json.dump(coll, f, indent=1)
    f.write("\n")
with open(os.path.join(OUT, "local.postman_environment.json"), "w") as f:
    json.dump(env, f, indent=2)
    f.write("\n")
print(sum(len(i) for _, i in folders), "requests in", len(folders), "folders")
for t in TOKENS:
    print("  secret var", t[3], "for", t[2])
