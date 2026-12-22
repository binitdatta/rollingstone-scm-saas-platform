#!/usr/bin/env python3
"""Generates postman/end-to-end-demo/ (the collection and the local environment) from this file.

Edit the requests here, not in the JSON: the JSON is overwritten.

    python3 tools/api-testing/builders/build-end-to-end-demo-collection.py
    tools/run-demo.sh                     (or: cd tools/api-testing && ./run-end-to-end-demo.sh)

The Phase 1 milestone: one flow through the six transactional services, procure to ship, for one item.

    buy (purchase-order 7112) -> receive and put away (inbound 7113 -> inventory 7111) -> sell (order-management 7114
    -> inventory) -> pick and stage (warehouse-outbound 7115 -> inventory) -> ship (shipping 7116 <-> carrier-master
    7109) -> every service agrees -> the audit trail (audit-service 7102)

The item is COLA-ZERO-330-CAN: SUP-CANCO sells it and nothing but this demo puts it into DC-CHI, so the cans the
customer gets are cans the demo bought and received. Inventory reserves the oldest stock first (FIFO), so the first
run ships its own lot and later runs ship a lot an earlier run received; the run checks that every pick is a demo
lot (LD-...) and says which. Each run buys 100 CS24 (2400 EA, the supplier's minimum) and sells 1 CS24 + 6 EA, so
DC-CHI keeps 2370 EA more of it after each run.

Every request has a description: in Postman the collection reads as the demo script. Python standard library only.
"""
import json, os, re, sys

ROOT = sys.argv[1] if len(sys.argv) > 1 else os.path.abspath(os.path.join(os.path.dirname(__file__), "..", "..", ".."))
OUT = os.path.join(ROOT, "postman", "end-to-end-demo")
ACME = "7c9e6679-7425-40de-944b-e07fc1f90ae7"

POU, INBU, INVU, OMU, WOU, SHU, AUDU = ("{{poUrl}}", "{{inboundUrl}}", "{{inventoryUrl}}", "{{omUrl}}", "{{outboundUrl}}",
                                        "{{shippingUrl}}", "{{auditUrl}}")


def body_of(b):
    if b is None:
        return None
    raw = b if isinstance(b, str) else json.dumps(b, indent=2)
    return {"mode": "raw", "raw": raw, "options": {"raw": {"language": "json"}}}


def req(name, method, path, token=None, body=None, tests=(), idem=None, base=None, desc=None):
    h = []
    if idem:
        h.append({"key": "Idempotency-Key", "value": idem})
    if body is not None:
        h.append({"key": "Content-Type", "value": "application/json"})
    r = {"method": method, "header": h,
         "auth": {"type": "bearer", "bearer": [{"key": "token", "value": "{{" + token + "}}", "type": "string"}]} if token else {"type": "noauth"},
         "url": base + path}
    if body is not None:
        r["body"] = body_of(body)
    if desc:
        r["description"] = desc
    return {"name": name, "request": r, "event": [{"listen": "test", "script": {"type": "text/javascript", "exec": list(tests)}}]}


def st(code):
    return f'pm.test("HTTP {code}", () => pm.response.to.have.status({code}));'


def eq(expr, value, label=None):
    v = json.dumps(value)
    if isinstance(value, str) and "{{" in value:
        v = "pm.variables.replaceIn(" + json.dumps(value) + ")"
    return f'pm.test({json.dumps(label or (expr + " = " + str(value)))}, () => pm.expect({expr}).to.eql({v}));'


def num(expr, value, label=None):
    return f'pm.test({json.dumps(label or (expr + " = " + str(value)))}, () => pm.expect(Number({expr})).to.eql({value}));'


def ok(expr, label):
    # Postman does not resolve {{variables}} inside scripts: wrap such JS string literals in pm.variables.replaceIn
    expr = re.sub(r'"([^"]*\{\{[^"]*)"', lambda m: 'pm.variables.replaceIn("' + m.group(1) + '")', expr)
    return f'pm.test({json.dumps(label)}, () => pm.expect({expr}).to.be.true);'


def setv(var, expr):
    return f'pm.collectionVariables.set("{var}", {expr});'


J = "const j = pm.response.json();"


def post(name, path, token, body=None, code=200, tests=(), **kw):
    return req(name, "POST", path, token, body, [st(code), J] + list(tests), **kw)


def get(name, path, token, tests=(), **kw):
    return req(name, "GET", path, token, None, [st(200), J] + list(tests), **kw)


def wait():
    return "const until = Date.now() + 1000; while (Date.now() < until) {}"


