#!/usr/bin/env python3
"""Generates postman/ai-workers-quinn/ from this file; the request helpers are those of build-ai-workers-collection.py.

    python3 tools/api-testing/builders/build-ai-workers-quinn-collection.py
    cd tools/api-testing && ./run-ai-workers-quinn.sh

The run goes the whole way with real services and the simulated Claude (no cost), with its own orders at DC-CHI:
  1. two urgent orders and one that can wait: a look finds the warehouse, a second look opens no second case;
  2. Quinn proposes the two urgent ones, a warehouse manager approves, the wave goes to picking, the case closes; the third order still waits;
  3. two more urgent orders: one goes on hold after the proposal; the approval sends the other one and says why the held one stayed;
  4. one more: a person rejects the wave, nothing goes to picking, the warehouse stays quiet;
  5. every step is in audit; the settings are put back. The runner cancels the orders.
A proposal that holds an order this run did not make is never approved: its hash is thrown away, so the approval is refused.
Python standard library only.
"""
import importlib.util, json, os, sys

HERE = os.path.dirname(os.path.abspath(__file__))
sys.argv = sys.argv[:1]
spec = importlib.util.spec_from_file_location("kai", os.path.join(HERE, "build-ai-workers-collection.py"))
kai = importlib.util.module_from_spec(spec)
spec.loader.exec_module(kai)
req, st, err, ok, eq, setv, neg, poll, token, J, ACME, GLOBEX = (getattr(kai, n) for n in "req st err ok eq setv neg poll token J ACME GLOBEX".split())
W, ITEM, DC = "/api/v1/workers/wave-planner", "COLA-330-CAN", "DC-CHI"
HITL, OM, WO, AUDIT, AIA = "{{inboxUrl}}", "{{omUrl}}", "{{whUrl}}", "{{auditUrl}}", "{{aiAuditUrl}}"
PREFIX = "{{orderPrefix}}"          # given by the runner, which cancels everything with this prefix afterwards

TOKENS = [
    ("warehouse supervisor", "sup", "scm-test-aiworkers-acme-supervisor", "aiwAcmeSupervisorSecret", "warehouse-supervisor", ACME, "scm-ai-workers"),
    ("inventory controller", "ctl", "scm-test-aiworkers-acme-controller", "aiwAcmeControllerSecret", "inventory-controller", ACME, "scm-ai-workers"),
    ("AI governance admin", "gov", "scm-test-aiworkers-acme-governor", "aiwAcmeGovernorSecret", "ai-governance-admin", ACME, "scm-ai-workers"),
    ("auditor", "auditor", "scm-test-aiworkers-acme-auditor", "aiwAcmeAuditorSecret", "auditor", ACME, "scm-ai-workers"),
    ("viewer (no ai-workers role)", "viewer", "scm-test-aiworkers-acme-viewer", "aiwAcmeViewerSecret", "tenant-viewer", ACME, "scm-ai-workers"),
    ("GLOBEX tenant admin", "globex", "scm-test-aiworkers-globex-admin", "aiwGlobexAdminSecret", "tenant-admin", GLOBEX, "scm-ai-workers"),
    ("Quinn's service identity in ACME", "svc", "scm-ai-workers-wave-acme", "aiwServiceSecret", "ai-work-dispatcher", ACME, "scm-warehouse-outbound-service"),
    ("Quinn's own identity (AI employee)", "quinn", "scm-agent-acme-wave-planner", "agentWaveSecret", "ai-agent", ACME, "scm-mcp-gateway"),
    ("approval inbox: warehouse manager", "hMgr", "scm-test-hitl-acme-manager", "hitlAcmeManagerSecret", "warehouse-manager", ACME, "scm-approval-inbox"),
    ("approval inbox: buyer", "hBuyer", "scm-test-hitl-acme-buyer", "hitlAcmeBuyerSecret", "procurement-buyer", ACME, "scm-approval-inbox"),
    ("orders: order manager", "oOrders", "scm-test-om-acme-orders", "omOrdersSecret", "order-manager", ACME, "scm-order-management-service"),
    ("warehouse: supervisor", "wSup", "scm-test-wo-acme-supervisor", "woSupervisorSecret", "warehouse-supervisor", ACME, "scm-warehouse-outbound-service"),
    ("audit reader", "tAudit", "scm-test-security-admin", "auditSecurityAdminSecret", None, None, None),
    ("ai-audit auditor", "aAudit", "scm-test-aiaudit-acme-auditor", "aiauditAcmeAuditorSecret", "auditor", ACME, "scm-ai-audit"),
]
tokens = [token(*t, first=(i == 0)) for i, t in enumerate(TOKENS)]
ADVICE = "const a = j.attemptList[0]; const p = a && a.proposals[0];"
SHIP_TO = {"name": "Midwest Grocers DC", "line1": "2400 Channahon Rd", "city": "Joliet", "subdivision": "US-IL", "postalCode": "60436", "countryCode": "US"}


