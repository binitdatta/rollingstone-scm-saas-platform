#!/usr/bin/env python3
"""Generates postman/ai-workers-riley/ from this file; the request helpers are those of build-ai-workers-collection.py.

    python3 tools/api-testing/builders/build-ai-workers-riley-collection.py
    cd tools/api-testing && ./run-ai-workers-riley.sh

The run goes the whole way with real services and the simulated Claude (no cost), for one item in DC-NJ, where there is no stock:
  1. a buyer enters a reorder level; a look finds the shortage; a second look opens no second case;
  2. Riley proposes an order, a buyer approves it, a draft appears; while it is a draft nothing is ordered twice;
  3. the draft is cancelled: the case goes back to a person, who asks again;
  4. the second draft is submitted, approved by a second buyer and issued: the case closes, the order covers the shortage;
  5. a higher level gives a large order: a buyer alone is not enough, the procurement manager rejects it, the item stays quiet
     until the level is saved again;
  6. every step is in audit; the test's orders are cancelled, its level switched off, the settings put back.
Every record it decides about is one this run created. Python standard library only.
"""
import importlib.util, json, os, sys

HERE = os.path.dirname(os.path.abspath(__file__))
sys.argv = sys.argv[:1]
spec = importlib.util.spec_from_file_location("kai", os.path.join(HERE, "build-ai-workers-collection.py"))
kai = importlib.util.module_from_spec(spec)
spec.loader.exec_module(kai)
req, st, err, ok, eq, setv, neg, poll, token, J, ACME, GLOBEX = (getattr(kai, n) for n in "req st err ok eq setv neg poll token J ACME GLOBEX".split())
W, ITEM, NJ = "/api/v1/workers/buyer", "COLA-ZERO-330-CAN", "DC-NJ"
HITL, PO, AUDIT, AIA, RT, INV, SUP = "{{inboxUrl}}", "{{poUrl}}", "{{auditUrl}}", "{{aiAuditUrl}}", "{{rtUrl}}", "{{invUrl}}", "{{supUrl}}"

TOKENS = [
    ("buyer", "buyer", "scm-test-aiworkers-acme-buyer", "aiwAcmeBuyerSecret", "procurement-buyer", ACME, "scm-ai-workers"),
    ("inventory controller", "ctl", "scm-test-aiworkers-acme-controller", "aiwAcmeControllerSecret", "inventory-controller", ACME, "scm-ai-workers"),
    ("AI governance admin", "gov", "scm-test-aiworkers-acme-governor", "aiwAcmeGovernorSecret", "ai-governance-admin", ACME, "scm-ai-workers"),
    ("auditor", "auditor", "scm-test-aiworkers-acme-auditor", "aiwAcmeAuditorSecret", "auditor", ACME, "scm-ai-workers"),
    ("viewer (no ai-workers role)", "viewer", "scm-test-aiworkers-acme-viewer", "aiwAcmeViewerSecret", "tenant-viewer", ACME, "scm-ai-workers"),
    ("GLOBEX tenant admin", "globex", "scm-test-aiworkers-globex-admin", "aiwGlobexAdminSecret", "tenant-admin", GLOBEX, "scm-ai-workers"),
    ("Riley's service identity in ACME", "svc", "scm-ai-workers-procurement-acme", "aiwServiceSecret", "ai-work-dispatcher", ACME, "scm-purchase-order-service"),
    ("Riley's own identity (AI employee)", "riley", "scm-agent-acme-buyer", "agentBuyerSecret", "ai-agent", ACME, "scm-mcp-gateway"),
    ("approval inbox: buyer", "hBuyer", "scm-test-hitl-acme-buyer", "hitlAcmeBuyerSecret", "procurement-buyer", ACME, "scm-approval-inbox"),
    ("approval inbox: procurement manager", "hMgr", "scm-test-hitl-acme-procurement", "hitlAcmeProcurementSecret", "procurement-manager", ACME, "scm-approval-inbox"),
    ("purchase orders: buyer", "pBuyer", "scm-test-po-acme-buyer", "poBuyerSecret", "procurement-buyer", ACME, "scm-purchase-order-service"),
    ("purchase orders: second buyer", "pBuyer2", "scm-test-po-acme-buyer2", "poBuyer2Secret", "procurement-buyer", ACME, "scm-purchase-order-service"),
    ("purchase orders: manager", "pMgr", "scm-test-po-acme-manager", "poManagerSecret", "procurement-manager", ACME, "scm-purchase-order-service"),
    ("audit reader", "tAudit", "scm-test-security-admin", "auditSecurityAdminSecret", None, None, None),
    ("ai-audit auditor", "aAudit", "scm-test-aiaudit-acme-auditor", "aiauditAcmeAuditorSecret", "auditor", ACME, "scm-ai-audit"),
]
tokens = [token(*t, first=(i == 0)) for i, t in enumerate(TOKENS)]
MINE = f"j.levels.find(l => l.item === '{ITEM}' && l.facility === '{NJ}')"
ADVICE = "const a = j.attemptList[0]; const p = a && a.proposals[0];"


