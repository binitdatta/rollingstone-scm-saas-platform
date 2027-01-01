#!/usr/bin/env python3
"""Generates postman/transportation/ (collection and local environment): truck loads in shipping-service, from the plan to the paid invoice.

    python3 tools/api-testing/builders/build-transportation-collection.py
    cd tools/api-testing && ./run-transportation.sh

The collection needs two weighed shipments to Columbus that wait at the dock: run-transportation.sh makes them and passes their numbers (`first`,
`second`) and packages (`box1`, `box2`). Races, two stops and failures: test-transport.py, test-transport-failures.py. That nobody decides
about an invoice they entered or a deal they made is tested with a finance analyst in Chrome: chrome-transport.py.
Python standard library only.
"""
import json, os
HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.abspath(os.path.join(HERE, "..", "..", ".."))
OUT = os.path.join(ROOT, "postman", "transportation")
SHIP = os.path.join(ROOT, "postman", "shipping-service")
os.makedirs(OUT, exist_ok=True)
SRC = json.load(open(os.path.join(SHIP, "shipping-service.postman_collection.json"), encoding="utf-8"))
ENVIRONMENT = json.load(open(os.path.join(SHIP, "local.postman_environment.json"), encoding="utf-8"))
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


GLF = {"carrierCode": "GLF", "serviceCode": "LTL-STD"}
TODAY = 'pm.collectionVariables.set("today", new Date().toLocaleDateString("en-CA"));'


def plan(*numbers, **more):
    return {"shipmentNumbers": list(numbers), "pickupDate": "{{today}}", **more}


def counted(number, received=1, damaged=0, refused=0):
    return {"deliveredOn": "{{today}}", "receivedBy": "J. Miller", "shipments": [{"shipmentNumber": number, "received": received, "damaged": damaged, "refused": refused}]}


def invoice(number, amount, currency="USD"):
    return {"invoiceNumber": number, "amount": amount, "currencyCode": currency}


L, M = "/loads/{{load}}", "/loads/{{load2}}"
A = "1 Plan"
req(A, "Shipments that wait for transport", "GET", "/transport/waiting?size=100", "tViewer",
    ok(200, TODAY, 'pm.test("both are among them", () => pm.expect(j.content.map(s => s.shipmentNumber)).to.include.members([pm.environment.get("first"), pm.environment.get("second")]));'))