def so(x):
    return PREFIX + "-" + x


def new_order(x, level="EXPRESS"):
    n = so(x)
    return [
        req(f"Order {x} ({level}): one can from {DC}", "POST", "/api/v1/orders", "oOrders", {
            "orderNumber": n, "channelCode": "WEB", "customerAccountNumber": "MW-100045", "legalEntityCode": "ACME-US", "currencyCode": "USD", "shipTo": SHIP_TO,
            "deliveryGroups": [{"groupNumber": 1, "shipFromFacilityCode": DC, "serviceLevel": level}],
            "lines": [{"lineNumber": 1, "itemCode": ITEM, "quantity": 1, "uomCode": "EA", "unitPrice": 0.60}]},
            [st(201)], base=OM, headers={"Idempotency-Key": "quinn-" + x + "-" + PREFIX}),
        req(f"Order {x} is placed", "POST", f"/api/v1/orders/{n}/place", "oOrders", None, [st(200)], base=OM),
        poll(f"Order {x} has its stock", "GET", "/api/v1/orders/" + n, "oOrders", "pm.response.code === 200 && j.status === 'ALLOCATED'", base=OM, tries=30),
        req(f"Order {x} goes to the warehouse", "POST", f"/api/v1/orders/{n}/release", "oOrders", {}, [st(200)], base=OM),
        poll(f"Order {x} waits at the warehouse", "GET", f"/api/v1/waves/candidates?facility={DC}", "wSup",
             f"pm.response.code === 200 && j.orders.some(o => o.orderNumber === pm.variables.replaceIn('{n}'))",
             [setv("ob" + x, f"j.orders.find(o => o.orderNumber === pm.variables.replaceIn('{n}')).outboundNumber")], base=WO, tries=30)]


def outbound(name, x, status, tests=()):
    return poll(name, "GET", "/api/v1/outbound-orders/{{ob" + x + "}}", "wSup", f"pm.response.code === 200 && j.status === '{status}'", tests, base=WO, tries=20)


def look(name, expect):
    return req(name, "POST", W + "/look", "sup", None, [st(200), J, eq("j.opened.length", expect)] + ([setv("case", "j.opened[0]")] if expect else []))


def case(name, until, tests=(), who="sup"):
    return poll(name, "GET", W + "/cases/{{case}}", who, "pm.response.code === 200 && " + until, tests, tries=60)


def advice(name, count, *more):
    return case(name, "j.status === 'WAITING_DECISION'", [ADVICE, eq("p.type", "RELEASE_WAVE"), ok(f"p.summary.startsWith('Release {count} order') && p.summary.includes('{DC}')", "how many and where"),
                ok("a.evidence.some(e => e.tool === 'list_waiting_orders' && !e.isError)", "Quinn looked at the orders"), setv("approval", "p.approvalId"), setv("runRef", "a.runId"), *more])


def request(name, *orders):
    """The request, and the guard: the hash an approval needs is kept only when the wave holds exactly this run's orders."""
    mine = "[" + ", ".join(f"pm.collectionVariables.get('ob{x}')" for x in orders) + "].sort()"
    return poll(name, "GET", "/api/v1/requests/{{approval}}", "hMgr", "pm.response.code === 200 && j.status === 'PENDING'",
                [f"const mine = {mine}; const asked = j.payload.orders.map(o => o.order).sort();", 'pm.test("the wave holds exactly the orders of this run", () => pm.expect(asked).to.eql(mine));',
                 setv("hash", 'JSON.stringify(asked) === JSON.stringify(mine) ? j.actionHash : "not-ours"')], base=HITL)