def poll(name, path, token, cond, tests=(), base=None, tries=30, desc=None):
    """GET until cond (a JS expression over j) holds, at most `tries` times one second apart, then run the tests."""
    return req(name, "GET", path, token, None,
               [st(200), J, f"const done = ({cond});", "const n = Number(pm.collectionVariables.get('polls') || 0);",
                f"if (!done && n < {tries}) {{ pm.collectionVariables.set('polls', n + 1); {wait()} pm.execution.setNextRequest(pm.info.requestName); return; }}",
                "pm.collectionVariables.set('polls', 0);", ok("done", "reached: " + cond)] + list(tests), base=base, desc=desc)


def poll_found(name, path, token, tests=(), base=None, tries=30, desc=None):
    """GET until it stops answering 404 (another service has not made it yet), then expect 200 and run the tests."""
    return req(name, "GET", path, token, None,
               ["const n = Number(pm.collectionVariables.get('polls') || 0);",
                f"if (pm.response.code === 404 && n < {tries}) {{ pm.collectionVariables.set('polls', n + 1); {wait()} pm.execution.setNextRequest(pm.info.requestName); return; }}",
                "pm.collectionVariables.set('polls', 0);", st(200), J] + list(tests), base=base, desc=desc)


# ----------------------------------------------------------------------------------------------- tokens
TOKENS = [  # (label, var, client id, secret var, role, audience) - existing test clients of each service, all ACME
    ("buyer (purchase-order)", "tBuyer", "scm-test-po-acme-buyer", "poBuyerSecret", "procurement-buyer", "scm-purchase-order-service"),
    ("second buyer (purchase-order, four eyes)", "tBuyer2", "scm-test-po-acme-buyer2", "poBuyer2Secret", "procurement-buyer", "scm-purchase-order-service"),
    ("buyer keying the supplier's ASN (inbound)", "tAsn", "scm-test-inb-acme-buyer", "inbBuyerSecret", "procurement-buyer", "scm-inbound-service"),
    ("receiving associate (inbound)", "tRcv", "scm-test-inb-acme-associate", "inbAssociateSecret", "warehouse-associate", "scm-inbound-service"),
    ("receiving supervisor (inbound)", "tRcvSup", "scm-test-inb-acme-supervisor", "inbSupervisorSecret", "warehouse-supervisor", "scm-inbound-service"),
    ("inventory associate (reads stock)", "tInv", "scm-test-inventory-acme-associate", "invAssociateSecret", "warehouse-associate", "scm-inventory-service"),
    ("order manager (order-management)", "tOrders", "scm-test-om-acme-orders", "omOrdersSecret", "order-manager", "scm-order-management-service"),
    ("warehouse supervisor (warehouse-outbound)", "tWoSup", "scm-test-wo-acme-supervisor", "woSupervisorSecret", "warehouse-supervisor", "scm-warehouse-outbound-service"),
    ("picker (warehouse-outbound)", "tPicker", "scm-test-wo-acme-associate", "woAssociateSecret", "warehouse-associate", "scm-warehouse-outbound-service"),
    ("pack bench associate (shipping)", "tPack", "scm-test-ship-acme-associate", "shipAssociateSecret", "warehouse-associate", "scm-shipping-service"),
    ("shipping supervisor (shipping)", "tShipSup", "scm-test-ship-acme-supervisor", "shipSupervisorSecret", "warehouse-supervisor", "scm-shipping-service"),
]

RUN_PRE = [
    "const run = Date.now().toString(36).toUpperCase();",
    'pm.collectionVariables.set("runId", run);',
    "const day = n => new Date(Date.now() + n * 86400000).toISOString().substring(0, 10);",
    'pm.collectionVariables.set("today", day(0));',
    'pm.collectionVariables.set("d20", day(20));',
    'pm.collectionVariables.set("nowIso", new Date(Date.now() - 3600000).toISOString());',
    'pm.collectionVariables.set("in2dIso", new Date(Date.now() + 2 * 86400000).toISOString());',
    'pm.collectionVariables.set("polls", 0);',
    'pm.collectionVariables.set("rounds", 0);',
]


def token(label, var, cid, secret, role, audience, first=False):
    tests = [st(200), "const t = pm.response.json().access_token;", setv(var, "t"),
             "const claims = JSON.parse(Buffer.from(t.split('.')[1], 'base64').toString());",
             f'pm.test("audience includes {audience}", () => pm.expect([].concat(claims.aud)).to.include("{audience}"));',
             f'pm.test("roles include {role}", () => pm.expect(claims.roles).to.include("{role}"));',
             eq("claims.tenant_id", ACME, "ACME token")]
    return {"name": "Token: " + label,
            "request": {"method": "POST", "header": [{"key": "Content-Type", "value": "application/x-www-form-urlencoded"}],
                        "body": {"mode": "urlencoded", "urlencoded": [
                            {"key": "grant_type", "value": "client_credentials"}, {"key": "client_id", "value": cid},
                            {"key": "client_secret", "value": "{{" + secret + "}}"}]},
                        "url": {"raw": "{{tokenUrl}}", "host": ["{{tokenUrl}}"]}, "auth": {"type": "noauth"},
                        "description": f"client_credentials token for `{cid}` ({role}). The secret is injected from infrastructure/.env by tools/api-testing/run-end-to-end-demo.sh."},
            "event": ([{"listen": "prerequest", "script": {"type": "text/javascript", "exec": RUN_PRE}}] if first else [])
                     + [{"listen": "test", "script": {"type": "text/javascript", "exec": tests}}]}