def look(name, expect):
    return req(name, "POST", W + "/look", "buyer", None, [st(200), J, eq("j.opened.length", expect)] + ([setv("case", "j.opened[0]")] if expect else []))


def case(name, until, tests=()):
    return poll(name, "GET", W + "/cases/{{case}}", "buyer", "pm.response.code === 200 && " + until, tests, tries=50)


def level(name, point, target, active=True):
    return req(name, "PUT", W + "/levels/{{level}}", "buyer", '{"reorderPoint": %d, "targetLevel": %d, "active": %s, "note": "API test", "version": {{ver}}}' % (point, target, str(active).lower()),
               [st(200), J, eq("j.active", active), setv("ver", "j.version")])


def request(name):
    return poll(name, "GET", "/api/v1/requests/{{approval}}", "hBuyer", "pm.response.code === 200 && j.status === 'PENDING'", [setv("hash", "j.actionHash")], base=HITL)     # it reaches the inbox over Kafka


def decide(name, who, decision, tests, text="API test of Riley"):
    return req(name, "POST", "/api/v1/requests/{{approval}}/" + decision, who, {"actionHash": "{{hash}}", "justification": text}, [st(200), J] + tests, base=HITL)


def order(name, action, who, status, var="po", comment=True):
    return req(name, "POST", "/api/v1/purchase-orders/{{%s}}/%s" % (var, action), who, {"comment": "API test of Riley"}, [st(200), J, eq("j.status", status)], base=PO)


def advice(name, cases, *more):
    return case(name, "j.status === 'WAITING_DECISION'", [ADVICE, eq("p.type", "ORDER"), ok(f"p.summary.includes('{cases} CS24 {ITEM}')", "the supplier's own unit, rounded to its rules"),
                ok("a.evidence.some(e => e.tool === 'find_supply_options' && !e.isError)", "Riley compared the suppliers"), setv("approval", "p.approvalId"), setv("runRef", "a.runId"), *more])


