#!/usr/bin/env python3
"""Generates postman/ai-audit/ (the collection and the local environment) from this file.

Edit the requests here, not in the JSON: the JSON is overwritten.

    python3 tools/api-testing/builders/build-ai-audit-collection.py
    cd tools/api-testing && ./run-ai-audit.sh

The run goes the whole way, with real services:
  1. an API test operator gives two scripted tasks in agent-runtime (no Claude cost: llm-gateway answers from the script):
     the order desk lists the backorders (a Claude call, a tool call at mcp-gateway, a second Claude call), and the buyer
     gets a task Claude refuses;
  2. agent-runtime, llm-gateway and mcp-gateway publish their audit events on scm.audit.events.v1; ai-audit reads them with
     its own consumer group: the run polls until each run is complete in ai-audit, then checks the trace, its spans, the
     Claude and tool calls, the evidence as received and its place in the hash chain;
  3. auditors verify the chain and anchor its head; the run checks that audit-service received the anchor with the same
     hash (the outside witness).
Plus access (roles, tenants, platform people), lists, filters and validation. Python standard library only.
"""
import json, os, re, sys

ROOT = sys.argv[1] if len(sys.argv) > 1 else os.path.abspath(os.path.join(os.path.dirname(__file__), "..", "..", ".."))
OUT = os.path.join(ROOT, "postman", "ai-audit")
ACME = "7c9e6679-7425-40de-944b-e07fc1f90ae7"
GLOBEX = "3f2b8e1a-5d4c-4b9a-8e7f-1a2b3c4d5e6f"
AUD = "scm-ai-audit"


def body_of(b):
    if b is None:
        return None
    raw = b if isinstance(b, str) else json.dumps(b, indent=2)
    return {"mode": "raw", "raw": raw, "options": {"raw": {"language": "json"}}}


def req(name, method, path, token=None, body=None, tests=(), tenant=None, base="{{baseUrl}}", headers=None):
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
    return {"name": name, "request": r, "event": [{"listen": "test", "script": {"type": "text/javascript", "exec": list(tests)}}]}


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


def neg(name, method, path, token, code, error, **kw):
    return req("NEG " + name, method, path, token, None, [st(code), err(error), PROBLEM], **kw)


def poll(name, method, path, token, until, tests=(), base="{{baseUrl}}", tenant=None, tries=45):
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
    ("ACME auditor", "auditor", "acme-auditor", "auditor", ACME),
    ("ACME AI governance admin", "gov", "acme-governor", "ai-governance-admin", ACME),
    ("ACME AI agent operator", "op", "acme-operator", "ai-agent-operator", ACME),
    ("ACME viewer (no ai-audit role)", "viewer", "acme-viewer", "tenant-viewer", ACME),
    ("GLOBEX auditor", "gxAuditor", "globex-auditor", "auditor", GLOBEX),
    ("platform admin", "pAdmin", "platform-admin", "platform-admin", None),
    ("platform support", "pSupport", "platform-support", "platform-support", None),
    ("security admin", "secAdmin", "security-admin", "security-admin", None),
]
TOKENS = [(l, v, "scm-test-aiaudit-" + s, re.sub(r"-(\w)", lambda m: m.group(1).upper(), "aiaudit-" + s) + "Secret", r, t, AUD) for l, v, s, r, t in T]
TOKENS += [
    ("agent-runtime: ACME AI agent operator (gives the tasks)", "rtOp", "scm-test-agentrt-acme-operator", "agentrtAcmeOperatorSecret",
     "ai-agent-operator", ACME, "scm-agent-runtime"),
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
                                       "tools/api-testing/run-ai-audit.sh."},
            "event": ([{"listen": "prerequest", "script": {"type": "text/javascript", "exec": RUN_PRE}}] if first else [])
                     + [{"listen": "test", "script": {"type": "text/javascript", "exec": tests}}]}


