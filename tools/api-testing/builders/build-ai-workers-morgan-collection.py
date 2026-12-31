#!/usr/bin/env python3
"""Generates postman/ai-workers-morgan/ from this file; the request helpers are those of build-ai-workers-collection.py.

    python3 tools/api-testing/builders/build-ai-workers-morgan-collection.py
    cd tools/api-testing && ./run-ai-workers-morgan.sh

The run goes the whole way with real services and the simulated Claude (no cost). Its orders ask for stock at DC-NJ, which has none:
  1. an order is short: a look finds it, a second look opens no second case;
  2. Morgan proposes DC-CHI, an order manager approves, the stock is reserved there, the case closes;
  3. a second order is rejected and stays quiet; ordering more of it makes it a case again only when something changed;
  4. a third order is settled by a person in order management: the case closes and its request changes nothing;
  5. every step is in audit; the test's orders are cancelled and give their stock back; the settings are put back.
Every record it decides about is one this run created. Python standard library only.
"""
import importlib.util, json, os, sys

HERE = os.path.dirname(os.path.abspath(__file__))
sys.argv = sys.argv[:1]
spec = importlib.util.spec_from_file_location("kai", os.path.join(HERE, "build-ai-workers-collection.py"))
kai = importlib.util.module_from_spec(spec)
spec.loader.exec_module(kai)
req, st, err, ok, eq, setv, neg, poll, token, J, ACME, GLOBEX = (getattr(kai, n) for n in "req st err ok eq setv neg poll token J ACME GLOBEX".split())
W, ITEM, NJ = "/api/v1/workers/order-desk", "COLA-330-CAN", "DC-NJ"
HITL, OM, AUDIT, AIA, INV = "{{inboxUrl}}", "{{omUrl}}", "{{auditUrl}}", "{{aiAuditUrl}}", "{{invUrl}}"
R = "{{runId}}"

TOKENS = [
    ("order manager", "orders", "scm-test-aiworkers-acme-orders", "aiwAcmeOrdersSecret", "order-manager", ACME, "scm-ai-workers"),
    ("inventory controller", "ctl", "scm-test-aiworkers-acme-controller", "aiwAcmeControllerSecret", "inventory-controller", ACME, "scm-ai-workers"),
    ("AI governance admin", "gov", "scm-test-aiworkers-acme-governor", "aiwAcmeGovernorSecret", "ai-governance-admin", ACME, "scm-ai-workers"),
    ("auditor", "auditor", "scm-test-aiworkers-acme-auditor", "aiwAcmeAuditorSecret", "auditor", ACME, "scm-ai-workers"),
    ("viewer (no ai-workers role)", "viewer", "scm-test-aiworkers-acme-viewer", "aiwAcmeViewerSecret", "tenant-viewer", ACME, "scm-ai-workers"),
    ("GLOBEX tenant admin", "globex", "scm-test-aiworkers-globex-admin", "aiwGlobexAdminSecret", "tenant-admin", GLOBEX, "scm-ai-workers"),
    ("Morgan's service identity in ACME", "svc", "scm-ai-workers-fulfillment-acme", "aiwServiceSecret", "ai-work-dispatcher", ACME, "scm-order-management-service"),
    ("Morgan's own identity (AI employee)", "morgan", "scm-agent-acme-order-desk", "agentDeskSecret", "ai-agent", ACME, "scm-mcp-gateway"),
    ("approval inbox: order manager", "hOrders", "scm-test-hitl-acme-orders", "hitlAcmeOrdersSecret", "order-manager", ACME, "scm-approval-inbox"),
    ("approval inbox: buyer", "hBuyer", "scm-test-hitl-acme-buyer", "hitlAcmeBuyerSecret", "procurement-buyer", ACME, "scm-approval-inbox"),
    ("orders: order manager", "oOrders", "scm-test-om-acme-orders", "omOrdersSecret", "order-manager", ACME, "scm-order-management-service"),
    ("audit reader", "tAudit", "scm-test-security-admin", "auditSecurityAdminSecret", None, None, None),
    ("ai-audit auditor", "aAudit", "scm-test-aiaudit-acme-auditor", "aiauditAcmeAuditorSecret", "auditor", ACME, "scm-ai-audit"),
]
tokens = [token(*t, first=(i == 0)) for i, t in enumerate(TOKENS)]
ADVICE = "const a = j.attemptList[0]; const p = a && a.proposals[0];"
SHIP_TO = {"name": "Midwest Grocers DC", "line1": "2400 Channahon Rd", "city": "Joliet", "subdivision": "US-IL", "postalCode": "60436", "countryCode": "US"}


def so(x):
    return "SO-" + R + "-M" + x