tokens = [token(*t, first=(i == 0)) for i, t in enumerate(TOKENS)]
tokens.append({"name": "Token: audit reader (security-admin)",
               "request": {"method": "POST", "header": [{"key": "Content-Type", "value": "application/x-www-form-urlencoded"}],
                           "body": {"mode": "urlencoded", "urlencoded": [
                               {"key": "grant_type", "value": "client_credentials"}, {"key": "client_id", "value": "scm-test-security-admin"},
                               {"key": "client_secret", "value": "{{auditSecurityAdminSecret}}"}]},
                           "url": {"raw": "{{tokenUrl}}", "host": ["{{tokenUrl}}"]}, "auth": {"type": "noauth"}},
               "event": [{"listen": "test", "script": {"type": "text/javascript", "exec": [
                   st(200), setv("tAudit", "pm.response.json().access_token")]}}]})

# ----------------------------------------------------------------------------------------------- the run's documents
R = "{{runId}}"
ITEM, SKU, FAC, OWNER = "COLA-ZERO-330-CAN", "CC-Z330-24", "DC-CHI", "ACME-US"
PO_NO = "PD-" + R                      # purchase order
ASN = "ASN-D" + R                      # the supplier's advance ship notice
IB = "IB-D" + R                        # inbound order
LOT = "LD-" + R                        # the lot the supplier ships (LD- = a demo lot)
SO = "SO-D" + R                        # customer order
TA, TB = "TD" + R + "A", "TD" + R + "B"  # totes
# the pick face is a shelf bin that takes mixed items and lots (the carton-flow lanes take COLA-330-CAN only)
RCV_LOC, PICK_LOC = "WH-CHI-RCV-RCV-01", "WH-CHI-PICK-A-A02-01-A"
PO = "/api/v1/purchase-orders/" + PO_NO
AV = "/api/v1/availability?facility=" + FAC + "&owner=" + OWNER + "&item=" + ITEM
OB = "/api/v1/outbound-orders/{{obNo}}"
SN = "/api/v1/shipments/{{shipNo}}"
SHIP_TO = {"name": "Midwest Grocers DC", "line1": "2400 Channahon Rd", "city": "Joliet", "subdivision": "US-IL", "postalCode": "60436",
           "countryCode": "US"}
PKG_A = 'j.packages.find(p => p.packageCode === pm.variables.replaceIn("' + TA + '"))'
PKG_B = 'j.packages.find(p => p.packageCode === pm.variables.replaceIn("' + TB + '"))'

# ----------------------------------------------------------------------------------------------- 1 starting point
start = [
    get("What DC-CHI can supply of " + ITEM + " before the run", AV, "tInv",
        ["const free = Number(j.allocatable || 0);", setv("freeBefore", "free"), setv("onHandBefore", "Number(j.onHand || 0)"),
         ok("free >= 0", "allocatable read: " + ITEM)], base=INVU,
        desc="inventory-service. The starting point: how much " + ITEM + " DC-CHI can still promise (`allocatable`). Only this demo "
             "brings the item into DC-CHI, so this is what earlier runs left. The run checks the end state against it."),
]

# ----------------------------------------------------------------------------------------------- 2 buy
buy = [
    post("Buyer raises purchase order " + PO_NO + ": 100 CS24 " + ITEM + " for DC-CHI", "/api/v1/purchase-orders", "tBuyer",
         {"poNumber": PO_NO, "orderTypeCode": "STANDARD", "organizationCode": "ACME-NA-PROC", "legalEntityCode": OWNER,
          "supplierCode": "SUP-CANCO", "supplierSiteCode": "DET-PLANT", "currencyCode": "USD", "incotermCode": "FOB", "orderDate": "{{today}}",
          "lines": [{"itemCode": ITEM, "supplierSku": SKU, "quantity": 100, "uomCode": "CS24", "facilityCode": FAC, "deliveryDate": "{{d20}}"}]},
         code=201, tests=[eq("j.status", "DRAFT"), num("j.lines[0].unitPrice", 9.75, "contract price 9.75 USD a case (supplier-service)")],
         idem="demo-po-" + R, base=POU,
         desc="purchase-order-service. A buyer orders 100 cases (the supplier's minimum) of Cola Zero from SUP-CANCO's Detroit plant, "
              "for delivery to DC-CHI. The price comes from the supplier contract in supplier-service."),
    post("Buyer submits " + PO_NO + " for approval", PO + "/submit", "tBuyer", tests=[eq("j.status", "PENDING_APPROVAL")], base=POU,
         desc="Four eyes: the buyer who wrote the order cannot approve it."),
    post("Second buyer approves " + PO_NO, PO + "/approve", "tBuyer2", {"comment": "Cola Zero launch stock for DC-CHI"},
         tests=[eq("j.status", "APPROVED")], base=POU),
    post("Buyer issues " + PO_NO + " to the supplier", PO + "/issue", "tBuyer", tests=[eq("j.status", "ISSUED")], base=POU,
         desc="The order is sent to SUP-CANCO; receiving at DC-CHI now expects it."),
]