tokens = [token(*t, first=(i == 0)) for i, t in enumerate(TOKENS)]
RUN = "{{runId}}"

# ----------------------------------------------------------------------------------------------- 1 access
access = [
    req("NEG no token", "GET", "/api/v1/traces", None, None,
        [st(401), err("UNAUTHENTICATED"), PROBLEM, ok("pm.response.headers.get('WWW-Authenticate').startsWith('Bearer')", "WWW-Authenticate")]),
    req("NEG a token of another service", "GET", "/api/v1/traces", "tAudit", None, [st(401), PROBLEM]),
    neg("a viewer has no ai-audit role", "GET", "/api/v1/traces", "viewer", 403, "FORBIDDEN"),
    neg("platform support must choose a tenant", "GET", "/api/v1/traces", "pSupport", 400, "TENANT_REQUIRED"),
    neg("an ACME auditor cannot name GLOBEX", "GET", "/api/v1/traces", "auditor", 403, "TENANT_MISMATCH", tenant=GLOBEX),
    neg("an unknown tenant", "GET", "/api/v1/traces", "secAdmin", 403, "TENANT_NOT_PROVISIONED", tenant="99999999-9999-4999-8999-999999999999"),
    req("The auditor: own tenant, may verify", "GET", "/api/v1/me", "auditor", None,
        [st(200), J, eq("j.tenantId", ACME), eq("j.canVerify", True), eq("j.platform", False), eq("j.roles", ["auditor"]),
         ok("!!pm.response.headers.get('X-Correlation-Id')", "correlation id header")]),
    req("The operator: reads only", "GET", "/api/v1/me", "op", None, [st(200), J, eq("j.canVerify", False)]),
    req("Platform support: platform, reads only", "GET", "/api/v1/me", "pSupport", None, [st(200), J, eq("j.platform", True), eq("j.canVerify", False)]),
    req("The security admin: platform, may verify", "GET", "/api/v1/me", "secAdmin", None, [st(200), J, eq("j.platform", True), eq("j.canVerify", True)]),
    neg("tenants: platform people only", "GET", "/api/v1/tenants", "auditor", 403, "FORBIDDEN"),
    req("Tenants and the background work (security admin)", "GET", "/api/v1/tenants", "secAdmin", None,
        [st(200), J, ok("['ACME', 'GLOBEX'].every(c => j.tenants.some(t => t.tenantCode === c))", "ACME and GLOBEX are registered"),
         eq("j.intake.evidenceIntake", "running"), eq("j.intake.tenantSync", "running"), eq("j.intake.anchorer", "running"),
         ok("(j.intake.intakeOutcomes.kept || 0) >= 0", "the intake counts what it keeps")]),
    req("NEG no such path", "GET", "/api/v1/nothing", "auditor", None, [st(404), PROBLEM]),
]

# ----------------------------------------------------------------------------------------------- 2 a live AI run
TOOL_TASK = "ai-audit newman " + RUN + ": any backorders today?\nsimulate:tool list_backorders {}"
REFUSED_TASK = "ai-audit newman " + RUN + ": do something unsafe.\nsimulate:refusal"


def give(name, agent, task, var):
    return req(name, "POST", f"/api/v1/agents/{agent}/runs", "rtOp", {"task": task},
               [st(202), J, ok("/^[0-9a-f-]{36}$/.test(j.runId)", "a run id"), setv(var, "j.runId")], base="{{rtUrl}}",
               headers={"X-Correlation-Id": "nm-aiaudit-" + RUN})