LEVEL = {"facility": NJ, "item": ITEM, "reorderPoint": 1000, "targetLevel": 2400, "note": "API test"}
access = [
    neg("no token", "GET", W + "/levels", None, 401, "UNAUTHENTICATED"),
    neg("an inventory controller does not see Riley's cases", "GET", W + "/cases", "ctl", 403, "FORBIDDEN"),
    neg("a buyer does not see Kai's cases", "GET", "/api/v1/workers/inventory-controller/cases", "buyer", 403, "FORBIDDEN"),
    neg("a viewer has no role here", "GET", W + "/levels", "viewer", 403, "FORBIDDEN"),
    neg("Kai has no reorder levels", "GET", "/api/v1/workers/inventory-controller/levels", "gov", 404, "NO_LEVELS"),
    req("NEG an auditor enters no level", "POST", W + "/levels", "auditor", LEVEL, [st(403), err("FORBIDDEN")]),
    req("NEG AI governance enters no level", "POST", W + "/levels", "gov", LEVEL, [st(403), err("FORBIDDEN")]),
    req("NEG a buyer does not change the settings", "PUT", W + "/settings", "buyer", {"minUnits": 0}, [st(403), err("FORBIDDEN")]),
    req("Riley's service identity cannot create an order", "POST", "/api/v1/purchase-orders", "svc", {"supplierCode": "SUP-CANCO", "supplierSiteCode": "DET-PLANT", "organizationCode": "X", "legalEntityCode": "X",
        "currencyCode": "USD", "orderTypeCode": "STANDARD", "lines": [{"itemCode": ITEM, "quantity": 100, "uomCode": "CS24", "facilityCode": NJ, "deliveryDate": "2030-01-01"}]}, [st(403)], base=PO,
        headers={"Idempotency-Key": "riley-n-{{runId}}"}),
    req("Riley's service identity cannot change a supplier", "POST", "/api/v1/suppliers", "svc", {"code": "X", "name": "X"}, [st(403)], base=SUP),
    req("Riley's own token is no use in the approval inbox", "GET", "/api/v1/requests", "riley", None, [st(401)], base=HITL),
]
setup = [
    req("The settings now (put back at the end)", "GET", "/api/v1/workers", "gov", None, [st(200), J, "const r = j.workers.find(w => w.worker === 'buyer');",
        setv("before", "JSON.stringify({automatic: r.automatic, minUnits: r.minUnits, dailyTaskLimit: r.dailyTaskLimit})")]),
    req("By hand only, during this run", "PUT", W + "/settings", "gov", {"automatic": False, "minUnits": 1, "dailyTaskLimit": 100}, [st(200)]),
    req("NEG an unknown item", "POST", W + "/levels", "buyer", {**LEVEL, "item": "NO-SUCH-ITEM"}, [st(400), err("VALIDATION_FAILED"), J, eq("j.violations[0].field", "item")]),
    req("NEG a warehouse nobody delivers to", "POST", W + "/levels", "buyer", {**LEVEL, "facility": "NO-SUCH-DC"}, [st(400), J, eq("j.violations[0].field", "facility")]),
    req("NEG a target below the reorder point", "POST", W + "/levels", "buyer", {**LEVEL, "targetLevel": 10}, [st(400), J, eq("j.violations[0].field", "targetLevel")]),
    req("The buyer enters a level (or an earlier run did)", "POST", W + "/levels", "buyer", LEVEL, ['pm.test("201 or 409", () => pm.expect(pm.response.code).to.be.oneOf([201, 409]));']),
    req("Find it", "GET", W + "/levels", "buyer", None, [st(200), J, setv("level", MINE + ".levelId"), setv("ver", MINE + ".version")]),
    level("Reorder point 1,000, target 2,400", 1000, 2400),
    req("NEG an outdated page cannot overwrite it", "PUT", W + "/levels/{{level}}", "buyer", '{"targetLevel": 9999, "version": 999999}', [st(409), err("VERSION_CONFLICT")]),
    neg("GLOBEX does not see it", "GET", W + "/levels/{{level}}", "globex", 404, "LEVEL_NOT_FOUND"),
]
first = [
    look("Look: one shortage", 1), look("Look again: no second case", 0),
    neg("GLOBEX does not see the case", "GET", W + "/cases/{{case}}", "globex", 404, "CASE_NOT_FOUND"),
    advice("Riley advises 100 cases from the eligible supplier", 100, eq("j.title", f"{ITEM} in {NJ}: 2,400 below target"), setv("firstCase", "j.caseId")),
    req("No order exists before a person decides", "GET", f"/api/v1/purchase-orders?item={ITEM}&size=1", "pBuyer", None,
        [st(200), J, eq(f"j.itemTotals.filter(t => t.facilityCode === '{NJ}' && !['CANCELLED', 'CLOSED', 'RECEIVED'].includes(t.status)).length", 0)], base=PO),
    request("The request in the approval inbox"),
    decide("A buyer approves: a draft appears", "hBuyer", "approve", [eq("j.status", "EXECUTED"), eq("j.result.status", "DRAFT"), setv("po", "j.result.poNumber")]),
    case("Not done: a person must submit the draft", "j.status === 'CARRYING_OUT'", [ok("j.waitingFor.includes(pm.collectionVariables.get('po')) && j.waitingFor.includes('submits')", "it says who does what")]),
    look("A draft counts: nothing is ordered twice", 0),
    order("The draft is cancelled", "cancel", "pBuyer", "CANCELLED"),
    look("Look: the same case, no new one", 0),
    case("The case goes back to a person", "j.status === 'NEEDS_ATTENTION'", [ok("j.waitingFor.includes('was cancelled')", "it says why")]),
    req("The buyer asks Riley again", "POST", W + "/cases/{{case}}/ask-again", "buyer", None, [st(200)]),
]
second = [
    case("Riley advises again", "j.status === 'WAITING_DECISION' && j.attempts === 2", [ADVICE, setv("approval", "p.approvalId"), setv("runRef", "a.runId")]),
    request("The second request"),
    decide("Approved again", "hBuyer", "approve", [eq("j.status", "EXECUTED"), setv("po", "j.result.poNumber")]),
    order("The buyer submits it", "submit", "pBuyer", "PENDING_APPROVAL"),
    order("A second buyer approves it", "approve", "pBuyer2", "APPROVED"),
    req("Approved is not issued: the case is still open", "GET", W + "/cases/{{case}}", "buyer", None, [st(200), J, eq("j.result", None)]),
    order("The buyer issues it to the supplier", "issue", "pBuyer", "ISSUED"),
    look("Look: the order covers the shortage", 0),
    case("Closed: the order is with the supplier", "j.status === 'CLOSED'", [eq("j.result.code", "ORDER_ISSUED"), eq("j.result.reference", "{{po}}")]),
    req("The level shows it", "GET", W + "/levels/{{level}}", "auditor", None, [st(200), J, eq("j.state", "COVERED"), eq("j.position.onOrder", 2400), eq("j.position.available", 0), eq("j.openCase", None)]),
]
large = [
    level("Reorder point 20,000, target 30,000", 20000, 30000),
    look("Look: short again, a new case", 1),
    advice("Riley advises a large order", 1150),
    request("The large request"),
    decide("A buyer alone is not enough", "hBuyer", "approve", [eq("j.status", "PENDING"), ok("!j.result", "no order yet")]),
    decide("The procurement manager rejects it", "hMgr", "reject", [eq("j.status", "REJECTED")], "Too much for this season"),
    case("Closed: rejected, with the reason", "j.status === 'CLOSED'", [eq("j.result.code", "ADVICE_REJECTED"), ok("j.result.text.includes('Too much for this season')", "the reason")]),
    look("The same shortage stays quiet", 0),
    req("The level says until when", "GET", W + "/levels/{{level}}", "buyer", None, [st(200), J, eq("j.state", "SHORT"), ok("!!j.quietUntil", "quiet until")]),
    level("The buyer saves the level again", 20000, 30000),
    look("Now it is a new case", 1),
    advice("Riley advises once more", 1150),
    level("The buyer switches the level off", 20000, 30000, active=False),
    case("The case stays open while its request waits", "(j.waitingFor || '').includes('reject the request')", [eq("j.status", "WAITING_DECISION")]),
    request("The request that is no longer needed"),
    decide("Rejected", "hBuyer", "reject", [eq("j.status", "REJECTED")], "No longer needed"),
    case("Closed", "j.status === 'CLOSED'"),
]
proof = [
    poll("audit-service has every step of the first case", "GET", "/api/v1/audit-events?sourceService=ai-workers&tenantId=" + ACME + "&size=100", "tAudit",
         "['AiCaseOpened','AiCaseGivenToEmployee','AiCaseNeedsAttention','AiCaseAskedAgain','AiCaseClosed'].every(t => (j.content || []).some(e => e.eventType === t && e.resourceId === pm.collectionVariables.get('firstCase')))", base=AUDIT),
    poll("audit-service has the level's changes", "GET", "/api/v1/audit-events?sourceService=ai-workers&tenantId=" + ACME + "&size=100", "tAudit",
         "(j.content || []).some(e => e.eventType === 'ReorderLevelChanged' && e.resourceId === pm.collectionVariables.get('level'))", base=AUDIT),
    poll("ai-audit has Riley's run", "GET", "/api/v1/traces/{{runRef}}", "aAudit", "pm.response.code === 200 && j.status === 'COMPLETED'", base=AIA),
]
clean = [
    order("The issued test order is cancelled", "cancel", "pMgr", "CANCELLED"),
    req("Nothing of the test is on order", "GET", f"/api/v1/purchase-orders?item={ITEM}&size=1", "pBuyer", None,
        [st(200), J, eq(f"j.itemTotals.filter(t => t.facilityCode === '{NJ}' && !['CANCELLED', 'CLOSED', 'RECEIVED'].includes(t.status)).length", 0)], base=PO),
    look("Look: a level that is off finds nothing", 0),
    req("Put the settings back", "PUT", W + "/settings", "gov", "{{before}}", [st(200)]),
]
folders = [("0 Tokens", tokens), ("1 Access", access), ("2 Reorder level", setup), ("3 Shortage, draft, cancelled", first), ("4 Asked again, up to the issued order", second),
           ("5 A large order, rejected", large), ("6 Proof", proof), ("7 Clean up", clean)]
