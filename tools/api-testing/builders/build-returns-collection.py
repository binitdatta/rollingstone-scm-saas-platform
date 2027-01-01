#!/usr/bin/env python3
"""Generates postman/returns/ (collection and local environment): customer returns in order-management, from request to refund.

    python3 tools/api-testing/builders/build-returns-collection.py
    cd tools/api-testing && ./run-returns.sh

The collection needs an order that shipped: run-returns.sh ships one and passes it as `orderNumber` (line 1: 4, line 2: 60 CLOTH-MICROFIBER-3PK).
In Postman itself, set orderNumber to such an order. Everything at once, races and failures: test-returns.py, test-returns-failures.py.
Python standard library only.
"""
import json, os
HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.abspath(os.path.join(HERE, "..", "..", ".."))
OUT = os.path.join(ROOT, "postman", "returns")
OM = os.path.join(ROOT, "postman", "order-management-service")
os.makedirs(OUT, exist_ok=True)
SRC = json.load(open(os.path.join(OM, "order-management-service.postman_collection.json"), encoding="utf-8"))
ENVIRONMENT = json.load(open(os.path.join(OM, "local.postman_environment.json"), encoding="utf-8"))
used, items = set(), []


def req(folder, name, method, path, tok, tests, body=None, key=None):
    used.add(tok)
    h = ([{"key": "Idempotency-Key", "value": key}] if key else []) + ([{"key": "Content-Type", "value": "application/json"}] if body is not None else [])
    r = {"method": method, "header": h, "url": "{{baseUrl}}/api/v1" + path,
         "auth": {"type": "bearer", "bearer": [{"key": "token", "value": "{{" + tok + "}}", "type": "string"}]}}
    if body is not None:
        r["body"] = {"mode": "raw", "raw": body if isinstance(body, str) else json.dumps(body, indent=2), "options": {"raw": {"language": "json"}}}
    f = next((x for x in items if x["name"] == folder), None)
    if not f:
        f = {"name": folder, "item": []}
        items.append(f)
    f["item"].append({"name": name, "request": r, "event": [{"listen": "test", "script": {"type": "text/javascript", "exec": tests.strip().split("\n")}}]})


def ok(code, *tests):
    return f'pm.test("HTTP {code}", () => pm.response.to.have.status({code}));\nconst j = pm.response.json();\n' + "\n".join(tests)


def eq(what, expr, value):
    return f"pm.test({json.dumps(what)}, () => pm.expect({expr}).to.eql({json.dumps(value)}));"


def bad(code, err=None):
    if err:
        return ok(code, eq("errorCode " + err, "j.errorCode", err))
    return f'pm.test("HTTP {code}", () => pm.response.to.have.status({code}));'


def keep(name, expr):
    return f'pm.collectionVariables.set("{name}", {expr});'


def line(n, q, reason):
    return {"orderLineNumber": n, "quantity": q, "reasonCode": reason}


def ask(*lines, **more):
    return {"orderNumber": "{{orderNumber}}", "lines": list(lines), **more}


def arrived(q, location="WH-CHI-QA-QA-01"):
    return {"lines": [{"lineNumber": 1, "quantity": q, "locationCode": location}]}


def grade(arrival, q, g, disposition, **more):
    return '{"receiptLineId": {{' + arrival + "}}, " + json.dumps({"quantity": q, "grade": g, "disposition": disposition, **more})[1:]


A = "1 Setup: return policies"
req(A, "Return policies", "GET", "/return-policies", "tViewer", ok(200, 'pm.test("STANDARD and B2B", () => pm.expect(j.content.map(p => p.code)).to.include.members(["STANDARD", "B2B"]));'))
req(A, "NEG a viewer cannot add a policy", "POST", "/return-policies", "tViewer", bad(403),
    {"code": "RP{{runId}}", "name": "x", "returnDays": 10, "autoApproveLimit": 1, "limitCurrency": "USD", "restockingFeePct": 0})
B = "2 Request"
req(B, "What can come back of the order", "GET", "/orders/{{orderNumber}}/returnable", "tViewer",
    ok(200, eq("4 and 60", "j.lines.map(l => l.returnable)", [4, 60]), eq("policy, and the customer's own terms", "[j.policy.code, j.policy.customerPolicyCode]", ["STANDARD", "STANDARD_30"])))