TRACE_DONE = "pm.response.code === 200 && ['COMPLETED','FAILED'].includes(j.status) && j.counts.events >= {n}"
live = [
    give("The order desk is given a task that uses a tool", "order-desk", TOOL_TASK, "r1"),
    give("The buyer is given a task Claude refuses", "buyer", REFUSED_TASK, "r2"),
    poll("ai-audit has the whole tool run (agent-runtime, llm-gateway, mcp-gateway)", "GET", "/api/v1/traces/{{r1}}", "op", TRACE_DONE.format(n=6),
         [eq("j.status", "COMPLETED"), eq("j.final", True), eq("j.runId", "{{r1}}"),
          eq("j.agent", {"id": "scm-agent-acme-order-desk", "code": "order-desk"}), ok('j.taskTitle.includes("' + RUN + '")', "the task's title"),
          eq("j.counts.modelCalls", 2), eq("j.counts.toolCalls", 1), eq("j.counts.denials", 0), eq("j.counts.proposals", 0),
          ok("j.tokens.input > 0 && j.tokens.output > 0", "tokens are counted"), ok("Number(j.costUsd) > 0", "cost is summed"),
          eq("j.services", ["agent-runtime", "llm-gateway", "mcp-gateway"]), ok("j.durationMs >= 0", "a duration"),
          eq("j.startedByPerson", True, "given by the API test operator, a USER to agent-runtime"),
          ok("/^[0-9a-f]{64}$/.test(j.initiatorHash)", "who gave it: kept as a hash only"),
          ok("j.links.run.endsWith('/ui/runs/' + j.runId)", "a link to the run in agent-runtime"),
          eq("j.spans.filter(s => s.key === 'run').length", 1, "one run span"),
          ok("j.spans.filter(s => s.key !== 'run').every(s => s.parentKey === 'run')", "every other span hangs under the run"),
          ok("j.spans.every(s => s.barOffset >= 0 && s.barWidth >= 1 && s.barOffset + s.barWidth <= 200)", "timeline bars fit"),
          eq("j.toolCalls.map(t => t.outcome)", ["SUCCEEDED"]), ok("j.toolCalls[0].tool.endsWith('list_backorders')", "the tool"),
          ok("j.modelCalls.every(m => m.outcome === 'COMPLETED' && m.model.startsWith('claude-'))", "Claude calls"),
          ok("j.modelCalls.every(m => /^[0-9a-f]{64}$/.test(m.promptHash) && /^[0-9a-f]{64}$/.test(m.responseHash))", "prompt and answer kept as hashes"),
          ok("j.modelCalls.every(m => m.link.includes('/ui/requests/' + m.requestId))", "links to llm-gateway"),
          eq("j.events.map(e => e.type)[0]", "AgentRunQueued"), eq("j.events.map(e => e.type).slice(-1)[0]", "AgentRunCompleted"),
          ok("j.events.every((e, i, a) => i === 0 || e.sequence > a[i - 1].sequence || e.occurredAt >= a[i - 1].occurredAt)", "in order"),
          setv("toolEvent", "j.events.find(e => e.type === 'ToolCallSucceeded').eventId"),
          setv("firstEvent", "j.events[0].eventId")]),
    poll("ai-audit has the refused run", "GET", "/api/v1/traces/{{r2}}", "auditor", TRACE_DONE.format(n=4),
         [eq("j.status", "FAILED"), eq("j.agent.code", "buyer"), eq("j.counts.toolCalls", 0), ok("j.counts.modelCalls >= 1", "the Claude call"),
          ok("j.modelCalls.some(m => m.stopReason === 'refusal')", "Claude's refusal is in the evidence"),
          eq("j.events.map(e => e.type).slice(-1)[0]", "AgentRunFailed")]),
    req("The tool call as received, with its place in the chain", "GET", "/api/v1/events/{{toolEvent}}", "auditor", None,
        [st(200), J, eq("j.type", "ToolCallSucceeded"), eq("j.service", "mcp-gateway"), eq("j.runId", "{{r1}}"), eq("j.contentIntact", True),
         ok("j.recomputedHash === j.contentHash", "hashed again: the same"), eq("j.evidence.eventId", "{{toolEvent}}"),
         eq("j.evidence.ai.executionId", "{{r1}}"), ok("j.chain.sequence > 1", "a place in the chain"),
         ok("/^[0-9a-f]{64}$/.test(j.chain.previousHash) && /^[0-9a-f]{64}$/.test(j.chain.entryHash)", "linked to the entry before")]),
    req("The run's evidence, one service", "GET", "/api/v1/events?run={{r1}}&service=llm-gateway", "auditor", None,
        [st(200), J, eq("j.totalElements", 2), ok("j.content.every(e => e.type === 'ModelCallCompleted' && e.runId === pm.variables.get('r1'))", "only its Claude calls")]),
    neg("GLOBEX cannot see an ACME run", "GET", "/api/v1/traces/{{r1}}", "gxAuditor", 404, "TRACE_NOT_FOUND"),
    neg("GLOBEX cannot see ACME evidence", "GET", "/api/v1/events/{{toolEvent}}", "gxAuditor", 404, "EVENT_NOT_FOUND"),
    neg("not a run id", "GET", "/api/v1/traces/not-a-run", "auditor", 404, "TRACE_NOT_FOUND"),
    req("Platform support reads it with X-Tenant-Id", "GET", "/api/v1/traces/{{r1}}", "pSupport", None, [st(200), J, eq("j.runId", "{{r1}}")], tenant=ACME),
]