req(A, "NEG a viewer plans", "POST", "/loads", "tViewer", bad(403), plan("{{first}}"), "tr-n1-{{runId}}")
req(A, "NEG a dock associate plans", "POST", "/loads", "tAssoc", bad(403), plan("{{first}}"), "tr-n2-{{runId}}")
req(A, "NEG no Idempotency-Key", "POST", "/loads", "tMgr", 'pm.test("HTTP 400 or 428", () => pm.expect(pm.response.code).to.be.oneOf([400, 428]));', plan("{{first}}"))
req(A, "NEG a pick-up day long ago", "POST", "/loads", "tMgr", bad(422, "PICKUP_IN_THE_PAST"), {**plan("{{first}}"), "pickupDate": "2020-01-01"}, "tr-n3-{{runId}}")
req(A, "NEG no shipments", "POST", "/loads", "tMgr", bad(400), plan(), "tr-n4-{{runId}}")
req(A, "NEG GLOBEX takes ACME's shipment", "POST", "/loads", "tGlobex", bad(404), plan("{{first}}"), "tr-n5-{{runId}}")
BOTH = plan("{{first}}", "{{second}}")
req(A, "One load of two shipments", "POST", "/loads", "tMgr", ok(201, eq("PLANNED, one stop, 900 kg", "[j.status, j.stops.length, j.weightKg]", ["PLANNED", 1, 900]), keep("load", "j.loadNumber")), BOTH, "tr-1-{{runId}}")
req(A, "Same request again: the same load", "POST", "/loads", "tMgr", ok(200, 'pm.test("same number", () => pm.expect(j.loadNumber).to.eql(pm.collectionVariables.get("load")));'), BOTH, "tr-1-{{runId}}")
req(A, "NEG a shipment on two loads", "POST", "/loads", "tMgr", bad(409, "ON_A_LOAD"), plan("{{first}}"), "tr-n6-{{runId}}")
req(A, "NEG the parcel step 'book' on it", "POST", "/shipments/{{first}}/book", "tAssoc", bad(409, "ON_A_LOAD"), None, "tr-n7-{{runId}}")
req(A, "Two pallets", "PUT", L + "/pickup", "tMgr", ok(200, eq("2", "j.pallets", 2)), {"pickupDate": "{{today}}", "pallets": 2})
B = "2 Price and offer"
req(B, "Prices of the contracts", "GET", L + "/quotes", "tViewer", ok(200, 'pm.test("GLF LTL-STD 279.00, no parcel services", () => { pm.expect(j.find(o => o.carrierCode === "GLF" && o.serviceCode === "LTL-STD").total).to.eql(279); pm.expect(j.every(o => o.mode !== "PARCEL")).to.be.true; });'))
req(B, "NEG a suspended carrier", "POST", L + "/tenders", "tMgr", bad(422, "CARRIER_NOT_ELIGIBLE"), {"carrierCode": "HWY", "serviceCode": "FTL-DRY"})
req(B, "NEG a carrier without a contract here", "POST", L + "/tenders", "tMgr", bad(422, "CARRIER_NOT_OFFERED"), {"carrierCode": "NOBODY", "serviceCode": "X"})
req(B, "Offer it to GLF", "POST", L + "/tenders", "tMgr", ok(200, eq("TENDERED at 279", "[j.status, j.tenders[0].price]", ["TENDERED", 279])), GLF)
req(B, "NEG declined without a reason", "POST", L + "/tenders/1/answer", "tMgr", bad(422, "REASON_REQUIRED"), {"accepted": False})
req(B, "GLF declines", "POST", L + "/tenders/1/answer", "tMgr", ok(200, eq("PLANNED again", "j.status", "PLANNED")), {"accepted": False, "reason": "no truck free"})
req(B, "Offer it again", "POST", L + "/tenders", "tMgr", ok(200, eq("second offer", "j.tenders.length", 2)), GLF)
req(B, "Take the offer back", "POST", L + "/tenders/2/withdraw", "tMgr", ok(200, eq("WITHDRAWN", "j.tenders[1].status", "WITHDRAWN")), {"comment": "wrong day"})
req(B, "Offer it a third time", "POST", L + "/tenders", "tMgr", ok(200), GLF)
req(B, "NEG accepted without a reference", "POST", L + "/tenders/3/answer", "tMgr", bad(422, "CARRIER_REFERENCE_REQUIRED"), {"accepted": True})
req(B, "GLF accepts", "POST", L + "/tenders/3/answer", "tMgr", ok(200, eq("BOOKED with GLF", "[j.status, j.carrierCode, j.agreedCost]", ["BOOKED", "GLF", 279])), {"accepted": True, "carrierReference": "PRO-{{runId}}"})
req(B, "The shipment shows the carrier and the load", "GET", "/shipments/{{first}}", "tViewer",
    ok(200, eq("BOOKED, FREIGHT, GLF", "[j.status, j.mode, j.carrierCode]", ["BOOKED", "FREIGHT", "GLF"]), 'pm.test("load", () => pm.expect(j.loadNumber).to.eql(pm.collectionVariables.get("load")));'))