req(B, "NEG more than shipped", "POST", "/returns", "tAgent", bad(422, "MORE_THAN_RETURNABLE"), ask(line(1, 5, "DAMAGED")), "rt-n1-{{runId}}")
req(B, "NEG unknown reason", "POST", "/returns", "tAgent", bad(422, "UNKNOWN_RETURN_REASON"), ask(line(1, 1, "BORED")), "rt-n2-{{runId}}")
req(B, "NEG no Idempotency-Key", "POST", "/returns", "tAgent", 'pm.test("HTTP 400 or 428", () => pm.expect(pm.response.code).to.be.oneOf([400, 428]));', ask(line(1, 1, "DAMAGED")))
req(B, "NEG a viewer", "POST", "/returns", "tViewer", bad(403), ask(line(1, 1, "DAMAGED")), "rt-n3-{{runId}}")
req(B, "NEG GLOBEX cannot return ACME's order", "POST", "/returns", "tGlobex", bad(404), ask(line(1, 1, "DAMAGED")), "rt-n4-{{runId}}")
FIRST = ask(line(1, 4, "DAMAGED"), trackingNumber="1Z{{runId}}")
req(B, "Customer service requests: authorized by the policy", "POST", "/returns", "tAgent", ok(201, eq("AUTHORIZED", "j.status", "AUTHORIZED"), keep("rma", "j.rmaNumber")), FIRST, "rt-1-{{runId}}")
req(B, "Same request again: the same return", "POST", "/returns", "tAgent", ok(200, 'pm.test("same number", () => pm.expect(j.rmaNumber).to.eql(pm.collectionVariables.get("rma")));'), FIRST, "rt-1-{{runId}}")
req(B, "Above the limit: REQUESTED", "POST", "/returns", "tOrders",
    ok(201, eq("waits for a decision", "[j.status, j.lines[0].eligibilityReason]", ["REQUESTED", "ABOVE_LIMIT"]), keep("rma2", "j.rmaNumber")), ask(line(2, 60, "REFUSED")), "rt-2-{{runId}}")
req(B, "NEG the requester approves it", "POST", "/returns/{{rma2}}/approve", "tOrders", bad(403, "FOUR_EYES"), {})
req(B, "Another order manager rejects it", "POST", "/returns/{{rma2}}/reject", "tOrders2", ok(200, eq("REJECTED", "j.status", "REJECTED")), {"comment": "sold as final"})
req(B, "Asked for again by customer service", "POST", "/returns", "tAgent", ok(201, eq("REQUESTED", "j.status", "REQUESTED"), keep("rma3", "j.rmaNumber")), ask(line(2, 60, "REFUSED")), "rt-3-{{runId}}")
req(B, "Order manager approves it", "POST", "/returns/{{rma3}}/approve", "tOrders", ok(200, eq("AUTHORIZED", "j.status", "AUTHORIZED")), {"comment": "good customer"})
req(B, "Customer service saves the tracking number", "POST", "/returns/{{rma3}}/transport", "tAgent", ok(200, eq("saved", "j.transport.trackingNumber", "1Z999")), {"carrierCode": "UPS", "trackingNumber": "1Z999"})
req(B, "NEG GLOBEX cannot read it", "GET", "/returns/{{rma3}}", "tGlobex", bad(404))
C = "3 Arrival"
req(C, "NEG customer service receives", "POST", "/returns/{{rma}}/receipts", "tAgent", bad(403, "RETURN_RECEIVE_ROLE_REQUIRED"), arrived(4), "rt-n5-{{runId}}")
req(C, "NEG more than authorized", "POST", "/returns/{{rma}}/receipts", "tAssoc", bad(422, "MORE_THAN_AUTHORIZED"), arrived(5), "rt-n6-{{runId}}")
req(C, "The dock records a wrong location: inventory refuses", "POST", "/returns/{{rma}}/receipts", "tAssoc",
    ok(201, eq("the failure is shown", "j.failed", True), keep("arr", "j.receipts[0].lines[0].receiptLineId")), arrived(4, "NO-SUCH-PLACE"), "rt-4-{{runId}}")
req(C, "Corrected: in stock, status RETURNED", "POST", "/returns/{{rma}}/arrivals/{{arr}}/correct", "tAssoc",
    ok(200, eq("IN_STOCK", "[j.status, j.failed, j.receipts[0].lines[0].status]", ["RECEIVED", False, "IN_STOCK"])), {"locationCode": "WH-CHI-QA-QA-01"})
req(C, "The other return arrives in part", "POST", "/returns/{{rma3}}/receipts", "tAssoc",
    ok(201, eq("RECEIVING", "j.status", "RECEIVING"), keep("arr3", "j.receipts[0].lines[0].receiptLineId")), arrived(20), "rt-5-{{runId}}")