def new_order(x, cases=2):
    n = so(x)
    return [
        req(f"Order {x}: {cases} cases from {NJ}", "POST", "/api/v1/orders", "oOrders", {
            "orderNumber": n, "channelCode": "WEB", "customerAccountNumber": "MW-100045", "legalEntityCode": "ACME-US", "currencyCode": "USD", "shipTo": SHIP_TO,
            "deliveryGroups": [{"groupNumber": 1, "shipFromFacilityCode": NJ}], "lines": [{"lineNumber": 1, "itemCode": ITEM, "quantity": cases, "uomCode": "CS24", "unitPrice": 14.40}]},
            [st(201)], base=OM, headers={"Idempotency-Key": "morgan-" + x + "-" + R}),
        req(f"Order {x} is placed", "POST", f"/api/v1/orders/{n}/place", "oOrders", None, [st(200)], base=OM),
        state(f"Order {x} waits for stock", x, "j.status === 'BACKORDERED'")]


def state(name, x, until, tests=()):
    return poll(name, "GET", "/api/v1/orders/" + so(x), "oOrders", "pm.response.code === 200 && " + until, tests, base=OM, tries=30)


def act(name, x, action, body, tests=()):
    return req(name, "POST", f"/api/v1/orders/{so(x)}/{action}", "oOrders", body, [st(200), J] + list(tests), base=OM)


def look(name, expect):
    return req(name, "POST", W + "/look", "orders", None, [st(200), J, eq("j.opened.length", expect)] + ([setv("case", "j.opened[0]")] if expect else []))


def case(name, until, tests=(), who="orders"):
    return poll(name, "GET", W + "/cases/{{case}}", who, "pm.response.code === 200 && " + until, tests, tries=50)


def advice(name, *more):
    return case(name, "j.status === 'WAITING_DECISION'", [ADVICE, eq("p.type", "OTHER_WAREHOUSE"), ok(f"p.summary.includes('2 CS24 {ITEM}') && p.summary.includes('DC-CHI')", "what and where"),
                ok("a.evidence.some(e => e.tool === 'get_sales_order' && !e.isError)", "Morgan read the order"), setv("approval", "p.approvalId"), setv("runRef", "a.runId"), *more])


def request(name):
    return poll(name, "GET", "/api/v1/requests/{{approval}}", "hOrders", "pm.response.code === 200 && j.status === 'PENDING'", [setv("hash", "j.actionHash")], base=HITL)


def decide(name, who, decision, tests, text="API test of Morgan", code=200):
    return req(name, "POST", "/api/v1/requests/{{approval}}/" + decision, who, {"actionHash": "{{hash}}", "justification": text}, [st(code), J] + tests, base=HITL)