# ----------------------------------------------------------------------------------------------- 3 lists
lists = [
    req("Runs, newest first", "GET", "/api/v1/traces?size=5", "op", None,
        [st(200), J, eq("j.size", 5), ok("j.content.length <= 5 && j.totalElements >= 2", "paged"),
         ok("j.content.every((r, i, a) => i === 0 || a[i - 1].lastEventAt >= r.lastEventAt)", "newest first")]),
    req("Runs of one employee", "GET", "/api/v1/traces?agent=scm-agent-acme-order-desk&size=50", "op", None,
        [st(200), J, ok("j.content.length > 0 && j.content.every(r => r.agent.id === 'scm-agent-acme-order-desk')", "only the order desk")]),
    req("Runs by status", "GET", "/api/v1/traces?status=FAILED&size=50", "op", None,
        [st(200), J, ok("j.content.length > 0 && j.content.every(r => r.status === 'FAILED')", "only failed runs")]),
    req("Runs by task text", "GET", "/api/v1/traces?q=" + RUN, "op", None, [st(200), J, eq("j.totalElements", 2)]),
    req("Runs with a refusal", "GET", "/api/v1/traces?denied=true&size=50", "op", None,
        [st(200), J, ok("j.content.every(r => r.counts.denials > 0)", "each one was refused something")]),
    req("Evidence by type", "GET", "/api/v1/events?type=AgentRunCompleted&size=10", "auditor", None,
        [st(200), J, ok("j.content.length > 0 && j.content.every(e => e.type === 'AgentRunCompleted' && e.service === 'agent-runtime')", "only that type")]),
    req("Evidence by outcome", "GET", "/api/v1/events?outcome=SUCCESS&size=10", "auditor", None,
        [st(200), J, ok("j.content.every(e => e.outcome === 'SUCCESS')", "only successes")]),
    req("Where the evidence comes from", "GET", "/api/v1/sources", "auditor", None,
        [st(200), J, eq("j.map(s => s.service)", ["agent-runtime", "llm-gateway", "mcp-gateway", "approval-inbox"]),
         ok("j.filter(s => s.service !== 'approval-inbox').every(s => s.events > 0 && s.last24h > 0)", "this run's services reported today")]),
    req("Overview", "GET", "/api/v1/overview", "gov", None,
        [st(200), J, ok("j.totals.runs >= 2 && j.totals.modelCalls >= 3 && j.totals.toolCalls >= 1", "totals"),
         ok("j.recent.length > 0 && j.recent.length <= 8", "latest runs"), eq("j.chain.exists", True)]),
    neg("unknown status", "GET", "/api/v1/traces?status=SLEEPING", "op", 400, "VALIDATION_FAILED"),
    neg("unknown service", "GET", "/api/v1/events?service=billing", "op", 400, "VALIDATION_FAILED"),
    neg("page size too large", "GET", "/api/v1/traces?size=500", "op", 400, "VALIDATION_FAILED"),
    neg("page not a number", "GET", "/api/v1/events?page=x", "op", 400, "VALIDATION_FAILED"),
]