req(C, "NEG the dock closes it short", "POST", "/returns/{{rma3}}/finish", "tAssoc", bad(403, "RETURN_APPROVE_ROLE_REQUIRED"), {"comment": "x"})
req(C, "Order manager: nothing more is coming", "POST", "/returns/{{rma3}}/finish", "tOrders", ok(200, eq("RECEIVED", "j.status", "RECEIVED")), {"comment": "customer keeps 40"})
D = "4 Grading"
G, G3 = "/returns/{{rma}}/grades", "/returns/{{rma3}}/grades"
req(D, "NEG an associate grades", "POST", G, "tAssoc", bad(403, "RETURN_GRADE_ROLE_REQUIRED"), grade("arr", 1, "A", "RESTOCK"), "rt-n7-{{runId}}")
req(D, "NEG damaged goods back on sale", "POST", G, "tAdmin", bad(422, "GRADE_NOT_SELLABLE"), grade("arr", 1, "C", "RESTOCK"), "rt-n8-{{runId}}")
req(D, "NEG scrap without a method", "POST", G, "tAdmin", bad(422, "DISPOSAL_METHOD_REQUIRED"), grade("arr", 1, "D", "SCRAP"), "rt-n9-{{runId}}")
req(D, "3 fit for sale", "POST", G, "tAdmin", ok(201, eq("no refund yet", "j.refunds.length", 0)), grade("arr", 3, "A", "RESTOCK"), "rt-6-{{runId}}")
req(D, "1 scrapped: the refund is worked out", "POST", G, "tAdmin",
    ok(201, eq("50 USD proposed", "[j.refunds[0].status, j.refunds[0].calculated]", ["PROPOSED", 50]), keep("rf", "j.refunds[0].refundNumber")), grade("arr", 1, "D", "SCRAP", disposalMethod="RECYCLE"), "rt-7-{{runId}}")
req(D, "20 of the other return fit for sale", "POST", G3, "tAdmin", ok(201, keep("rf3", "j.refunds[0].refundNumber")), grade("arr3", 20, "B", "RESTOCK"), "rt-8-{{runId}}")
E = "5 Refund"
req(E, "NEG customer service pays", "POST", "/refunds/{{rf}}/approve", "tAgent", bad(403, "REFUND_APPROVE_ROLE_REQUIRED"), {})
req(E, "NEG more than worked out", "POST", "/refunds/{{rf}}/approve", "tFinance", bad(422, "REFUND_TOO_HIGH"), {"amount": 50.01})
req(E, "Finance pays: the return closes", "POST", "/refunds/{{rf}}/approve", "tFinance",
    ok(200, eq("CLOSED, 50 refunded", "[j.status, j.refunded]", ["CLOSED", 50]), 'pm.test("payment reference", () => pm.expect(j.refunds[0].paymentReference).to.match(/^SIM-/));'), {})
req(E, "NEG paid twice", "POST", "/refunds/{{rf}}/approve", "tFinance", bad(409, "REFUND_DECIDED"), {})
req(E, "Order manager rejects the other refund", "POST", "/refunds/{{rf3}}/reject", "tOrders", ok(200, eq("CLOSED, nothing refunded", "[j.status, j.refunded]", ["CLOSED", 0])), {"comment": "credited by phone"})
req(E, "The order knows what came back", "GET", "/orders/{{orderNumber}}/returnable", "tViewer", ok(200, eq("0 and 40 left", "j.lines.map(l => l.returnable)", [0, 40])))
F = "6 Lists"
req(F, "Returns of this order", "GET", "/returns?q={{orderNumber}}", "tViewer", ok(200, eq("three", "j.totalElements", 3)))
req(F, "Closed returns", "GET", "/returns?status=CLOSED", "tViewer", ok(200, 'pm.test("only closed", () => pm.expect(j.content.every(r => r.status === "CLOSED")).to.be.true);'))
req(F, "NEG unknown status", "GET", "/returns?status=LOST", "tViewer", bad(400))
req(F, "NEG unknown return", "GET", "/returns/RMA-NONE", "tViewer", bad(404))

tokens = [i for i in SRC["item"][0]["item"] if any(f"'{t}'" in "".join(e for v in i["event"] for e in v["script"]["exec"]) or f'"{t}"' in "".join(e for v in i["event"] for e in v["script"]["exec"]) for t in used)]
missing = {t for t in used if t not in json.dumps(tokens)}
assert not missing, missing
SRC["item"] = [{"name": "0 Tokens", "item": tokens}] + items
SRC["info"] = {**SRC["info"], "name": "returns (order-management)", "description": __doc__}
SRC["info"].pop("_postman_id", None)
ENVIRONMENT["name"] = "returns - local"
ENVIRONMENT["values"] = [v for v in ENVIRONMENT["values"] if v["key"] != "orderNumber"] + [{"key": "orderNumber", "value": "", "enabled": True}]
for name, doc in (("returns.postman_collection.json", SRC), ("local.postman_environment.json", ENVIRONMENT)):
    with open(os.path.join(OUT, name), "w", encoding="utf-8") as f:
        json.dump(doc, f, indent=2, ensure_ascii=False)
        f.write("\n")
print(sum(len(f["item"]) for f in SRC["item"]), "requests")