# ----------------------------------------------------------------------------------------------- 3 receive
receive = [
    post("The supplier ships: " + ASN + ", one pallet of 100 CS24, lot " + LOT, "/api/v1/asns", "tAsn",
         {"asnNumber": ASN, "supplierCode": "SUP-CANCO", "supplierSiteCode": "DET-PLANT", "facilityCode": FAC,
          "shipmentReference": "BOL-" + R, "transportMode": "TRUCK", "shippedAt": "{{nowIso}}", "expectedArrival": "{{in2dIso}}",
          "lines": [{"poNumber": PO_NO, "poLineNumber": 1, "scheduleNumber": 1, "quantity": 100, "uomCode": "CS24", "lotCode": LOT}],
          "packages": [{"packageCode": "PAL-" + R, "packageType": "PALLET", "contents": [{"lineNumber": 1, "quantity": 100}]}]},
         code=201, tests=[eq("j.status", "ANNOUNCED")], idem="demo-asn-" + R, base=INBU,
         desc="inbound-service. The supplier's advance ship notice (keyed by the buyer): what is on the truck, against which "
              "purchase order line, in which lot."),
    post("Receiving plans inbound order " + IB + " from the ASN", "/api/v1/inbound-orders", "tRcv", {"asnNumber": ASN, "inboundNumber": IB},
         code=201, tests=[eq("j.status", "OPEN"), num("j.lines[0].expectedQty", 100), eq("j.lines[0].poNumber", PO_NO),
                          num("j.lines[0].baseUnitsPerUom", 24)], idem="demo-ib-" + R, base=INBU),
    post("The truck is at dock 1: open a receipt", "/api/v1/inbound-orders/" + IB + "/receipts", "tRcv", {"dockCode": "DOCK-01"},
         code=201, tests=[eq("j.status", "OPEN"), setv("rcv", "j.receiptNumber")], idem="demo-rcv-" + R, base=INBU),
    post("Count the pallet: 100 CS24, lot " + LOT, "/api/v1/receipts/{{rcv}}/lines", "tRcv",
         {"orderLineNumber": 1, "quantity": 100, "receivingLocationCode": RCV_LOC, "lotCode": LOT, "asnPackageCode": "PAL-" + R,
          "lpn": "LPN-D" + R}, code=201, tests=[num("j.lines[0].acceptedQty", 100)], idem="demo-rcl-" + R, base=INBU),
    post("Confirm the receipt: inventory and purchase-order are told", "/api/v1/receipts/{{rcv}}/confirm", "tRcv",
         tests=[eq("j.status", "CONFIRMED"),
                ok('j.lines[0].commands.some(c => c.target === "INVENTORY" && Number(c.quantity) === 2400)', "inventory receives 100 CS24 = 2400 EA"),
                ok('j.lines[0].commands.some(c => c.target === "PURCHASE_ORDER" && Number(c.quantity) === 100)', "the purchase order is told 100 arrived"),
                ok("!j.discrepancies.length", "no discrepancy"), num("j.putawayTasks.length", 1), setv("pw", "j.putawayTasks[0].workNumber")],
         base=INBU, desc="One command per target, delivered by inbound-service's command log (retried until confirmed)."),
    poll("Both targets confirmed the receipt", "/api/v1/receipts/{{rcv}}", "tRcv", "j.commandSummary.CONFIRMED === 2",
         [setv("invRcvTx", 'j.lines[0].commands.find(c => c.target === "INVENTORY").targetReference'),
          ok('pm.collectionVariables.get("invRcvTx").startsWith("TX-")', "inventory's transaction number kept")], base=INBU),
    poll("purchase-order-service: " + PO_NO + " fully RECEIVED", PO, "tBuyer", 'j.status === "RECEIVED"',
         [num("j.lines[0].receivedQty", 100)], base=POU),
    get("inventory-service: lot " + LOT + " is at the receiving dock", "/api/v1/stock-balances?facility=" + FAC + "&item=" + ITEM + "&lot=" + LOT,
        "tInv", [num("j.totalElements", 1), eq("j.content[0].locationCode", RCV_LOC), num("j.content[0].onHand", 2400), eq("j.content[0].uom", "EA")],
        base=INVU, desc="Stock is kept in the base unit: 100 CS24 = 2400 EA."),
]