# ----------------------------------------------------------------------------------------------- 4 integrity
integrity = [
    neg("an operator cannot verify", "POST", "/api/v1/chain/verify", "op", 403, "FORBIDDEN"),
    neg("platform support cannot verify", "POST", "/api/v1/chain/verify", "pSupport", 403, "FORBIDDEN", tenant=ACME),
    neg("an operator cannot anchor", "POST", "/api/v1/chain/anchor", "op", 403, "FORBIDDEN"),
    req("The chain before", "GET", "/api/v1/chain", "auditor", None,
        [st(200), J, eq("j.chain", "AI-EVIDENCE"), eq("j.exists", True), ok("j.headSequence > 0 && /^[0-9a-f]{64}$/.test(j.headHash)", "a head"),
         setv("headBefore", "j.headSequence")]),
    req("The auditor verifies the whole chain", "POST", "/api/v1/chain/verify", "auditor", None,
        [st(201), J, eq("j.result", "PASSED"), eq("j.issues", 0), ok("j.entriesChecked >= Number(pm.collectionVariables.get('headBefore'))", "every entry"),
         ok("j.entriesChecked === j.headSequence", "up to the head"), setv("checkId", "j.checkId")]),
    req("The check is kept", "GET", "/api/v1/checks/{{checkId}}", "op", None,
        [st(200), J, eq("j.result", "PASSED"), eq("j.kind", "MANUAL"), eq("j.issueList", []), ok("j.by.length > 0", "who checked")]),
    neg("GLOBEX cannot see an ACME check", "GET", "/api/v1/checks/{{checkId}}", "gxAuditor", 404, "CHECK_NOT_FOUND"),
    req("The governor anchors the head", "POST", "/api/v1/chain/anchor", "gov", None,
        [st(201), J, ok("j.sequence >= Number(pm.collectionVariables.get('headBefore'))", "at the head"), ok("j.entriesSinceLastAnchor > 0", "new entries"),
         ok("j.signature.startsWith('hmac-sha256:')", "signed"), setv("anchorSeq", "j.sequence"), setv("anchorHash", "j.anchorHash")]),
    neg("anchoring twice: nothing new", "POST", "/api/v1/chain/anchor", "auditor", 409, "NOTHING_NEW"),
    req("The chain after: the anchor and the check", "GET", "/api/v1/chain", "op", None,
        [st(200), J, ok("j.lastAnchor.sequence === Number(pm.collectionVariables.get('anchorSeq'))", "the new anchor"),
         eq("j.lastAnchor.anchorHash", "{{anchorHash}}"), eq("j.sinceLastAnchor", 0), eq("j.lastCheck.checkId", "{{checkId}}")]),
    req("The security admin verifies GLOBEX", "POST", "/api/v1/chain/verify", "secAdmin", None, [st(201), J, eq("j.result", "PASSED")], tenant=GLOBEX),
    req("The GLOBEX auditor sees only GLOBEX's chain", "GET", "/api/v1/chain", "gxAuditor", None,
        [st(200), J, ok("j.lastCheck && j.lastCheck.by.includes('security-admin')", "the security admin's check"),
         ok("j.headSequence !== Number(pm.collectionVariables.get('anchorSeq'))", "another chain")]),
]