C = "3 Dock"
req(C, "The second shipment stays behind", "POST", L + "/shipments/{{second}}/remove", "tMgr", ok(200, eq("one left, 450 kg", "[j.shipmentCount, j.weightKg]", [1, 450])), {"comment": "no room"})
req(C, "NEG the last one cannot", "POST", L + "/shipments/{{first}}/remove", "tMgr", bad(409, "LAST_SHIPMENT"), {"comment": "x"})
req(C, "NEG a package of something else", "POST", L + "/packages", "tAssoc", bad(422, "NOT_ON_THIS_LOAD"), {"packageCode": "{{box2}}"})
req(C, "NEG leaving with an empty truck", "POST", L + "/depart", "tSup", bad(409, "PACKAGES_NOT_LOADED"), {"trailerNumber": "TR-1", "sealNumber": "SL-1"})
req(C, "Scan the package onto the truck", "POST", L + "/packages", "tAssoc", ok(200, eq("LOADING, 1 of 1", "[j.status, j.loadedCount, j.packageCount]", ["LOADING", 1, 1])), {"packageCode": "{{box1}}"})
req(C, "NEG an associate lets it leave", "POST", L + "/depart", "tAssoc", bad(403), {"trailerNumber": "TR-1", "sealNumber": "SL-1"})
req(C, "The truck leaves", "POST", L + "/depart", "tSup", ok(200, eq("IN_TRANSIT", "j.status", "IN_TRANSIT")), {"trailerNumber": "TR-1", "sealNumber": "SL-1"})
req(C, "The shipment is SHIPPED", "GET", "/shipments/{{first}}", "tViewer", ok(200, eq("SHIPPED", "j.status", "SHIPPED")))
req(C, "NEG cancelled on the road", "POST", L + "/cancel", "tMgr", bad(409, "INVALID_TRANSITION"), {"comment": "x"})
D = "4 On the road, delivered"
req(D, "Progress", "POST", L + "/tracking", "tSup", ok(200, eq("place", "j.tracking[0].place", "Indianapolis")), {"eventType": "PROGRESS", "place": "Indianapolis"})
req(D, "NEG a delay without a new day", "POST", L + "/tracking", "tSup", bad(422, "NEW_DATE_REQUIRED"), {"eventType": "DELAYED"})
req(D, "NEG more received than sent", "POST", L + "/stops/1/delivery", "tSup", bad(422, "COUNT_DOES_NOT_FIT"), counted("{{first}}", 2))
req(D, "Signed, the package damaged", "POST", L + "/stops/1/delivery", "tSup",
    ok(200, eq("DELIVERED, one problem", "[j.status, j.problems.length, j.problems[0].type]", ["DELIVERED", 1, "DAMAGED"]), keep("problem", "j.problems[0].id")), counted("{{first}}", 1, 1))