# ----------------------------------------------------------------------------------------------- 4 put away
PW = "/api/v1/putaway-tasks/{{pw}}"
putaway = [
    poll("Putaway task is OPEN once inventory holds the stock", PW, "tRcv", 'j.status === "OPEN"', [num("j.openQty", 2400), eq("j.fromLocationCode", RCV_LOC)], base=INBU),
    post("Associate puts the cases away in pick bin " + PICK_LOC, PW + "/confirm", "tRcv", {"toLocationCode": PICK_LOC},
         tests=[num("j.moves.length", 1)], idem="demo-pw-" + R, base=INBU,
         desc="No quantity = everything open. inbound-service asks inventory-service to move the stock. The bin takes mixed items; a "
              "single-item slot already holding another item would be refused by inventory (LOCATION_SINGLE_ITEM) and the task would stay open."),
    poll("Inventory moved it: putaway COMPLETED", PW, "tRcv", 'j.status === "COMPLETED"', [num("j.confirmedQty", 2400)], base=INBU),
    get("inventory-service: lot " + LOT + " is in the pick bin", "/api/v1/stock-balances?facility=" + FAC + "&item=" + ITEM + "&lot=" + LOT,
        "tInv", [num("j.totalElements", 1), eq("j.content[0].locationCode", PICK_LOC), num("j.content[0].onHand", 2400)], base=INVU),
    get("DC-CHI can now promise 2400 EA more", AV, "tInv",
        ['pm.test("allocatable = before + 2400", () => pm.expect(Number(j.allocatable)).to.eql(Number(pm.collectionVariables.get("freeBefore")) + 2400));'],
        base=INVU),
    post("Receiving supervisor closes " + IB, "/api/v1/inbound-orders/" + IB + "/close", "tRcvSup", {"comment": "Received in full"},
         tests=[eq("j.status", "CLOSED")], base=INBU),
]

# ----------------------------------------------------------------------------------------------- 5 sell
ORD = "/api/v1/orders/" + SO
sell = [
    post("Order desk takes customer order " + SO + ": 1 CS24 + 6 EA Cola Zero for Midwest Grocers", "/api/v1/orders", "tOrders",
         {"orderNumber": SO, "channelCode": "WEB", "customerAccountNumber": "MW-100045", "legalEntityCode": OWNER, "currencyCode": "USD",
          "shipTo": SHIP_TO, "lines": [{"lineNumber": 1, "itemCode": ITEM, "quantity": 1, "uomCode": "CS24", "unitPrice": 15.60},
                                       {"lineNumber": 2, "itemCode": ITEM, "quantity": 6, "uomCode": "EA", "unitPrice": 0.70}]},
         code=201, tests=[eq("j.status", "DRAFT")], idem="demo-so-" + R, base=OMU,
         desc="order-management-service. A case and six single cans for customer MW-100045, shipped to its Joliet DC."),
    post("Place " + SO + ": inventory reserves the stock", ORD + "/place", "tOrders", {"comment": "demo"}, base=OMU),
    poll("Inventory reserved both lines: ALLOCATED", ORD, "tOrders", 'j.status === "ALLOCATED"', base=OMU),
    get("DC-CHI can promise 30 EA less", AV, "tInv",
        ['pm.test("allocatable = before + 2400 - 30", () => pm.expect(Number(j.allocatable)).to.eql(Number(pm.collectionVariables.get("freeBefore")) + 2370));'],
        base=INVU),
    post("Order manager releases " + SO + " to the warehouse", ORD + "/release", "tOrders", {"comment": "go"},
         tests=[eq("j.status", "RELEASED"), setv("fo", "j.fulfillments[0].fulfillmentNumber")], base=OMU),
]