def decide(name, who, decision, tests, text="API test of Quinn", code=200):
    return req(name, "POST", "/api/v1/requests/{{approval}}/" + decision, who, {"actionHash": "{{hash}}", "justification": text}, [st(code), J] + tests, base=HITL)


access = [
    neg("no token", "GET", W + "/cases", None, 401, "UNAUTHENTICATED"),
    neg("an inventory controller does not see Quinn's cases", "GET", W + "/cases", "ctl", 403, "FORBIDDEN"),
    neg("a warehouse supervisor does not see Riley's cases", "GET", "/api/v1/workers/buyer/cases", "sup", 403, "FORBIDDEN"),
    neg("a viewer has no role here", "GET", W + "/cases", "viewer", 403, "FORBIDDEN"),
    neg("Quinn has no reorder levels", "GET", W + "/levels", "gov", 404, "NO_LEVELS"),
    req("NEG an auditor does not make Quinn look", "POST", W + "/look", "auditor", None, [st(403), err("FORBIDDEN")]),
    req("NEG a warehouse supervisor does not change the settings", "PUT", W + "/settings", "sup", {"minUnits": 1}, [st(403), err("FORBIDDEN")]),
    req("Quinn's service identity sees the waiting orders", "GET", "/api/v1/waves/waiting", "svc", None, [st(200)], base=WO),
    req("Quinn's service identity cannot release a wave", "POST", "/api/v1/waves/release", "svc", {"facilityCode": DC, "maxOrders": 1}, [st(403)], base=WO, headers={"Idempotency-Key": "quinn-no-" + PREFIX}),
    req("Quinn's own token is no use in the warehouse", "GET", "/api/v1/waves/waiting", "quinn", None, [st(401)], base=WO),
    req("Quinn's own token is no use in the approval inbox", "GET", "/api/v1/requests", "quinn", None, [st(401)], base=HITL),
]
setup = [
    req("The settings now (put back at the end)", "GET", "/api/v1/workers", "gov", None, [st(200), J, "const r = j.workers.find(w => w.worker === 'wave-planner');",
        setv("before", "JSON.stringify({automatic: r.automatic, minUnits: r.minUnits, dailyTaskLimit: r.dailyTaskLimit})")]),
    req("By hand only, during this run", "PUT", W + "/settings", "gov", {"automatic": False, "minUnits": 1, "dailyTaskLimit": 100}, [st(200)]),
]
first = new_order("A") + new_order("B") + new_order("C", "STANDARD") + [
    look("Look: one warehouse with waiting orders", 1), look("Look again: no second case", 0),
    neg("GLOBEX does not see the case", "GET", W + "/cases/{{case}}", "globex", 404, "CASE_NOT_FOUND"),
    advice("Quinn advises the two urgent orders", 2, ok(f"j.title.startsWith('{DC}: ')", "the warehouse in the title"), setv("firstCase", "j.caseId")),
    outbound("Nothing goes to picking before a person decides", "A", "RECEIVED"),
    request("The request in the approval inbox", "A", "B"),
    decide("NEG a buyer decides nothing about waves", "hBuyer", "approve", [], code=403),
    decide("A warehouse manager approves", "hMgr", "approve", [eq("j.status", "EXECUTED"), ok("/^wave WV-\\S+ \\(RELEASED\\): 2 of 2 orders/.test(j.resultRef)", "the wave and how many went"), setv("wave", "j.resultRef.split(' ')[1]")]),
    req("The wave in the warehouse", "GET", "/api/v1/waves/{{wave}}", "wSup", None, [st(200), J, eq("j.status", "RELEASED"), eq("j.orderCounts.RELEASED", 2)], base=WO),
    outbound("Order A is with the pickers", "A", "RELEASED"), outbound("Order B is with the pickers", "B", "RELEASED"), outbound("Order C still waits", "C", "RECEIVED"),
    case("Closed: wave released", "j.status === 'CLOSED'", [eq("j.result.code", "WAVE_RELEASED"), ok("j.result.text.includes('2 orders went to picking')", "what happened")]),
    look("Look: quiet, the rest was left on purpose", 0),
]
second = new_order("D") + new_order("E") + [
    look("Look: new orders make it a case again", 1), advice("Quinn advises the two new ones", 2), request("The second request", "D", "E"),
    req("Order E goes on hold before the decision", "POST", "/api/v1/outbound-orders/{{obE}}/holds", "wSup", {"holdType": "QUALITY", "reasonCode": "CHECK"}, [st(200)], base=WO),
    decide("The manager approves", "hMgr", "approve", [eq("j.status", "EXECUTED"), ok("j.resultRef.includes('1 of 2 orders') && j.resultRef.includes('1 refused')", "one went, one refused"), setv("wave", "j.resultRef.split(' ')[1]")]),
    req("The wave says why E stayed", "GET", "/api/v1/waves/{{wave}}", "wSup", None, [st(200), J, "const e = j.orders.find(o => o.outboundNumber === pm.collectionVariables.get('obE'));",
        ok("e.status === 'REFUSED' && /hold/i.test(e.refusal)", "refused because of its hold")], base=WO),
    outbound("Order D is with the pickers", "D", "RELEASED"), outbound("Order E still waits", "E", "RECEIVED"),
    case("Closed, and it says one could not go", "j.status === 'CLOSED'", [eq("j.result.code", "WAVE_RELEASED"), ok("j.result.text.includes('1 order could not go')", "one stayed")]),
]
third = new_order("F") + [
    look("Look: the last order", 1), advice("Quinn advises once more", 1), request("The third request", "F"),
    decide("The manager rejects it", "hMgr", "reject", [eq("j.status", "REJECTED")], "The pickers have enough today"),
    case("Closed: rejected, with the reason", "j.status === 'CLOSED'", [eq("j.result.code", "ADVICE_REJECTED"), ok("j.result.text.includes('enough today')", "the reason")]),
    outbound("Order F still waits", "F", "RECEIVED"), look("The warehouse stays quiet", 0),
]
proof = [
    poll("audit-service has every step of the first case", "GET", "/api/v1/audit-events?sourceService=ai-workers&tenantId=" + ACME + "&size=100", "tAudit",
         "['AiCaseOpened','AiCaseGivenToEmployee','AiCaseClosed'].every(t => (j.content || []).some(e => e.eventType === t && e.resourceId === pm.collectionVariables.get('firstCase')))", base=AUDIT),
    poll("ai-audit has Quinn's run", "GET", "/api/v1/traces/{{runRef}}", "aAudit", "pm.response.code === 200 && j.status === 'COMPLETED'", base=AIA),
    req("Put the settings back", "PUT", W + "/settings", "gov", "{{before}}", [st(200)]),
]
folders = [("0 Tokens", tokens), ("1 Access", access), ("2 Settings", setup), ("3 Two urgent orders, one wave", first), ("4 One goes on hold meanwhile", second),
           ("5 Rejected, quiet", third), ("6 Proof, settings back", proof)]
