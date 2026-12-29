#!/usr/bin/env python3
"""Generates postman/ai-workers/ (the collection and the local environment) from this file.

Edit the requests here, not in the JSON: the JSON is overwritten.

    python3 tools/api-testing/builders/build-ai-workers-collection.py
    cd tools/api-testing && ./run-ai-workers.sh

The run goes the whole way with real services and the simulated Claude (no cost), in the test facility DC-NJ:
  1. a count finds 7 cloths the system does not have; ai-workers opens one case, a second look opens none;
  2. Kai advises to count again; a person approves in the inbox; the location is counted again; the case closes;
  3. the second round finds the same 7: a new case, Kai advises to accept, a person approves, a second person approves the
     correction in inventory, stock changes, the case closes as "stock corrected";
  4. another system reports 10: a case, Kai proposes a count, a person rejects it, the case closes;
  5. the case events reach audit-service and the AI run is in ai-audit;
  6. the 7 cloths are taken out again and the settings are put back.
Every record it decides about is one this run created. Python standard library only.
"""
import json, os, re, sys

ROOT = sys.argv[1] if len(sys.argv) > 1 else os.path.abspath(os.path.join(os.path.dirname(__file__), "..", "..", ".."))
OUT = os.path.join(ROOT, "postman", "ai-workers")
ACME = "7c9e6679-7425-40de-944b-e07fc1f90ae7"
GLOBEX = "3f2b8e1a-5d4c-4b9a-8e7f-1a2b3c4d5e6f"
W = "/api/v1/workers/inventory-controller"
NJ, P2, CLOTH, OWNER = "DC-NJ", "WH-NJ-PICK-A-P-002", "CLOTH-MICROFIBER-3PK", "ACME-US"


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
                f"if (!({until}) && polls < {tries} && ![400, 401, 403, 500{", 404" if "/cases/" in path else ""}].includes(pm.response.code)) {{ pm.collectionVariables.set('polls', polls + 1); const t = Date.now() + 1000; "
                "while (Date.now() < t) {} pm.execution.setNextRequest(pm.info.requestName); return; }",
                "pm.collectionVariables.set('polls', 0);",
                f"pm.test({json.dumps('reached: ' + until)}, () => pm.expect({until}).to.be.true);"] + list(tests), base=base, tenant=tenant)


# ----------------------------------------------------------------------------------------------- tokens
TOKENS = [  # (label, var, client id, secret var, role, tenant, audience)
    ("inventory controller", "ctl", "scm-test-aiworkers-acme-controller", "aiwAcmeControllerSecret", "inventory-controller", ACME, "scm-ai-workers"),
    ("AI governance admin", "gov", "scm-test-aiworkers-acme-governor", "aiwAcmeGovernorSecret", "ai-governance-admin", ACME, "scm-ai-workers"),
    ("auditor", "auditor", "scm-test-aiworkers-acme-auditor", "aiwAcmeAuditorSecret", "auditor", ACME, "scm-ai-workers"),
    ("viewer (no ai-workers role)", "viewer", "scm-test-aiworkers-acme-viewer", "aiwAcmeViewerSecret", "tenant-viewer", ACME, "scm-ai-workers"),
    ("GLOBEX tenant admin", "globex", "scm-test-aiworkers-globex-admin", "aiwGlobexAdminSecret", "tenant-admin", GLOBEX, "scm-ai-workers"),
    ("platform support", "support", "scm-test-aiworkers-platform-support", "aiwPlatformSupportSecret", "platform-support", None, "scm-ai-workers"),
    ("the service identity of ai-workers in ACME", "svc", "scm-ai-workers-acme", "aiwServiceAcmeSecret", "ai-work-dispatcher", ACME, "scm-inventory-service"),
    ("inventory: associate", "iAssoc", "scm-test-inventory-acme-associate", "acmeAssociateSecret", "warehouse-associate", ACME, "scm-inventory-service"),
    ("inventory: supervisor", "iSup", "scm-test-inventory-acme-supervisor", "acmeSupervisorSecret", "warehouse-supervisor", ACME, "scm-inventory-service"),
    ("inventory: controller", "iCtl", "scm-test-inventory-acme-controller", "acmeControllerSecret", "inventory-controller", ACME, "scm-inventory-service"),
    ("inventory: manager", "iMgr", "scm-test-inventory-acme-manager", "acmeManagerSecret", "warehouse-manager", ACME, "scm-inventory-service"),
    ("approval inbox: inventory controller", "hCtl", "scm-test-hitl-acme-controller", "hitlAcmeControllerSecret", "inventory-controller", ACME, "scm-approval-inbox"),
    ("audit reader", "tAudit", "scm-test-security-admin", "auditSecurityAdminSecret", None, None, None),
    ("ai-audit auditor", "aAudit", "scm-test-aiaudit-acme-auditor", "aiauditAcmeAuditorSecret", "auditor", ACME, "scm-ai-audit"),
]
RUN_PRE = ['pm.collectionVariables.set("runId", Date.now().toString(36).toUpperCase());', 'pm.collectionVariables.set("startedAt", new Date(Date.now() - 1000).toISOString());']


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
                                       "tools/api-testing/run-ai-workers.sh."},
            "event": ([{"listen": "prerequest", "script": {"type": "text/javascript", "exec": RUN_PRE}}] if first else [])
                     + [{"listen": "test", "script": {"type": "text/javascript", "exec": tests}}]}