# ----------------------------------------------------------------------------------------------- 6 pick and stage
PLAN = [st(200), J,
        "const works = ((j.pickRuns[0] || {}).work || []).map(w => w.workNumber);",
        "const rounds = Number(pm.collectionVariables.get('rounds') || 0);",
        "const open = []; const all = []; let done = 0;",
        "works.forEach(w => pm.sendRequest({url: pm.variables.get('outboundUrl') + '/api/v1/pick-work/' + encodeURIComponent(w), method: 'GET',",
        "    header: {Authorization: 'Bearer ' + pm.collectionVariables.get('tPicker')}}, (e, r) => {",
        "  if (!e && r.code === 200) { r.json().pickLines.forEach(p => { all.push(p); if (Number(p.open) > 0) open.push(Object.assign({work: w}, p)); }); }",
        "  done++;",
        "  if (done === works.length) {",
        "    if (rounds === 0) {",
        "      pm.test('pick work to do', () => pm.expect(all.length).to.be.above(0));",
        "      pm.test('every pick is " + ITEM + " from a demo lot (LD-...)', () => pm.expect(all.every(p => p.itemCode === '" + ITEM + "' && String(p.lotCode).startsWith('LD-'))).to.be.true);",
        "      const lots = [...new Set(all.map(p => p.lotCode))];",
        "      pm.collectionVariables.set('pickedLots', lots.join(','));",
        "      console.log('picking lot(s) ' + lots.join(', ') + (lots.includes(pm.variables.replaceIn('" + LOT + "')) ? ' (this run\\'s receipt)' : ' (received by an earlier demo run: FIFO)'));",
        "    }",
        "    if (open.length && rounds < 20) {",
        "      const p = open[0];",
        "      pm.collectionVariables.set('rounds', rounds + 1);",
        "      pm.collectionVariables.set('curWork', p.work); pm.collectionVariables.set('curLine', p.id); pm.collectionVariables.set('curQty', Number(p.open));",
        "      pm.collectionVariables.set('curTote', pm.variables.replaceIn(Number(p.orderLineNumber) === 1 ? '" + TA + "' : '" + TB + "'));",
        "      pm.execution.setNextRequest('Picker picks the next open pick line (the case into tote A, the cans into tote B)');",
        "    } else {",
        "      pm.collectionVariables.set('rounds', 0);",
        '      pm.test("nothing left to pick", () => pm.expect(open.length).to.eql(0));',
        "      pm.execution.setNextRequest('Inventory confirmed every pick: PICKED');",
        "    }",
        "  }",
        "}));"]

pick = [
    poll("warehouse-outbound: the order arrived (FulfillmentReleased over Kafka)", "/api/v1/outbound-orders?q={{fo}}", "tWoSup",
         "j.totalElements === 1", [setv("obNo", "j.content[0].outboundNumber"), eq("j.content[0].status", "RECEIVED")], base=WOU,
         desc="warehouse-outbound-service. The released fulfillment order becomes an outbound order at DC-CHI."),
    post("Supervisor releases {{obNo}} to picking", OB + "/release", "tWoSup", {"comment": "demo wave"},
         tests=[eq("j.status", "RELEASED")], base=WOU, desc="A pick run with pick work per location, one pick line per reserved balance."),
    req("Picker reads the pick list", "GET", OB, "tPicker", None, PLAN, base=WOU,
        desc="Reads every pick line (location, lot, quantity) and picks them one by one: this request runs again after each pick."),
    req("Picker picks the next open pick line (the case into tote A, the cans into tote B)", "POST", "/api/v1/pick-work/{{curWork}}/confirm", "tPicker",
        '{"pickLineId": {{curLine}}, "quantity": {{curQty}}, "containerBarcode": "{{curTote}}"}',
        [st(200), "pm.execution.setNextRequest('Picker reads the pick list');"], idem="demo-pick-{{curLine}}-" + R, base=WOU,
        desc="Each pick takes the stock off hand in inventory-service (an ISSUE command)."),
    poll("Inventory confirmed every pick: PICKED", OB, "tWoSup",
         'j.status === "PICKED" && j.inventoryCommands.every(c => c.status === "CONFIRMED")',
         [num("j.lines[0].picked", 24), num("j.lines[1].picked", 6)], base=WOU),
    post("Hand tote A off to staging", "/api/v1/containers/" + TA + "/handoff", "tPicker", {}, tests=[eq("j.status", "PICKED")], base=WOU),
    post("Hand tote B off to staging: STAGED", "/api/v1/containers/" + TB + "/handoff", "tPicker", {}, tests=[eq("j.status", "STAGED")], base=WOU,
         desc="Every tote with picks is at staging: the order is STAGED and handed to shipping-service (OutboundStaged)."),
]

# ----------------------------------------------------------------------------------------------- 7 ship
ship = [
    poll_found("shipping-service: the shipment arrived (OutboundStaged over Kafka)", "/api/v1/shipments/by-outbound/{{obNo}}", "tPack",
               [eq("j.status", "OPEN"), eq("j.orderNumber", SO), eq("j.shipTo.city", "Joliet"), num("j.packages.length", 2, "two packages: one per tote"),
                num(PKG_A + ".contents[0].quantity", 24, "tote A holds the case (24 EA)"), num(PKG_B + ".contents[0].quantity", 6, "tote B holds 6 EA"),
                setv("shipNo", "j.shipmentNumber")], base=SHU,
               desc="shipping-service. One shipment for the outbound order, one package per staged tote."),
    req("Pack bench chooses SBX / GROUND (checked with carrier-master)", "PUT", SN + "/carrier", "tPack", {"carrierCode": "SBX", "serviceCode": "GROUND"},
        [st(200), J, eq("j.carrierCode", "SBX"), eq("j.serviceCode", "GROUND")], base=SHU),
    post("Tote A weighs 8.7 kg", SN + "/packages/" + TA + "/weight", "tPack", {"weight": 8.7, "weightUom": "KG"}, base=SHU),
    post("Tote B weighs 2.2 kg", SN + "/packages/" + TB + "/weight", "tPack", {"weight": 2.2, "weightUom": "KG"},
         tests=[ok("j.packages.every(p => p.status === 'WEIGHED')", "both packages weighed")], base=SHU),
    post("Book SBX: a label and a tracking number per package", SN + "/book", "tPack",
         tests=[eq("j.status", "BOOKED"), ok('j.bookingReference.startsWith("BK-SBX-")', "BK-SBX- booking"),
                ok("j.packages.every(p => p.trackingNumber && p.trackingNumber.startsWith('SBX'))", "SBX tracking numbers"),
                setv("trk", "j.packages[0].trackingNumber")], base=SHU,
         desc="The built-in carrier simulator stands in for the carrier's booking API."),
    post("Put it on DC-CHI's SBX manifest", SN + "/manifest", "tPack", tests=[eq("j.status", "MANIFESTED"), setv("mf", "j.manifestNumber")], base=SHU),
    post("The truck left: supervisor closes the manifest", "/api/v1/manifests/{{mf}}/close", "tShipSup", {"comment": "SBX collected at the dock"},
         tests=[eq("j.status", "CLOSED"), ok("j.shipments.every(s => s.status === 'SHIPPED')", "every shipment on it SHIPPED")], base=SHU,
         desc="Closing the manifest ship-confirms every shipment on it (ShipmentShipped), including any other shipment waiting on it."),
]