req(D, "Loads with delivery problems", "GET", "/loads?work=PROBLEMS&size=100", "tViewer", ok(200, 'pm.test("this one is among them", () => pm.expect(j.content.map(l => l.loadNumber)).to.include(pm.collectionVariables.get("load")));'))
req(D, "The problem is settled", "POST", L + "/problems/{{problem}}/settle", "tSup", ok(200, eq("RESOLVED", "j.problems[0].status", "RESOLVED")), {"comment": "claim sent to GLF"})
E = "5 Invoice"
req(E, "NEG another currency", "POST", L + "/invoices", "tMgr", bad(422, "WRONG_CURRENCY"), invoice("I-{{runId}}", 279, "EUR"))
req(E, "Above the agreed price", "POST", L + "/invoices", "tMgr", ok(200, eq("to decide, 21 more", "[j.invoices[0].status, j.invoices[0].difference]", ["TO_DECIDE", 21])), invoice("I-{{runId}}", 300))
req(E, "NEG the manager decides", "POST", L + "/invoices/I-{{runId}}/approve", "tMgr", bad(403), {"comment": "x"})
req(E, "Disputed", "POST", L + "/invoices/I-{{runId}}/dispute", "tAdmin", ok(200, eq("DISPUTED", "j.invoices[0].status", "DISPUTED")), {"comment": "not agreed"})
req(E, "NEG the same invoice number again", "POST", L + "/invoices", "tMgr", bad(409, "INVOICE_USED"), invoice("I-{{runId}}", 279))
req(E, "The corrected invoice fits: approved by itself, load closed", "POST", L + "/invoices", "tMgr", ok(200, eq("APPROVED, CLOSED", "[j.invoices[1].status, j.status]", ["APPROVED", "CLOSED"])), invoice("I-{{runId}}-C", 279))
F = "6 Cancel, plan again"
req(F, "A load of the shipment left behind", "POST", "/loads", "tMgr", ok(201, keep("load2", "j.loadNumber")), plan("{{second}}"), "tr-2-{{runId}}")
req(F, "NEG cancelled without a reason", "POST", M + "/cancel", "tMgr", bad(422, "COMMENT_REQUIRED"), {})
req(F, "Cancelled", "POST", M + "/cancel", "tMgr", ok(200, eq("CANCELLED", "j.status", "CANCELLED")), {"comment": "customer waits"})
req(F, "The shipment waits again", "GET", "/shipments/{{second}}", "tViewer", ok(200, eq("OPEN, PARCEL", "[j.status, j.mode, j.loadNumber]", ["OPEN", "PARCEL", None])))
req(F, "Another load", "POST", "/loads", "tMgr", ok(201, keep("load2", "j.loadNumber")), plan("{{second}}"), "tr-3-{{runId}}")
req(F, "Offer", "POST", M + "/tenders", "tMgr", ok(200), GLF)
req(F, "Accepted", "POST", M + "/tenders/1/answer", "tMgr", ok(200, keep("cost2", "j.agreedCost")), {"accepted": True, "carrierReference": "PRO2-{{runId}}"})
req(F, "Loaded", "POST", M + "/packages", "tAssoc", ok(200), {"packageCode": "{{box2}}"})
req(F, "Left", "POST", M + "/depart", "tSup", ok(200), {"trailerNumber": "TR-2", "sealNumber": "SL-2"})
req(F, "Delivered in order", "POST", M + "/stops/1/delivery", "tSup", ok(200, eq("no problems", "j.problems.length", 0)), counted("{{second}}"))
req(F, "The invoice fits the agreed price: closed", "POST", M + "/invoices", "tMgr", ok(200, eq("CLOSED", "j.status", "CLOSED")), '{"invoiceNumber": "J-{{runId}}", "amount": {{cost2}}, "currencyCode": "USD"}')
G = "7 Lists"
req(G, "Dashboard", "GET", "/transport/dashboard", "tViewer", ok(200, 'pm.test("counts", () => pm.expect(j.loads.CLOSED).to.be.above(0));'))
req(G, "Closed loads", "GET", "/loads?status=CLOSED", "tViewer", ok(200, 'pm.test("only closed", () => pm.expect(j.content.every(l => l.status === "CLOSED")).to.be.true);'))
req(G, "By the carrier's reference", "GET", "/loads?q=PRO-{{runId}}", "tViewer", ok(200, eq("one", "j.totalElements", 1)))
req(G, "NEG unknown status", "GET", "/loads?status=LOST", "tViewer", bad(400))
req(G, "NEG unknown load", "GET", "/loads/TL-NONE", "tViewer", bad(404))
req(G, "NEG GLOBEX reads it", "GET", L, "tGlobex", bad(404))

tokens = [i for i in SRC["item"][0]["item"] if any(f"'{t}'" in "".join(e for v in i["event"] for e in v["script"]["exec"]) or f'"{t}"' in "".join(e for v in i["event"] for e in v["script"]["exec"]) for t in used)]
missing = {t for t in used if t not in json.dumps(tokens)}
assert not missing, missing
SRC["item"] = [{"name": "0 Tokens", "item": tokens}] + items
SRC["info"] = {**SRC["info"], "name": "transportation (shipping)", "description": __doc__}
SRC["info"].pop("_postman_id", None)
ENVIRONMENT["name"] = "transportation - local"
ENVIRONMENT["values"] = [v for v in ENVIRONMENT["values"] if v["key"] not in ("first", "second", "box1", "box2")] + [{"key": k, "value": "", "enabled": True} for k in ("first", "second", "box1", "box2")]
for name, doc in (("transportation.postman_collection.json", SRC), ("local.postman_environment.json", ENVIRONMENT)):
    with open(os.path.join(OUT, name), "w", encoding="utf-8") as f:
        json.dump(doc, f, indent=2, ensure_ascii=False)
        f.write("\n")
print(sum(len(f["item"]) for f in SRC["item"]), "requests")