tokens = [token(*t, first=(i == 0)) for i, t in enumerate(TOKENS)]
INV, HITL, RT, AUDIT, AIA = "{{invUrl}}", "{{inboxUrl}}", "{{rtUrl}}", "{{auditUrl}}", "{{aiAuditUrl}}"


def idem(k):
    return {"Idempotency-Key": "aiw-" + k + "-{{runId}}"}


def look(name, expect):
    return req(name, "POST", W + "/look", "ctl", None, [st(200), J, eq("j.opened.length", expect)] + ([setv("case", "j.opened[0]")] if expect == 1 else []))


def case(name, until, tests=(), who="ctl"):
    return poll(name, "GET", W + "/cases/{{case}}", who, "pm.response.code === 200 && " + until, tests, tries=50)


def decide(k, decision, tests, text):
    return [req(f"The request in the approval inbox ({k})", "GET", "/api/v1/requests/{{approval}}", "hCtl", None, [st(200), J, eq("j.status", "PENDING"), setv("hash", "j.actionHash")], base=HITL),
            req(f"A person decides: {decision} ({k})", "POST", "/api/v1/requests/{{approval}}/" + decision, "hCtl", {"actionHash": "{{hash}}", "justification": text}, [st(200), J] + tests, base=HITL)]


def count(name, k):
    return req(name, "POST", "/api/v1/count-tasks/{{task}}/observations", "iAssoc", {"ownerCode": OWNER, "itemCode": CLOTH, "quantity": 7}, [st(201)], base=INV, headers=idem(k))