# ----------------------------------------------------------------------------------------------- 5 outside witness
witness = [
    poll("audit-service received the anchor", "GET", "/api/v1/audit-events?sourceService=ai-audit&eventType=AiEvidenceChainAnchored&tenantId=" + ACME + "&size=20",
         "tAudit", "pm.response.code === 200 && (j.content || []).some(e => e.resourceId === 'AI-EVIDENCE#' + pm.collectionVariables.get('anchorSeq'))",
         ["const mine = j.content.find(e => e.resourceId === 'AI-EVIDENCE#' + pm.collectionVariables.get('anchorSeq'));", setv("auditAnchorId", "mine.eventId"),
          eq("mine.sourceService", "ai-audit"), eq("mine.category", "SYSTEM"), eq("mine.outcome", "SUCCESS")],
         base="{{auditUrl}}"),
    poll("... with the same entry and hash as ai-audit", "GET", "/api/v1/audit-events/{{auditAnchorId}}", "tAudit",
         "pm.response.code === 200 && j.metadata && j.metadata.sequence === Number(pm.collectionVariables.get('anchorSeq'))",
         [eq("j.metadata.anchorHash", "{{anchorHash}}"), eq("j.metadata.chain", "AI-EVIDENCE"), ok("j.metadata.signature.startsWith('hmac-sha256:')", "signed")],
         base="{{auditUrl}}"),
    poll("audit-service received the verification", "GET", "/api/v1/audit-events?sourceService=ai-audit&eventType=AiEvidenceChainVerified&tenantId=" + ACME + "&size=50",
         "tAudit", "pm.response.code === 200 && (j.content || []).some(e => e.resourceId === pm.collectionVariables.get('checkId'))",
         ["const v = j.content.find(e => e.resourceId === pm.collectionVariables.get('checkId'));", eq("v.outcome", "SUCCESS"), eq("v.severity", "INFO")],
         base="{{auditUrl}}"),
]

folders = [("0 Tokens", tokens), ("1 Access", access), ("2 A live AI run becomes evidence", live), ("3 Lists and filters", lists),
           ("4 Verify and anchor", integrity), ("5 The outside witness (audit-service)", witness)]

coll = {"info": {"name": "ai-audit",
                 "description": "Rollingstone SCM ai-audit, end to end with real services: scripted AI runs in agent-runtime, their audit "
                                "events read from Kafka into per-run traces, evidence kept as received in a per-tenant hash chain, "
                                "verification, anchoring and the anchor arriving at audit-service. Plus roles, tenants and validation. "
                                "Run with tools/api-testing/run-ai-audit.sh (secrets from infrastructure/.env).",
                 "schema": "https://schema.getpostman.com/json/collection/v2.1.0/collection.json"},
        "item": [{"name": n, "item": items} for n, items in folders],
        "variable": [{"key": "runId", "value": ""}, {"key": "polls", "value": "0"}]}

env = {"name": "ai-audit local", "values": [
    {"key": "baseUrl", "value": "http://localhost:7121", "enabled": True},
    {"key": "rtUrl", "value": "http://localhost:7120", "enabled": True},
    {"key": "auditUrl", "value": "http://localhost:7102", "enabled": True},
    {"key": "tokenUrl", "value": "http://localhost:8080/realms/rollingstone-scm/protocol/openid-connect/token", "enabled": True}]
    + [{"key": t[3], "value": "", "type": "secret", "enabled": True} for t in TOKENS]}

names = [r["name"] for _, items in folders for r in items]
dupes = sorted({n for n in names if names.count(n) > 1})
if dupes:
    sys.exit("duplicate request names: " + ", ".join(dupes))

os.makedirs(OUT, exist_ok=True)
with open(os.path.join(OUT, "ai-audit.postman_collection.json"), "w") as f:
    json.dump(coll, f, indent=1)
    f.write("\n")
with open(os.path.join(OUT, "local.postman_environment.json"), "w") as f:
    json.dump(env, f, indent=2)
    f.write("\n")
print(sum(len(i) for _, i in folders), "requests in", len(folders), "folders")