# ----------------------------------------------------------------------------------------------- 8 every service agrees
agree = [
    get("shipping-service: SHIPPED, confirmed", SN, "tPack",
        [eq("j.status", "SHIPPED"), eq("j.shipConfirmation.status", "COMMITTED"), num("j.lines.length", 2),
         ok("j.lines.every(l => Number(l.shipped) === Number(l.planned))", "every line shipped in full")], base=SHU),
    poll("warehouse-outbound-service: SHIPPED with the tracking number (ShipmentShipped)", OB, "tWoSup", 'j.status === "SHIPPED"',
         [eq("j.shipments[0].trackingNumber", "{{trk}}"), num("j.lines[0].shipped", 24), num("j.lines[1].shipped", 6)], base=WOU),
    poll("order-management-service: " + SO + " SHIPPED (OutboundShipped)", ORD, "tOrders", 'j.status === "SHIPPED"',
         [num("j.lines[0].shippedQty", 1, "1 CS24 shipped"), num("j.lines[1].shippedQty", 6, "6 EA shipped")], base=OMU),
    post("Order desk closes " + SO, ORD + "/close", "tOrders", {"comment": "delivered"}, tests=[eq("j.status", "CLOSED")], base=OMU),
    get("inventory-service: 30 EA left DC-CHI, the rest is still there", AV, "tInv",
        ['pm.test("on hand = before + 2400 - 30", () => pm.expect(Number(j.onHand)).to.eql(Number(pm.collectionVariables.get("onHandBefore")) + 2370));',
         'pm.test("allocatable = before + 2400 - 30", () => pm.expect(Number(j.allocatable)).to.eql(Number(pm.collectionVariables.get("freeBefore")) + 2370));',
         num("j.allocated", 0, "nothing reserved any more")], base=INVU),
    get("purchase-order-service: " + PO_NO + " RECEIVED, 100 CS24", PO, "tBuyer", [eq("j.status", "RECEIVED"), num("j.lines[0].receivedQty", 100)], base=POU),
]


# ----------------------------------------------------------------------------------------------- 9 audit trail
def trail(name, service, resource, wanted, desc=None):
    """Polls audit-service until every wanted event type of one document is there (the audit trail is fed over Kafka)."""
    return poll(name, "/api/v1/audit-events?sourceService=" + service + "&resourceId=" + resource + "&size=200", "tAudit",
                "(() => { const t = (j.content || []).map(i => i.eventType); return " + json.dumps(wanted) + ".every(w => t.includes(w)); })()",
                [], base=AUDU, tries=20, desc=desc)


audit = [
    trail("purchase order", "purchase-order-service", PO_NO,
          ["PurchaseOrderCreated", "PurchaseOrderSubmitted", "PurchaseOrderApproved", "PurchaseOrderIssued", "PurchaseOrderReceiptRecorded",
           "PurchaseOrderReceived"], desc="audit-service holds every step of every document, by its business number."),
    trail("ASN", "inbound-service", ASN, ["AsnAnnounced", "AsnArrived", "AsnClosed"]),
    trail("inbound order", "inbound-service", IB, ["InboundOrderCreated", "InboundOrderReceived", "InboundOrderClosed"]),
    trail("inventory's receipt transaction", "inventory-service", "{{invRcvTx}}", ["InventoryReceived"]),
    trail("putaway task", "inbound-service", "{{pw}}", ["PutawayMoveRequested", "PutawayConfirmed"]),
    trail("customer order", "order-management-service", SO, ["OrderCreated", "OrderPlaced", "OrderClosed"]),
    trail("fulfillment order", "order-management-service", "{{fo}}",
          ["FulfillmentReleased", "FulfillmentAccepted", "FulfillmentPicked", "FulfillmentShipped"]),
    trail("outbound order", "warehouse-outbound-service", "{{obNo}}",
          ["OutboundAccepted", "OutboundReleasedToPicking", "OutboundPicked", "OutboundStaged", "OutboundShipped"]),
    trail("shipment", "shipping-service", "{{shipNo}}",
          ["ShipmentCreated", "ShipmentCarrierChosen", "ShipmentBooked", "ShipmentManifested", "ShipmentShipped"]),
    trail("manifest", "shipping-service", "{{mf}}", ["CarrierManifestClosed"]),
]