ADVICE = "const a = j.attemptList[0]; const p = a.proposals[0];"
access = [
    neg("no token", "GET", W + "/cases", None, 401, "UNAUTHENTICATED"),
    req("NEG a token of another service", "GET", W + "/cases", "iSup", None, [st(401), PROBLEM]),
    neg("a viewer has no role here (blind counts would show)", "GET", W + "/cases", "viewer", 403, "FORBIDDEN"),
    neg("platform support must name a tenant", "GET", W + "/cases", "support", 400, "TENANT_REQUIRED"),
    neg("ACME cannot name GLOBEX", "GET", W + "/cases", "ctl", 403, "TENANT_MISMATCH", tenant=GLOBEX),
    neg("no such worker", "GET", "/api/v1/workers/nobody", "ctl", 404, "WORKER_NOT_FOUND"),
    neg("a case id that is none", "GET", W + "/cases/nope", "ctl", 404, "CASE_NOT_FOUND"),
    neg("an auditor reads, but does not look", "POST", W + "/look", "auditor", 403, "FORBIDDEN"),
    neg("platform support reads, but does not look", "POST", W + "/look", "support", 403, "FORBIDDEN", tenant=ACME),
    req("NEG a controller does not change the settings", "PUT", W + "/settings", "ctl", {"minUnits": 0}, [st(403), err("FORBIDDEN"), PROBLEM]),
    req("Platform support sees ACME's overview", "GET", W, "support", None, [st(200), J, ok("typeof j.open === 'number'", "counts")], tenant=ACME),
    req("The service identity cannot touch stock", "POST", "/api/v1/adjustments", "svc", {"balanceId": 1, "quantityDelta": 1, "reasonCode": "FOUND"}, [st(403)], base=INV, headers=idem("n1")),
    req("The service identity cannot plan a count", "POST", "/api/v1/count-plans", "svc", {"facilityCode": NJ, "countType": "BLIND", "locationCodes": [P2]}, [st(403)], base=INV, headers=idem("n2")),
    req("The service identity cannot pause an employee", "POST", "/api/v1/agents/buyer/pause", "svc", {"reason": "It must not be able to"}, [st(403)], base=RT),
]
settings = [
    req("What Kai watches now (kept, put back at the end)", "GET", "/api/v1/workers", "gov", None,
        [st(200), J, setv("before", "JSON.stringify({automatic: j.workers[0].automatic, minUnits: j.workers[0].minUnits, dailyTaskLimit: j.workers[0].dailyTaskLimit, watchFrom: j.workers[0].watchFrom})")]),
    req("NEG settings that make no sense", "PUT", W + "/settings", "gov", {"intervalMinutes": 1, "dailyTaskLimit": 0, "minUnits": -1, "watchFrom": "2999-01-01"},
        [st(400), err("VALIDATION_FAILED"), J, eq("j.violations.map(v => v.field).sort()", ["dailyTaskLimit", "intervalMinutes", "minUnits", "watchFrom"])]),
    req("Watch from the start of this run, by hand only", "PUT", W + "/settings", "gov", '{"automatic": false, "minUnits": 1, "dailyTaskLimit": 100, "watchFrom": "{{startedAt}}"}',
        [st(200), J, eq("j.automatic", False), setv("ver", "j.version")]),
    req("NEG an outdated page cannot overwrite it", "PUT", W + "/settings", "gov", '{"minUnits": 5, "version": 999999}', [st(409), err("VERSION_CONFLICT")]),
]
first = [
    req("A blind count of one location", "POST", "/api/v1/count-plans", "iSup", {"facilityCode": NJ, "countType": "BLIND", "locationCodes": [P2]}, [st(201), J, setv("plan", "j.planNumber")], base=INV, headers=idem("c1")),
    req("To the floor", "POST", "/api/v1/count-plans/{{plan}}/release", "iSup", None, [st(200), J, setv("task", "j.taskList[0].taskId")], base=INV),
    count("7 cloths are there, the system has none", "c2"),
    look("Look: one new case", 1), look("Look again: no second case", 0),
    neg("GLOBEX does not see it", "GET", W + "/cases/{{case}}", "globex", 404, "CASE_NOT_FOUND"),
    case("Kai advises", "j.status === 'WAITING_DECISION'", [ADVICE, eq("j.title", CLOTH + " at " + P2 + ": +7 EA"), eq("p.type", "RECOUNT"), ok("p.rationale.length > 10", "with reasons"),
         ok("a.evidence.some(e => e.tool === 'get_count_variance' && !e.isError)", "what Kai saw is kept"), setv("approval", "p.approvalId"), setv("runRef", "a.runId"), setv("firstCase", "j.caseId")]),
    neg("while a decision waits nobody asks again", "POST", W + "/cases/{{case}}/ask-again", "ctl", 409, "CASE_STATE"),
] + decide("recount", "approve", [eq("j.status", "EXECUTED"), ok("j.outcome.resultRef.startsWith('recount of ')", "the recount is ordered")], "Count it again") + [
    case("The case is closed: counted again", "j.status === 'CLOSED'", [eq("j.result.code", "RECOUNT_ORDERED"), eq("j.history.map(h => h.to).filter((x, i, l) => x !== l[i-1]).pop()", "CLOSED"),
         eq("j.attemptList[0].proposals[0].decidedBy", "scm-test-hitl-acme-controller")]),
]
second = [
    count("Second round: again 7", "c3"),
    look("Look: the second round is a case of its own", 1),
    case("Kai advises to accept the confirmed count", "j.status === 'WAITING_DECISION'", [ADVICE, eq("p.type", "ACCEPT"), setv("approval", "p.approvalId"), setv("runRef", "a.runId")]),
] + decide("accept", "approve", [eq("j.status", "EXECUTED"), setv("adj", "j.outcome.resultRef.split(' ')[2]")], "Confirmed twice") + [
    case("Not done: a second person must approve the correction", "j.status === 'CARRYING_OUT'", [ok("j.waitingFor.includes(pm.collectionVariables.get('adj'))", "it names the correction"), eq("j.result", None)]),
    req("Stock has not changed yet", "GET", "/api/v1/stock-balances?facility=DC-NJ&item=" + CLOTH, "iSup", None, [st(200), J, eq("j.content.reduce((n, b) => n + b.onHand, 0)", 0)], base=INV),
    req("The manager approves the correction", "POST", "/api/v1/adjustments/{{adj}}/approve", "iMgr", {"comment": "Seen it myself"}, [st(200), J, eq("j.status", "APPROVED"), eq("j.quantityDelta", 7)], base=INV),
    case("Closed: stock corrected", "j.status === 'CLOSED'", [eq("j.result.code", "STOCK_CORRECTED"), ok("j.result.text.includes('+7 EA')", "how much"), eq("j.result.reference", "{{adj}}")]),
    req("Stock is 7", "GET", "/api/v1/stock-balances?facility=DC-NJ&item=" + CLOTH, "iSup", None, [st(200), J, eq("j.content.reduce((n, b) => n + b.onHand, 0)", 7),
        setv("balance", "j.content.find(b => b.onHand === 7).id || j.content.find(b => b.onHand === 7).balanceId")], base=INV),
    req("The count is finished", "POST", "/api/v1/count-plans/{{plan}}/close", "iSup", None, [st(200), J, eq("j.status", "CLOSED")], base=INV),
]
third = [
    req("ERP reports 10 cloths", "POST", "/api/v1/reconciliations", "iCtl", {"facilityCode": NJ, "sourceSystem": "ERP", "lines": [{"ownerCode": OWNER, "itemCode": CLOTH, "quantity": 10}]},
        [st(201), J, eq("j.mismatched", 1), setv("rec", "j.runNumber")], base=INV, headers=idem("r1")),
    look("Look: one case for the mismatch", 1),
    case("Kai proposes a count, never a correction", "j.status === 'WAITING_DECISION'", [ADVICE, eq("j.type", "SYSTEM_MISMATCH"), eq("p.type", "NEW_COUNT"), setv("approval", "p.approvalId")]),
    req("ERP reports the same again", "POST", "/api/v1/reconciliations", "iCtl", {"facilityCode": NJ, "sourceSystem": "ERP", "lines": [{"ownerCode": OWNER, "itemCode": CLOTH, "quantity": 10}]},
        [st(201)], base=INV, headers=idem("r2")),
    look("Look: it stays the same case", 0),
] + decide("mismatch", "reject", [eq("j.status", "REJECTED")], "ERP is wrong, not we") + [
    case("Closed: the advice was rejected, with the reason", "j.status === 'CLOSED'", [eq("j.result.code", "ADVICE_REJECTED"), ok("j.result.text.includes('ERP is wrong')", "the reason"), eq("j.alsoSeen", 1)]),
]
proof = [
    poll("audit-service has every step of the first case", "GET", "/api/v1/audit-events?sourceService=ai-workers&tenantId=" + ACME + "&size=100", "tAudit",
         "['AiCaseOpened','AiCaseGivenToEmployee','AiCaseClosed'].every(t => (j.content || []).some(e => e.eventType === t && e.resourceId === pm.collectionVariables.get('firstCase')))", base=AUDIT),
    poll("ai-audit has Kai's run", "GET", "/api/v1/traces/{{runRef}}", "aAudit", "pm.response.code === 200 && j.status === 'COMPLETED'", base=AIA),
    req("Lists: closed cases, by count number", "GET", W + "/cases?status=CLOSED&q={{plan}}", "auditor", None, [st(200), J, eq("j.totalElements", 2)]),
    neg("an unknown status", "GET", W + "/cases?status=WRONG", "ctl", 400, "VALIDATION_FAILED"),
    neg("a page that is none", "GET", W + "/cases?size=0", "ctl", 400, "VALIDATION_FAILED"),
    req("The overview adds up", "GET", W, "ctl", None, [st(200), J, eq("Object.entries(j.counts).filter(([k]) => k !== 'CLOSED').reduce((n, [, v]) => n + v, 0)", "OPEN").replace('"OPEN"', "j.open"), ok("j.advice.made >= 3", "proposals counted")]),
]
clean = [
    req("Take the 7 cloths out again", "POST", "/api/v1/adjustments", "iSup", '{"balanceId": {{balance}}, "quantityDelta": -7, "reasonCode": "LOST"}', [st(201), J, setv("adj2", "j.adjustmentNumber")], base=INV, headers=idem("z1")),
    req("Approved by the manager", "POST", "/api/v1/adjustments/{{adj2}}/approve", "iMgr", {"comment": "End of the test"}, [st(200)], base=INV),
    req("DC-NJ is empty again", "GET", "/api/v1/stock-balances?facility=DC-NJ&size=50", "iSup", None, [st(200), J, eq("j.totalElements", 0)], base=INV),
    req("Put the settings back", "PUT", W + "/settings", "gov", "{{before}}", [st(200), J, eq("j.watchFrom", "x").replace('"x"', "JSON.parse(pm.collectionVariables.get('before')).watchFrom")]),
]
folders = [("0 Tokens", tokens), ("1 Access", access), ("2 What Kai watches", settings), ("3 Count again", first), ("4 Accept, up to the corrected stock", second),
           ("5 Another system disagrees", third), ("6 Proof and lists", proof), ("7 Clean up", clean)]