names = [r["name"] for _, items in folders for r in items]
dupes = sorted({n for n in names if names.count(n) > 1})
if dupes:
    sys.exit("duplicate request names: " + ", ".join(dupes))
OUT = os.path.join(kai.ROOT, "postman", "ai-workers-quinn")
os.makedirs(OUT, exist_ok=True)
coll = {"info": {"name": "ai-workers: Quinn", "description": "Quinn, the AI wave planner, end to end with real services and the simulated Claude. Run with tools/api-testing/run-ai-workers-quinn.sh.",
                 "schema": "https://schema.getpostman.com/json/collection/v2.1.0/collection.json"},
        "item": [{"name": n, "item": items} for n, items in folders], "variable": [{"key": "runId", "value": ""}, {"key": "polls", "value": "0"}]}
urls = {"baseUrl": 7122, "omUrl": 7114, "whUrl": 7115, "inboxUrl": 7118, "auditUrl": 7102, "aiAuditUrl": 7121}
env = {"name": "ai-workers Quinn local", "values": [{"key": k, "value": f"http://localhost:{p}", "enabled": True} for k, p in urls.items()]
       + [{"key": "tokenUrl", "value": "http://localhost:8080/realms/rollingstone-scm/protocol/openid-connect/token", "enabled": True}, {"key": "orderPrefix", "value": "", "enabled": True}]
       + [{"key": t[3], "value": "", "type": "secret", "enabled": True} for t in TOKENS]}
for name, doc in (("ai-workers-quinn.postman_collection.json", coll), ("local.postman_environment.json", env)):
    with open(os.path.join(OUT, name), "w") as f:
        json.dump(doc, f, indent=1)
        f.write("\n")
print(len(names), "requests in", len(folders), "folders")