access = [
    neg("no token", "GET", W + "/cases", None, 401, "UNAUTHENTICATED"),
    neg("an inventory controller does not see Morgan's cases", "GET", W + "/cases", "ctl", 403, "FORBIDDEN"),
    neg("an order manager does not see Riley's cases", "GET", "/api/v1/workers/buyer/cases", "orders", 403, "FORBIDDEN"),
    neg("a viewer has no role here", "GET", W + "/cases", "viewer", 403, "FORBIDDEN"),
    neg("Morgan has no reorder levels", "GET", W + "/levels", "gov", 404, "NO_LEVELS"),
    req("NEG an auditor does not make Morgan look", "POST", W + "/look", "auditor", None, [st(403), err("FORBIDDEN")]),
    req("NEG an order manager does not change the settings", "PUT", W + "/settings", "orders", {"minUnits": 0}, [st(403), err("FORBIDDEN")]),
    req("Morgan's service identity cannot reserve stock for an order", "POST", "/api/v1/orders/SO-NONE/reallocate", "svc", None, [st(403)], base=OM),
    req("Morgan's own token is no use in order management", "GET", "/api/v1/orders", "morgan", None, [st(401)], base=OM),
    req("Morgan's own token is no use in the approval inbox", "GET", "/api/v1/requests", "morgan", None, [st(401)], base=HITL),
]
setup = [
    req("The settings now (put back at the end)", "GET", "/api/v1/workers", "gov", None, [st(200), J, "const r = j.workers.find(w => w.worker === 'order-desk');",
        setv("before", "JSON.stringify({automatic: r.automatic, minUnits: r.minUnits, dailyTaskLimit: r.dailyTaskLimit})")]),
    req("By hand only, during this run", "PUT", W + "/settings", "gov", {"automatic": False, "minUnits": 1, "dailyTaskLimit": 100}, [st(200)]),
    look("Nothing is short before the test", 0),
]
first = new_order("A") + [
    look("Look: one short order", 1), look("Look again: no second case", 0),
    neg("GLOBEX does not see the case", "GET", W + "/cases/{{case}}", "globex", 404, "CASE_NOT_FOUND"),
    advice("Morgan advises DC-CHI", eq("j.title", f"Order {so('A')}: 48 short, {ITEM}"), setv("firstCase", "j.caseId")),
    state("The order is untouched before a person decides", "A", "true", [eq("j.status", "BACKORDERED"), eq("j.deliveryGroups.length", 1)]),
    request("The request in the approval inbox"),
    decide("NEG a buyer decides nothing about orders", "hBuyer", "approve", [], code=403),
    decide("An order manager approves", "hOrders", "approve", [eq("j.status", "EXECUTED"), ok("j.resultRef.includes('DC-CHI')", "stock asked at DC-CHI")]),
    state("The order has its stock at DC-CHI", "A", "j.status === 'ALLOCATED'", [ok("j.lines[0].reservations.some(r => r.facilityCode === 'DC-CHI' && Number(r.reserved) === 48)", "48 reserved at DC-CHI")]),
    case("Closed: stock reserved", "j.status === 'CLOSED'", [eq("j.result.code", "STOCK_RESERVED")]),
    look("Look: nothing left to do", 0),
]
second = new_order("B") + [
    look("Look: the second order", 1), advice("Morgan advises again"), request("The second request"),
    decide("The order manager rejects it", "hOrders", "reject", [eq("j.status", "REJECTED")], "The customer waits for Newark"),
    case("Closed: rejected, with the reason", "j.status === 'CLOSED'", [eq("j.result.code", "ADVICE_REJECTED"), ok("j.result.text.includes('waits for Newark')", "the reason")]),
    look("The same shortage stays quiet", 0),
    act("A person records the expected day", "B", "expected-supply", {"expectedOn": "2099-01-31"}),
    look("Still quiet", 0),
]
third = new_order("C") + [
    look("Look: the third order", 1), advice("Morgan advises once more"), request("The third request"),
    act("A person reserves at DC-CHI in order management itself", "C", "reallocate", {"shipFromFacilityCode": "DC-CHI"}),
    state("The order has its stock", "C", "j.status === 'ALLOCATED'"),
    decide("The late request is rejected", "hOrders", "reject", [eq("j.status", "REJECTED")], "Done by hand"),
    case("The case is closed", "j.status === 'CLOSED'"),
]
proof = [
    poll("audit-service has every step of the first case", "GET", "/api/v1/audit-events?sourceService=ai-workers&tenantId=" + ACME + "&size=100", "tAudit",
         "['AiCaseOpened','AiCaseGivenToEmployee','AiCaseClosed'].every(t => (j.content || []).some(e => e.eventType === t && e.resourceId === pm.collectionVariables.get('firstCase')))", base=AUDIT),
    poll("ai-audit has Morgan's run", "GET", "/api/v1/traces/{{runRef}}", "aAudit", "pm.response.code === 200 && j.status === 'COMPLETED'", base=AIA),
]
clean = [x for o in "ABC" for x in (act(f"Order {o} is cancelled", o, "cancel", {"reasonCode": "CUSTOMER_REQUEST", "comment": "API test of Morgan"}),
                                    state(f"Order {o} gave its stock back", o, "j.status === 'CANCELLED' && j.commandSummary.PENDING === 0"))] + [
    look("Look: nothing is short after the test", 0),
    req("Put the settings back", "PUT", W + "/settings", "gov", "{{before}}", [st(200)]),
]
folders = [("0 Tokens", tokens), ("1 Access", access), ("2 Settings", setup), ("3 Short order, other warehouse", first), ("4 Rejected, quiet", second),
           ("5 Settled by a person", third), ("6 Proof", proof), ("7 Clean up", clean)]
names = [r["name"] for _, items in folders for r in items]
dupes = sorted({n for n in names if names.count(n) > 1})
if dupes:
    sys.exit("duplicate request names: " + ", ".join(dupes))
OUT = os.path.join(kai.ROOT, "postman", "ai-workers-morgan")
os.makedirs(OUT, exist_ok=True)
coll = {"info": {"name": "ai-workers: Morgan", "description": "Morgan, the AI order desk clerk, end to end with real services and the simulated Claude. Run with tools/api-testing/run-ai-workers-morgan.sh.",
                 "schema": "https://schema.getpostman.com/json/collection/v2.1.0/collection.json"},
        "item": [{"name": n, "item": items} for n, items in folders], "variable": [{"key": "runId", "value": ""}, {"key": "polls", "value": "0"}]}
urls = {"baseUrl": 7122, "invUrl": 7111, "omUrl": 7114, "inboxUrl": 7118, "rtUrl": 7120, "auditUrl": 7102, "aiAuditUrl": 7121}
env = {"name": "ai-workers Morgan local", "values": [{"key": k, "value": f"http://localhost:{p}", "enabled": True} for k, p in urls.items()]
       + [{"key": "tokenUrl", "value": "http://localhost:8080/realms/rollingstone-scm/protocol/openid-connect/token", "enabled": True}]
       + [{"key": t[3], "value": "", "type": "secret", "enabled": True} for t in TOKENS]}
for name, doc in (("ai-workers-morgan.postman_collection.json", coll), ("local.postman_environment.json", env)):
    with open(os.path.join(OUT, name), "w") as f:
        json.dump(doc, f, indent=1)
        f.write("\n")
print(len(names), "requests in", len(folders), "folders")