names = [r["name"] for _, items in folders for r in items]
dupes = sorted({n for n in names if names.count(n) > 1})
if dupes:
    sys.exit("duplicate request names: " + ", ".join(dupes))
OUT = os.path.join(kai.ROOT, "postman", "ai-workers-riley")
os.makedirs(OUT, exist_ok=True)
coll = {"info": {"name": "ai-workers: Riley", "description": "Riley, the AI buyer, end to end with real services and the simulated Claude. Run with tools/api-testing/run-ai-workers-riley.sh.",
                 "schema": "https://schema.getpostman.com/json/collection/v2.1.0/collection.json"},
        "item": [{"name": n, "item": items} for n, items in folders], "variable": [{"key": "runId", "value": ""}, {"key": "polls", "value": "0"}]}
urls = {"baseUrl": 7122, "invUrl": 7111, "poUrl": 7112, "supUrl": 7106, "inboxUrl": 7118, "rtUrl": 7120, "auditUrl": 7102, "aiAuditUrl": 7121}
env = {"name": "ai-workers Riley local", "values": [{"key": k, "value": f"http://localhost:{p}", "enabled": True} for k, p in urls.items()]
       + [{"key": "tokenUrl", "value": "http://localhost:8080/realms/rollingstone-scm/protocol/openid-connect/token", "enabled": True}]
       + [{"key": t[3], "value": "", "type": "secret", "enabled": True} for t in TOKENS]}
for name, doc in (("ai-workers-riley.postman_collection.json", coll), ("local.postman_environment.json", env)):
    with open(os.path.join(OUT, name), "w") as f:
        json.dump(doc, f, indent=1)
        f.write("\n")
print(len(names), "requests in", len(folders), "folders")