# ----------------------------------------------------------------------------------------------- write
FOLDERS = [
    ("0 Tokens", tokens, "One client per role, each from the service it works in."),
    ("1 Starting point (inventory)", start, None),
    ("2 Buy (purchase-order-service)", buy, None),
    ("3 Receive (inbound-service -> inventory, purchase-order)", receive, None),
    ("4 Put away (inbound-service -> inventory)", putaway, None),
    ("5 Sell (order-management-service -> inventory)", sell, None),
    ("6 Pick and stage (warehouse-outbound-service -> inventory)", pick, None),
    ("7 Ship (shipping-service <-> carrier-master)", ship, None),
    ("8 Every service agrees", agree, None),
    ("9 Audit trail (audit-service)", audit, None),
]

names = [i["name"] for _, items, _ in FOLDERS for i in items]
dup = sorted({n for n in names if names.count(n) > 1})
if dup:
    sys.exit("duplicate request names (setNextRequest needs unique names): " + ", ".join(dup))

DESCRIPTION = """One case of Cola Zero cans from the purchase order to the customer's truck, through the six transactional services:

1. Buy - purchase-order-service: a buyer raises 100 CS24 COLA-ZERO-330-CAN from SUP-CANCO for DC-CHI, a second buyer approves it (four eyes), it is issued.
2. Receive - inbound-service: the supplier's ASN (lot LD-<run>), a receipt at dock 1; inventory-service gets 2400 EA, purchase-order-service 100 CS24 received.
3. Put away - inbound-service asks inventory-service to move the stock into pick bin WH-CHI-PICK-A-A02-01-A.
4. Sell - order-management-service: 1 CS24 + 6 EA for customer MW-100045, reserved in inventory, released to the warehouse.
5. Pick and stage - warehouse-outbound-service: the case into tote A, the cans into tote B (each pick issues stock in inventory), both totes to staging.
6. Ship - shipping-service: SBX / GROUND checked with carrier-master, both totes weighed, booked (labels, tracking numbers), manifested; closing the manifest ships it.
7. Every service agrees: warehouse-outbound and order-management SHIPPED, the order closed, inventory 2400 EA in and 30 EA out.
8. The audit trail: audit-service holds every step of every document, by its business number.

Inventory reserves the oldest stock first: the first run ships its own lot, later runs a lot an earlier run received; every pick must be a demo lot (LD-).
Run it with tools/run-demo.sh, or import this collection and postman/end-to-end-demo/local.postman_environment.json, fill the *Secret values from infrastructure/.env and run it. The walkthrough by hand: docs/demo-walkthrough.md."""

collection = {
    "info": {"name": "Rollingstone SCM - end-to-end demo (procure to ship)",
             "description": DESCRIPTION,
             "schema": "https://schema.getpostman.com/json/collection/v2.1.0/collection.json"},
    "item": [dict({"name": n, "item": items}, **({"description": d} if d else {})) for n, items, d in FOLDERS],
    "variable": [{"key": k, "value": ""} for k in ["runId", "polls", "rounds"]],
}
environment = {"name": "end-to-end-demo (local)", "values": [
    {"key": k, "value": v, "enabled": True} for k, v in [
        ("poUrl", "http://localhost:7112"), ("inboundUrl", "http://localhost:7113"), ("inventoryUrl", "http://localhost:7111"),
        ("omUrl", "http://localhost:7114"), ("outboundUrl", "http://localhost:7115"), ("shippingUrl", "http://localhost:7116"),
        ("auditUrl", "http://localhost:7102"), ("tokenUrl", "http://localhost:8080/realms/rollingstone-scm/protocol/openid-connect/token")]]}

os.makedirs(OUT, exist_ok=True)
with open(os.path.join(OUT, "end-to-end-demo.postman_collection.json"), "w") as f:
    json.dump(collection, f, indent=2)
    f.write("\n")
with open(os.path.join(OUT, "local.postman_environment.json"), "w") as f:
    json.dump(environment, f, indent=2)
    f.write("\n")
print(f"{len(names)} requests in {len(FOLDERS)} folders -> {os.path.relpath(OUT, ROOT)}")