names = [r["name"] for _, items in folders for r in items]
dupes = sorted({n for n in names if names.count(n) > 1})
if dupes:
    sys.exit("duplicate request names: " + ", ".join(dupes))
coll = {"info": {"name": "ai-workers", "description": "Rollingstone SCM ai-workers, end to end with real services and the simulated Claude. Run with tools/api-testing/run-ai-workers.sh.",
                 "schema": "https://schema.getpostman.com/json/collection/v2.1.0/collection.json"},
        "item": [{"name": n, "item": items} for n, items in folders], "variable": [{"key": "runId", "value": ""}, {"key": "polls", "value": "0"}]}
urls = {"baseUrl": 7122, "invUrl": 7111, "inboxUrl": 7118, "rtUrl": 7120, "auditUrl": 7102, "aiAuditUrl": 7121}
env = {"name": "ai-workers local", "values": [{"key": k, "value": f"http://localhost:{p}", "enabled": True} for k, p in urls.items()]
       + [{"key": "tokenUrl", "value": "http://localhost:8080/realms/rollingstone-scm/protocol/openid-connect/token", "enabled": True}]
       + [{"key": t[3], "value": "", "type": "secret", "enabled": True} for t in TOKENS]}
os.makedirs(OUT, exist_ok=True)
for name, doc in (("ai-workers.postman_collection.json", coll), ("local.postman_environment.json", env)):
    with open(os.path.join(OUT, name), "w") as f:
        json.dump(doc, f, indent=1)
        f.write("\n")
print(sum(len(i) for _, i in folders), "requests in", len(folders), "folders")
