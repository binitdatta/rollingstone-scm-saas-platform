#!/usr/bin/env python3
"""Generates postman/purchase-order-service/ (the collection and the local environment) from this file.

Edit the requests here, not in the JSON: the JSON is overwritten.

    python3 tools/api-testing/builders/build-purchase-order-service-collection.py
    cd tools/api-testing && ./run-purchase-order-service.sh

Building blocks to reuse for the next service's builder:
  req(...)    one request: token variable, body, tests, Idempotency-Key, If-Match, X-Tenant-Id
  neg(...)    a refused request: HTTP status + errorCode
  st/err/eq/num/ok/setv   test-script snippets; eq() resolves {{variables}} in the expected value
  token(...)  client_credentials token for an scm-test-* client, checks audience, role and tenant claims
  sweep(...)  bounded loop (GET a list, act on the next match) for clean-up of leftovers
Python standard library only.
"""
import json, os, sys

ROOT = sys.argv[1] if len(sys.argv) > 1 else os.path.abspath(os.path.join(os.path.dirname(__file__), "..", "..", ".."))
OUT = os.path.join(ROOT, "postman", "purchase-order-service")
ACME = "7c9e6679-7425-40de-944b-e07fc1f90ae7"
GLOBEX = "3f2b8e1a-5d4c-4b9a-8e7f-1a2b3c4d5e6f"
INITECH = "9b1deb4d-3b7d-4bad-9bdd-2b0d7b3dcb6d"


def body_of(b):
    if b is None:
        return None
    raw = b if isinstance(b, str) else json.dumps(b, indent=2)
    return {"mode": "raw", "raw": raw, "options": {"raw": {"language": "json"}}}


def req(name, method, path, token=None, body=None, tests=(), idem=None, ifmatch=None, tenant=None, pre=None,
        base="{{baseUrl}}", headers=None, desc=None):
    h = []
    if idem:
        h.append({"key": "Idempotency-Key", "value": idem})
    if ifmatch:
        h.append({"key": "If-Match", "value": ifmatch})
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


def eq(expr, value, label=None):
    v = json.dumps(value)
    if isinstance(value, str) and "{{" in value:
        v = "pm.variables.replaceIn(" + json.dumps(value) + ")"
    return f'pm.test({json.dumps(label or (expr + " = " + str(value)))}, () => pm.expect({expr}).to.eql({v}));'


def num(expr, value, label=None):
    return f'pm.test({json.dumps(label or (expr + " = " + str(value)))}, () => pm.expect(Number({expr})).to.eql({value}));'


def ok(expr, label):
    return f'pm.test({json.dumps(label)}, () => pm.expect({expr}).to.be.true);'


def setv(var, expr):
    return f'pm.collectionVariables.set("{var}", {expr});'


J = "const j = pm.response.json();"


def neg(name, method, path, token, code, error, body=None, **kw):
    return req("NEG " + name, method, path, token, body, [st(code), err(error)], **kw)


# ----------------------------------------------------------------------------------------------- tokens
TOKENS = [  # (label, var, client suffix, secret var, role, tenant)
    ("ACME buyer", "tBuyer", "acme-buyer", "acmeBuyerSecret", "procurement-buyer", ACME),
    ("ACME second buyer", "tBuyer2", "acme-buyer2", "acmeBuyer2Secret", "procurement-buyer", ACME),
    ("ACME procurement manager", "tMgr", "acme-manager", "acmeManagerSecret", "procurement-manager", ACME),
    ("ACME second procurement manager", "tMgr2", "acme-manager2", "acmeManager2Secret", "procurement-manager", ACME),
    ("ACME finance analyst", "tFin", "acme-finance", "acmeFinanceSecret", "finance-analyst", ACME),
    ("ACME receiver", "tRecv", "acme-receiver", "acmeReceiverSecret", "warehouse-associate", ACME),
    ("ACME tenant-admin", "tAdmin", "acme-admin", "acmeAdminSecret", "tenant-admin", ACME),
    ("ACME viewer", "tViewer", "acme-viewer", "acmeViewerSecret", "tenant-viewer", ACME),
    ("ACME steward", "tSteward", "acme-steward", "acmeStewardSecret", "mdm-data-steward", ACME),
    ("ACME approver", "tApprover", "acme-approver", "acmeApproverSecret", "mdm-approver", ACME),
    ("GLOBEX buyer", "tGlobex", "globex-buyer", "globexBuyerSecret", "procurement-buyer", GLOBEX),
    ("INITECH viewer", "tInitech", "initech-viewer", "initechViewerSecret", "tenant-viewer", INITECH),
    ("platform steward", "tPStew", "platform-steward", "platformStewardSecret", "mdm-data-steward", None),
    ("platform approver", "tPAppr", "platform-approver", "platformApproverSecret", "mdm-approver", None),
    ("platform admin", "tPAdmin", "platform-admin", "platformAdminSecret", "platform-admin", None),
    ("platform support", "tPSupport", "platform-support", "platformSupportSecret", "platform-support", None),
]

RUN_PRE = [
    "const run = Date.now().toString(36).toUpperCase();",
    'pm.collectionVariables.set("runId", run);',
    "const day = n => new Date(Date.now() + n * 86400000).toISOString().substring(0, 10);",
    'pm.collectionVariables.set("today", day(0));',
    'pm.collectionVariables.set("yesterday", day(-1));',
    'pm.collectionVariables.set("d20", day(20));',
    'pm.collectionVariables.set("d25", day(25));',
    'pm.collectionVariables.set("d30", day(30));',
    "const uuid = () => 'xxxxxxxx-xxxx-4xxx-8xxx-xxxxxxxxxxxx'.replace(/x/g, () => Math.floor(Math.random() * 16).toString(16));",
    'for (const k of ["rc1", "rc2", "rc3", "rc4", "rc5", "rc6", "rc7", "rc8"]) pm.collectionVariables.set(k, uuid());',
]


def token(label, var, suffix, secret, role, tenant, first=False):
    cid = "scm-test-po-" + suffix
    tests = [st(200), "const t = pm.response.json().access_token;", setv(var, "t"),
             "const claims = JSON.parse(Buffer.from(t.split('.')[1], 'base64').toString());",
             'pm.test("audience includes scm-purchase-order-service", () => pm.expect([].concat(claims.aud)).to.include("scm-purchase-order-service"));',
             f'pm.test("roles include {role}", () => pm.expect(claims.roles).to.include("{role}"));']
    tests.append(eq("claims.tenant_id", tenant, "tenant_id claim") if tenant else
                 'pm.test("no tenant_id claim", () => pm.expect(claims.tenant_id).to.be.undefined);')
    return {"name": "Token: " + label,
            "request": {"method": "POST", "header": [{"key": "Content-Type", "value": "application/x-www-form-urlencoded"}],
                        "body": {"mode": "urlencoded", "urlencoded": [
                            {"key": "grant_type", "value": "client_credentials"}, {"key": "client_id", "value": cid},
                            {"key": "client_secret", "value": "{{" + secret + "}}"}]},
                        "url": {"raw": "{{tokenUrl}}", "host": ["{{tokenUrl}}"]}, "auth": {"type": "noauth"},
                        "description": f"client_credentials token for `{cid}`. The secret is injected from infrastructure/.env by tools/api-testing/run-purchase-order-service.sh."},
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
                   st(200), setv("tAuditReader", "pm.response.json().access_token")]}}]})

R = "{{runId}}"
A, B, C, D, E = ("PM-" + R + "-" + x for x in "ABCDE")
P = "/api/v1/purchase-orders"


def line(qty, item="COLA-330-CAN", sku="CC-330-24", uom="CS24", price=None, date="{{d20}}", facility="DC-CHI", n=None, taxes=None):
    l = {"itemCode": item, "supplierSku": sku, "quantity": qty, "uomCode": uom, "facilityCode": facility, "deliveryDate": date}
    if n is not None:
        l["lineNumber"] = n
    if price is not None:
        l["unitPrice"] = price
    if taxes:
        l["taxes"] = taxes
    return l


def order(number, lines, type_="STANDARD", supplier="SUP-CANCO", site="DET-PLANT", currency="USD", **kw):
    b = {"poNumber": number, "orderTypeCode": type_, "organizationCode": "ACME-NA-PROC", "legalEntityCode": "ACME-US",
         "supplierCode": supplier, "supplierSiteCode": site, "currencyCode": currency, "incotermCode": "FOB", "orderDate": "{{today}}",
         "lines": lines}
    b.update(kw)
    return b


def act(name, number, action, token, code=200, comment=None, tests=()):
    return req(name, "POST", P + "/" + number + "/" + action, token, {"comment": comment} if comment else None, [st(code), J] + list(tests))


def receipt(rc, qty, uom="CS24", movement="RECEIPT", damaged=None, ref="L1", line_no=1):
    b = {"receiptId": "{{" + rc + "}}", "receiptLineRef": ref, "lineNumber": line_no, "movementType": movement, "quantity": qty, "uomCode": uom}
    if damaged is not None:
        b["damagedQty"] = damaged
    return b


# ----------------------------------------------------------------------------------------------- 1 scope and roles
scope = [
    req("NEG No token", "GET", P, None, None,
        [st(401), err("AUTHENTICATION_REQUIRED"),
         'pm.test("RFC 9457 problem+json", () => pm.expect(pm.response.headers.get("Content-Type")).to.include("application/problem+json"));']),
    req("Who am I: buyer (capabilities)", "GET", "/api/v1/me", "tBuyer", None,
        [st(200), J, eq("j.tenantId", ACME), eq("j.scope", "OWN_TENANT"),
         ok('["BUY","APPROVE"].every(c => j.capabilities.includes(c))', "buyer may BUY and APPROVE (stage 1)"),
         ok('!j.capabilities.includes("APPROVE_HIGH_VALUE") && !j.capabilities.includes("APPROVE_CANCELLATION") && !j.capabilities.includes("RECEIVE")',
            "but not high-value approval, cancellations or receiving")]),
    req("Who am I: procurement manager", "GET", "/api/v1/me", "tMgr", None,
        [st(200), J, ok('["SETUP_EDIT","SETUP_APPROVE","BUY","APPROVE","APPROVE_HIGH_VALUE","APPROVE_CANCELLATION","HOLD"].every(c => j.capabilities.includes(c))',
                        "manager: setup, buy, both stages, cancellations, holds")]),
    req("Who am I: receiver", "GET", "/api/v1/me", "tRecv", None,
        [st(200), J, ok('j.capabilities.includes("RECEIVE") && !j.capabilities.includes("BUY")', "receiver may RECEIVE only")]),
    neg("viewer cannot create (security filter)", "POST", P, "tViewer", 403, "ACCESS_DENIED", order(A, [line(600)]), idem="po-v-" + R),
    neg("finance analyst cannot buy", "POST", P, "tFin", 403, "BUY_ROLE_REQUIRED", order(A, [line(600)]), idem="po-f-" + R),
    neg("platform admin: no orders in the template", "POST", P, "tPAdmin", 422, "NO_ORDERS_IN_TEMPLATE", order(A, [line(600)]), idem="po-pa-" + R),
    neg("platform admin may read ACME but never buy for it", "POST", P, "tPAdmin", 403, "TENANT_DATA_OWNED_BY_TENANT", order(A, [line(600)]),
        idem="po-pa2-" + R, tenant=ACME),
    req("platform support reads ACME orders", "GET", P + "?size=5", "tPSupport", None,
        [st(200), J, ok("j.totalElements >= 2", "ACME has the demo orders")], tenant=ACME),
    neg("ACME user names GLOBEX", "GET", P, "tBuyer", 403, "TENANT_SCOPE_VIOLATION", tenant=GLOBEX),
    neg("INITECH has no purchasing yet", "GET", P, "tInitech", 403, "TENANT_NOT_PROVISIONED"),
    neg("GLOBEX cannot see ACME's demo order", "GET", P + "/PO-DEMO-0002", "tGlobex", 404, "RESOURCE_NOT_FOUND"),
    neg("creating needs an Idempotency-Key", "POST", P, "tBuyer", 428, "IDEMPOTENCY_KEY_REQUIRED", order(A, [line(600)])),
    neg("bean validation: negative quantity", "POST", P, "tBuyer", 400, "VALIDATION_FAILED", order(A, [line(-1)]), idem="po-val-" + R),
]

# ----------------------------------------------------------------------------------------------- 2 seeded
seeded = [
    req("Demo order PO-DEMO-0002 (issued, seeded)", "GET", P + "/PO-DEMO-0002", "tViewer", None,
        [st(200), J, eq("j.status", "ISSUED"), eq("j.supplierCode", "SUP-PRAIRIE"), num("j.lines.length", 1),
         eq("j.lines[0].uomCode", "CS12"), num("j.grandTotal", 3270), num("j.revisions.length", 1),
         ok('pm.response.headers.get("ETag") !== undefined', "ETag header")]),
    req("Its revision 1 still matches its hash", "GET", P + "/PO-DEMO-0002/revisions/1", "tViewer", None,
        [st(200), J, eq("j.reason", "ORIGINAL"), ok("j.sha256Verified", "sha256Verified"), eq("j.order.poNumber", "PO-DEMO-0002")]),
    req("Expected receipts at DC-CHI include it", "GET", "/api/v1/expected-receipts?facility=DC-CHI&size=100", "tRecv", None,
        [st(200), J, ok('j.content.some(e => e.poNumber === "PO-DEMO-0002" && Number(e.openQty) > 0 && Number(e.openBaseQty) === Number(e.openQty) * 12)',
                        "PO-DEMO-0002 open, base units = cases x 12")]),
    req("Orders with an item on a line (item=)", "GET", P + "?item=milk-whole-1l&supplier=SUP-PRAIRIE&size=100", "tViewer", None,
        [st(200), J, ok('j.content.some(o => o.poNumber === "PO-DEMO-0002")', "PO-DEMO-0002 has MILK-WHOLE-1L")]),
    req("The search text finds items too (q=)", "GET", P + "?q=milk-whole&supplier=SUP-PRAIRIE&size=100", "tViewer", None,
        [st(200), J, ok('j.content.some(o => o.poNumber === "PO-DEMO-0002")', "found by a part of the item code")]),
    req("The item search shows drafts, which expected receipts do not", "GET", P + "?item=COLA-330-CAN&status=DRAFT&size=100", "tViewer", None,
        [st(200), J, ok('j.content.some(o => o.poNumber === "PO-DEMO-0001") && j.content.every(o => o.status === "DRAFT")', "PO-DEMO-0001 is a draft for it")]),
    req("The item's quantities come with the search: no need to open each order", "GET", P + "?item=COLA-330-CAN&status=DRAFT&size=100", "tViewer", None,
        [st(200), J, ok("j.content.every(o => o.itemDeliveries.length > 0 && o.itemDeliveries.every(d => d.itemCode === 'COLA-330-CAN'))", "deliveries of that item only"),
         ok("j.itemTotals.every(t => t.status === 'DRAFT')", "totals of the drafts only"),
         "const open = j.content.flatMap(o => o.itemDeliveries).reduce((a, d) => a + Number(d.openBaseQty), 0);",
         ok("j.totalPages > 1 || Math.abs(j.itemTotals.reduce((a, t) => a + Number(t.openBaseQty), 0) - open) < 0.001", "the total is the sum of the deliveries"),
         setv("draftOpen", "String(j.itemTotals.reduce((a, t) => a + Number(t.openBaseQty), 0))")]),
    req("The item totals cover all pages, not the page", "GET", P + "?item=COLA-330-CAN&status=DRAFT&size=1", "tViewer", None,
        [st(200), J, num("j.content.length", 1),
         ok("Math.abs(j.itemTotals.reduce((a, t) => a + Number(t.openBaseQty), 0) - Number(pm.collectionVariables.get('draftOpen'))) < 0.001", "same totals")]),
    req("A finished order has nothing open", "GET", P + "?item=COLA-330-CAN&status=CANCELLED&size=5", "tViewer", None,
        [st(200), J, ok("j.itemTotals.every(t => Number(t.openBaseQty) === 0)", "0 open")]),
    req("Without an item there are no item totals", "GET", P + "?size=1", "tViewer", None,
        [st(200), J, num("j.itemTotals.length", 0), ok("!('itemDeliveries' in j.content[0])", "no deliveries on the row")]),
    req("No order has an unknown item", "GET", P + "?item=NO-SUCH-ITEM", "tViewer", None, [st(200), J, num("j.totalElements", 0), num("j.itemTotals.length", 0)]),
    req("Expected receipts of one item, with the total", "GET", "/api/v1/expected-receipts?facility=DC-CHI&item=COLA-330-CAN&size=100", "tRecv", None,
        [st(200), J, ok('j.content.length > 0 && j.content.every(e => e.itemCode === "COLA-330-CAN")', "only that item"),
         num("j.totalPages", 1), num("j.totals.length", 1), ok("j.totals[0].deliveries === j.totalElements", "every delivery counted"),
         ok("Number(j.totals[0].openBaseQty) === j.content.reduce((a, e) => a + Number(e.openBaseQty), 0)", "the total is the sum of the rows"),
         'pm.variables.set("colaOpen", String(j.totals[0].openBaseQty));']),
    req("The total covers all pages, not the page", "GET", "/api/v1/expected-receipts?facility=DC-CHI&item=COLA-330-CAN&size=1", "tRecv", None,
        [st(200), J, num("j.content.length", 1), ok('Number(j.totals[0].openBaseQty) === Number(pm.variables.get("colaOpen"))', "same total with one row per page"),
         ok("j.totals[0].deliveries === j.totalElements", "every delivery counted")]),
    req("Nothing expected of an unknown item", "GET", "/api/v1/expected-receipts?item=NO-SUCH-ITEM", "tRecv", None,
        [st(200), J, num("j.totalElements", 0), num("j.totals.length", 0)]),
    req("Demo draft PO-DEMO-0001", "GET", P + "/PO-DEMO-0001", "tBuyer", None,
        [st(200), J, eq("j.status", "DRAFT"), num("j.lines[0].unitPrice", 9.2), num("j.lines[0].contractUnitPrice", 9.2)]),
    req("Order types of ACME (template copy)", "GET", "/api/v1/purchase-order-types?status=ACTIVE&size=50", "tViewer", None,
        [st(200), J, ok('["STANDARD","REPLENISHMENT","SPOT","SAMPLE"].every(c => j.content.some(t => t.code === c))', "the four platform types")]),
    req("Dashboard", "GET", "/api/v1/dashboard", "tViewer", None,
        [st(200), J, ok('["ordersByStatus","valuePendingApproval","valueOpen","awaitingMyApproval","overdueDeliveries","openDiscrepancies","activeHolds","pendingCancellations"].every(k => k in j)',
                        "every dashboard figure"), ok("j.ordersByStatus.ISSUED >= 1", "at least one ISSUED order")]),
    neg("unknown order", "GET", P + "/PO-NOPE", "tBuyer", 404, "RESOURCE_NOT_FOUND"),
]

# ----------------------------------------------------------------------------------------------- 3 create and edit
create = [
    neg("unknown supplier", "POST", P, "tBuyer", 422, "INVALID_REFERENCE", order(A, [line(600)], supplier="SUP-NOPE"), idem="po-c1-" + R),
    neg("site of another supplier", "POST", P, "tBuyer", 422, "UNKNOWN_SUPPLIER_SITE", order(A, [line(600)], site="NWK-DC"), idem="po-c2-" + R),
    neg("SKU of another supplier", "POST", P, "tBuyer", 422, "SUPPLIER_ITEM_MISMATCH", order(A, [line(10, sku="ABP-330-PAL", uom="PL2400")]),
        idem="po-c3-" + R),
    neg("unit other than the purchase unit", "POST", P, "tBuyer", 422, "PURCHASE_UNIT_MISMATCH", order(A, [line(600, uom="EA")]), idem="po-c4-" + R),
    neg("delivery before the order date", "POST", P, "tBuyer", 422, "DELIVERY_BEFORE_ORDER", order(A, [line(600, date="{{yesterday}}")]),
        idem="po-c5-" + R),
    neg("unknown currency", "POST", P, "tBuyer", 422, "INVALID_REFERENCE", order(A, [line(600)], currency="XXX"), idem="po-c6-" + R),
    neg("duplicate line number", "POST", P, "tBuyer", 422, "DUPLICATE_LINE_NUMBER", order(A, [line(600, n=1), line(100, n=1)]), idem="po-c7-" + R),
    req("Buyer creates " + A + " (contract price, supplier payment term)", "POST", P, "tBuyer", order(A, [line(600)]),
        [st(201), J, eq("j.poNumber", A), eq("j.status", "DRAFT"), num("j.revision", 1), num("j.lines[0].unitPrice", 9.2),
         eq("j.paymentTermCode", "NET30"), num("j.lines[0].baseUnitsPerUom", 24), num("j.grandTotal", 5520),
         eq('pm.response.headers.get("Idempotent-Replayed")', "false"), setv("etagA", 'pm.response.headers.get("ETag")'),
         ok('j.history.length === 1 && j.history[0].to === "DRAFT"', "history: created as DRAFT")], idem="po-a-" + R),
    req("Same request again: idempotent replay", "POST", P, "tBuyer", order(A, [line(600)]),
        [st(201), J, eq("j.poNumber", A), eq('pm.response.headers.get("Idempotent-Replayed")', "true")], idem="po-a-" + R),
    neg("same key, different body", "POST", P, "tBuyer", 422, "IDEMPOTENCY_KEY_REUSED", order(A, [line(700)]), idem="po-a-" + R),
    neg("order number taken", "POST", P, "tBuyer", 409, "PO_NUMBER_EXISTS", order(A, [line(600)]), idem="po-a2-" + R),
    neg("edit without If-Match", "PUT", P + "/" + A, "tBuyer", 428, "IF_MATCH_REQUIRED", order(A, [line(700)])),
    neg("edit with a stale If-Match", "PUT", P + "/" + A, "tBuyer", 412, "VERSION_MISMATCH", order(A, [line(700)]), ifmatch='"999"'),
    req("Edit the draft: 700 cases and 8 % sales tax", "PUT", P + "/" + A, "tBuyer",
        order(A, [line(700, taxes=[{"taxCode": "SALES", "jurisdictionCode": "US-IL", "rate": 0.08}])]),
        [st(200), J, num("j.lines[0].orderedQty", 700), num("j.subtotal", 6440), num("j.taxTotal", 515.2), num("j.grandTotal", 6955.2),
         setv("etagA", 'pm.response.headers.get("ETag")')], ifmatch="{{etagA}}"),
    neg("the number cannot change", "PUT", P + "/" + A, "tBuyer", 422, "PO_NUMBER_IMMUTABLE", order("PM-OTHER-" + R, [line(700)]), ifmatch="{{etagA}}"),
]

# ----------------------------------------------------------------------------------------------- 4 approval (one stage), issue, acknowledge
flow = [
    act("Buyer submits " + A, A, "submit", "tBuyer", tests=[eq("j.status", "PENDING_APPROVAL"), num("j.approvals.length", 1), eq("j.approvals[0].decision", "PENDING")]),
    neg("buyer cannot approve their own order", "POST", P + "/" + A + "/approve", "tBuyer", 403, "FOUR_EYES_REQUIRED"),
    neg("viewer cannot approve", "POST", P + "/" + A + "/approve", "tViewer", 403, "ACCESS_DENIED"),
    neg("finance analyst cannot approve", "POST", P + "/" + A + "/approve", "tFin", 403, "APPROVE_ROLE_REQUIRED"),
    req("It waits for the second buyer", "GET", P + "/awaiting-my-approval", "tBuyer2", None,
        [st(200), J, ok('j.some(o => o.poNumber === pm.variables.replaceIn("' + A + '") && o.stage === 1)', A + " stage 1 for buyer2")]),
    req("...but not for its own buyer", "GET", P + "/awaiting-my-approval", "tBuyer", None,
        [st(200), J, ok('!j.some(o => o.poNumber === pm.variables.replaceIn("' + A + '"))', "not listed for the buyer")]),
    neg("reject needs a comment", "POST", P + "/" + A + "/reject", "tBuyer2", 422, "COMMENT_REQUIRED"),
    act("Second buyer rejects", A, "reject", "tBuyer2", comment="Use the 2000-case price break",
        tests=[eq("j.status", "DRAFT"), eq("j.approvals[0].decision", "REJECTED"), ok('j.history.some(h => h.reason === "REJECTED")', "history: REJECTED")]),
    act("Buyer submits again (new revision)", A, "submit", "tBuyer", tests=[eq("j.status", "PENDING_APPROVAL"), num("j.revision", 2)]),
    act("Second buyer approves", A, "approve", "tBuyer2", comment="ok", tests=[eq("j.status", "APPROVED")]),
    req("Read the approved order (current version)", "GET", P + "/" + A, "tBuyer", None,
        [st(200), J, eq("j.status", "APPROVED"), setv("etagA", 'pm.response.headers.get("ETag")')]),
    neg("an approved order is not edited (change it instead)", "PUT", P + "/" + A, "tBuyer", 409, "INVALID_TRANSITION", order(A, [line(700)]),
        ifmatch="{{etagA}}"),
    act("Buyer issues it to the supplier", A, "issue", "tBuyer",
        tests=[eq("j.status", "ISSUED"), num("j.revisions.length", 1), eq("j.revisions[0].reason", "ORIGINAL"), num("j.revisions[0].revision", 2)]),
    req("What the supplier received (revision 2)", "GET", P + "/" + A + "/revisions/2", "tViewer", None,
        [st(200), J, ok("j.sha256Verified", "hash verified"), eq("j.order.status", "ISSUED"), num("j.order.grandTotal", 6955.2)]),
    req("Supplier accepts, confirms delivery +25 days", "POST", P + "/" + A + "/acknowledgments", "tBuyer",
        {"ackReference": "SO-" + R, "status": "ACCEPTED", "lines": [{"lineNumber": 1, "acceptedQty": 700, "proposedDeliveryDate": "{{d25}}"}]},
        [st(200), J, eq("j.status", "ACKNOWLEDGED"), eq("j.lines[0].schedules[0].confirmedDeliveryDate", "{{d25}}"),
         eq("j.acknowledgments[0].sourceSystem", "SUPPLIER-PORTAL")], headers={"X-Source-System": "supplier-portal"}),
    neg("the same acknowledgment twice", "POST", P + "/" + A + "/acknowledgments", "tBuyer", 409, "ACK_ALREADY_RECORDED",
        {"ackReference": "SO-" + R, "status": "ACCEPTED"}, headers={"X-Source-System": "supplier-portal"}),
    neg("acknowledging more than ordered", "POST", P + "/" + A + "/acknowledgments", "tBuyer", 422, "ACK_QUANTITY_EXCEEDS_LINE",
        {"ackReference": "SO2-" + R, "status": "PARTIAL", "lines": [{"lineNumber": 1, "acceptedQty": 800}]}),
    req("Receiving expects it on the confirmed date", "GET", "/api/v1/expected-receipts?facility=DC-CHI&from={{d25}}&to={{d25}}&size=100", "tRecv", None,
        [st(200), J, ok('j.content.some(e => e.poNumber === pm.variables.replaceIn("' + A + '") && e.confirmed && Number(e.openQty) === 700 && Number(e.openBaseQty) === 16800)',
                        A + ": 700 cases = 16800 cans, confirmed")]),
]

# ----------------------------------------------------------------------------------------------- 5 receipts, holds, discrepancies, close
RP = P + "/" + A + "/receipts"
receiving = [
    neg("a buyer does not receive", "POST", RP, "tBuyer", 403, "RECEIVE_ROLE_REQUIRED", receipt("rc1", 300)),
    neg("receipt in another unit", "POST", RP, "tRecv", 422, "RECEIPT_UNIT_MISMATCH", receipt("rc1", 300, uom="EA")),
    req("Receive 300 cases", "POST", RP, "tRecv", receipt("rc1", 300),
        [st(201), J, eq("j.status", "PARTIALLY_RECEIVED"), num("j.lines[0].receivedQty", 300), num("j.lines[0].openQty", 400),
         eq("j.lines[0].schedules[0].status", "PARTIAL")]),
    req("The same receipt line again counts once", "POST", RP, "tRecv", receipt("rc1", 300),
        [st(200), J, eq('pm.response.headers.get("Idempotent-Replayed")', "true"), num("j.lines[0].receivedQty", 300)]),
    neg("same receipt line, other quantity", "POST", RP, "tRecv", 422, "RECEIPT_REF_REUSED", receipt("rc1", 310)),
    neg("beyond the 5 % over-receipt tolerance (STANDARD refuses)", "POST", RP, "tRecv", 422, "OVER_RECEIPT_NOT_ALLOWED", receipt("rc2", 450)),
    req("Receive 380, 5 of them damaged", "POST", RP, "tRecv", receipt("rc3", 380, damaged=5),
        [st(201), J, num("j.lines[0].receivedQty", 680), eq("j.status", "PARTIALLY_RECEIVED"),
         ok('j.discrepancies.some(d => d.type === "DAMAGE" && Number(d.quantity) === 5 && d.resolution === "OPEN")', "DAMAGE discrepancy opened"),
         "pm.collectionVariables.set('damageId', j.discrepancies.find(d => d.type === 'DAMAGE').id);"]),
    neg("reversing more than was received", "POST", RP, "tRecv", 422, "RECEIPT_REVERSAL_TOO_LARGE", receipt("rc4", 1000, movement="REVERSAL")),
    req("Reverse 100 booked by mistake", "POST", RP, "tRecv", receipt("rc4", 100, movement="REVERSAL"),
        [st(201), J, num("j.lines[0].receivedQty", 580), num("j.lines[0].openQty", 120)]),
    neg("close: 120 still open, more than the 5 % tolerance", "POST", P + "/" + A + "/close", "tBuyer", 422, "ORDER_NOT_FULLY_RECEIVED"),
    neg("a buyer does not place holds", "POST", P + "/" + A + "/holds", "tBuyer", 403, "HOLD_ROLE_REQUIRED", {"holdType": "FINANCE", "reasonCode": "X"}),
    req("Finance places a FINANCE hold", "POST", P + "/" + A + "/holds", "tFin", {"holdType": "FINANCE", "reasonCode": "INVOICE_DISPUTE"},
        [st(200), J, ok('j.holds.some(h => h.active && h.holdType === "FINANCE")', "active FINANCE hold"),
         "pm.collectionVariables.set('holdId', j.holds.find(h => h.active).id);"]),
    neg("the same hold twice", "POST", P + "/" + A + "/holds", "tFin", 409, "HOLD_ALREADY_ACTIVE", {"holdType": "FINANCE", "reasonCode": "AGAIN"}),
    neg("no receipts while on hold", "POST", RP, "tRecv", 422, "ORDER_ON_HOLD", receipt("rc5", 90)),
    req("Finance releases the hold", "POST", P + "/" + A + "/holds/{{holdId}}/release", "tFin", {"comment": "settled"},
        [st(200), J, ok("!j.holds.some(h => h.active)", "no active hold")]),
    req("Receive 90 more (30 short, within tolerance)", "POST", RP, "tRecv", receipt("rc5", 90),
        [st(201), J, num("j.lines[0].receivedQty", 670), num("j.lines[0].openQty", 30)]),
    req("Open discrepancies", "GET", "/api/v1/discrepancies?status=OPEN&size=100", "tBuyer", None,
        [st(200), J, ok('j.content.some(d => d.poNumber === pm.variables.replaceIn("' + A + '") && d.type === "DAMAGE")', "the DAMAGE of " + A)]),
    neg("resolving needs a note", "POST", "/api/v1/discrepancies/{{damageId}}/resolve", "tBuyer", 422, "NOTE_REQUIRED", {"resolution": "RESOLVED"}),
    req("Buyer investigates", "POST", "/api/v1/discrepancies/{{damageId}}/resolve", "tBuyer", {"resolution": "INVESTIGATING"},
        [st(200), J, eq("j.resolution", "INVESTIGATING")]),
    req("...and resolves it (credit note)", "POST", "/api/v1/discrepancies/{{damageId}}/resolve", "tBuyer",
        {"resolution": "RESOLVED", "note": "Credit note CN-" + R}, [st(200), J, eq("j.resolution", "RESOLVED")]),
    neg("a resolved discrepancy stays closed", "POST", "/api/v1/discrepancies/{{damageId}}/resolve", "tBuyer", 409, "DISCREPANCY_CLOSED",
        {"resolution": "WAIVED", "note": "x"}),
    act("Buyer closes the order short", A, "close", "tBuyer",
        tests=[eq("j.status", "CLOSED"), ok('j.history.some(h => h.reason === "CLOSED_SHORT")', "closed short"),
               ok('j.discrepancies.some(d => d.type === "SHORTAGE" && Number(d.quantity) === 30 && d.resolution === "WAIVED")', "30 SHORTAGE waived"),
               eq("j.lines[0].status", "CLOSED")]),
    neg("nothing is received on a closed order", "POST", RP, "tRecv", 409, "ORDER_NOT_RECEIVABLE", receipt("rc6", 1)),
]

# ----------------------------------------------------------------------------------------------- 6 two stages, change, cancellations
twostage = [
    req("Buyer creates " + B + ": 3000 cases at the 2000+ break (8.85)", "POST", P, "tBuyer", order(B, [line(3000)]),
        [st(201), J, num("j.lines[0].unitPrice", 8.85), num("j.grandTotal", 26550)], idem="po-b-" + R),
    act("Submit: above the 25000 threshold, two stages", B, "submit", "tBuyer", tests=[num("j.approvals.length", 2)]),
    act("Manager approves stage 1", B, "approve", "tMgr", comment="stage 1",
        tests=[eq("j.status", "PENDING_APPROVAL"), eq("j.approvals[0].decision", "APPROVED"), eq("j.approvals[1].decision", "PENDING")]),
    neg("the same manager cannot approve stage 2", "POST", P + "/" + B + "/approve", "tMgr", 403, "FOUR_EYES_REQUIRED"),
    neg("a buyer cannot approve stage 2", "POST", P + "/" + B + "/approve", "tBuyer2", 403, "HIGH_VALUE_APPROVER_REQUIRED"),
    req("Stage 2 waits for the second manager only", "GET", P + "/awaiting-my-approval", "tMgr2", None,
        [st(200), J, ok('j.some(o => o.poNumber === pm.variables.replaceIn("' + B + '") && o.stage === 2)', B + " stage 2")]),
    act("Second manager approves stage 2", B, "approve", "tMgr2", comment="stage 2", tests=[eq("j.status", "APPROVED")]),
    act("Buyer issues " + B, B, "issue", "tBuyer", tests=[eq("j.status", "ISSUED")]),
    neg("a change needs something to change", "POST", P + "/" + B + "/changes", "tBuyer", 422, "NOTHING_TO_CHANGE", {"reasonCode": "X", "lines": []}),
    req("Change: 2000 cases instead of 3000 (new revision, approval again)", "POST", P + "/" + B + "/changes", "tBuyer",
        {"reasonCode": "VOLUME", "comment": "forecast down", "lines": [{"lineNumber": 1, "quantity": 2000}]},
        [st(200), J, eq("j.status", "PENDING_APPROVAL"), num("j.revision", 2), num("j.grandTotal", 17700),
         ok("j.approvals.filter(a => a.revision === 2).length === 1", "17700 is below the threshold: one stage")]),
    act("Second buyer approves the change", B, "approve", "tBuyer2", tests=[eq("j.status", "APPROVED")]),
    act("Buyer issues revision 2", B, "issue", "tBuyer",
        tests=[eq("j.status", "ISSUED"), num("j.revisions.length", 2), eq("j.revisions[1].reason", "CHANGE"),
               ok('j.history.some(h => h.reason === "REISSUED")', "history: REISSUED")]),
    req("Buyer asks to cancel 500 cases", "POST", P + "/" + B + "/cancellation-requests", "tBuyer",
        {"lineNumber": 1, "quantity": 500, "reasonCode": "OVERSTOCK"},
        [st(201), J, eq("j.status", "REQUESTED"), num("j.requestedQty", 500), setv("pcr", "j.requestNumber")], idem="po-pcr-" + R),
    neg("asking for more than is open", "POST", P + "/" + B + "/cancellation-requests", "tBuyer", 422, "CANCEL_MORE_THAN_OPEN",
        {"lineNumber": 1, "quantity": 1600, "reasonCode": "OVERSTOCK"}, idem="po-pcr2-" + R),
    neg("a buyer cannot approve cancellations", "POST", "/api/v1/cancellation-requests/{{pcr}}/approve", "tBuyer2", 403,
        "APPROVE_CANCELLATION_ROLE_REQUIRED"),
    neg("an issued order with nothing received cannot be closed", "POST", P + "/" + B + "/close", "tBuyer", 409, "INVALID_TRANSITION"),
    req("Manager approves and applies it", "POST", "/api/v1/cancellation-requests/{{pcr}}/approve", "tMgr", {"comment": "ok"},
        [st(200), J, num("j.lines[0].cancelledQty", 500), num("j.lines[0].openQty", 1500), num("j.grandTotal", 13275)]),
    req("Cancellation requests: APPLIED", "GET", "/api/v1/cancellation-requests?status=APPLIED&size=100", "tMgr", None,
        [st(200), J, ok('j.content.some(c => c.requestNumber === pm.collectionVariables.get("pcr") && Number(c.approvedQty) === 500)', "applied 500")]),
    neg("cancelling needs a comment", "POST", P + "/" + B + "/cancel", "tBuyer", 422, "COMMENT_REQUIRED"),
    act("Buyer cancels the rest of " + B, B, "cancel", "tBuyer", comment="Supplier capacity issue",
        tests=[eq("j.status", "CANCELLED"), eq("j.lines[0].status", "CANCELLED"), num("j.grandTotal", 0)]),
]

# ----------------------------------------------------------------------------------------------- 7 types without approval, supplier readiness, sourcing rules
other = [
    req("SAMPLE order " + C, "POST", P, "tBuyer", order(C, [line(100)], type_="SAMPLE"), [st(201)], idem="po-c-" + R),
    act("A SAMPLE needs no approval", C, "submit", "tBuyer",
        tests=[eq("j.status", "APPROVED"), num("j.approvals.length", 0), ok('j.history.some(h => h.reason === "NO_APPROVAL_REQUIRED")', "NO_APPROVAL_REQUIRED")]),
    act("Cancel it", C, "cancel", "tBuyer", comment="test", tests=[eq("j.status", "CANCELLED")]),
    req("SPOT order " + D + " from SUP-MIDCHEM (qualification SUSPENDED)", "POST", P, "tBuyer",
        order(D, [line(50, item="CLEANER-500ML", sku="MC-CLN500-12", uom="CS12", price=20)], type_="SPOT", supplier="SUP-MIDCHEM", site="JOL-PLANT"),
        [st(201)], idem="po-d-" + R),
    neg("cannot be submitted: the supplier may not be ordered from", "POST", P + "/" + D + "/submit", "tBuyer", 422, "SUPPLIER_CANNOT_ORDER"),
    act("Cancel it", D, "cancel", "tBuyer", comment="test", tests=[eq("j.status", "CANCELLED")]),
    req(E + ": 55 cases at a quoted price (below the minimum, not a multiple)", "POST", P, "tBuyer", order(E, [line(55, price=9.6)]),
        [st(201)], idem="po-e-" + R),
    req("NEG submit lists both sourcing problems", "POST", P + "/" + E + "/submit", "tBuyer", None,
        [st(422), err("ORDER_NOT_ORDERABLE"), J, ok('j.detail.includes("minimum order") && j.detail.includes("multiple of 10")', "minimum and multiple named")]),
    act("Cancel it", E, "cancel", "tBuyer", comment="test", tests=[eq("j.status", "CANCELLED")]),
    req("Orders of this run", "GET", P + "?q=PM-" + R + "&size=50", "tViewer", None,
        [st(200), J, num("j.totalElements", 5), ok('j.content.filter(o => o.status === "CANCELLED").length === 4', "4 cancelled, 1 closed")]),
]

# ----------------------------------------------------------------------------------------------- 8 setup and template
TPL = "PM" + R
template = [
    neg("a threshold needs approval", "POST", "/api/v1/purchase-order-types", "tSteward", 422, "THRESHOLD_WITHOUT_APPROVAL",
        {"code": "X" + R, "name": "x", "requiresApproval": False, "approvalThreshold": 100, "allowOverReceipt": False, "overReceiptPct": 0, "underReceiptPct": 0},
        idem="po-t0-" + R),
    neg("platform support cannot edit the template", "POST", "/api/v1/purchase-order-types", "tPSupport", 403, "ACCESS_DENIED",
        {"code": TPL, "name": "x", "requiresApproval": True, "allowOverReceipt": False, "overReceiptPct": 0, "underReceiptPct": 0}, idem="po-t1-" + R),
    req("Platform steward drafts template type " + TPL, "POST", "/api/v1/purchase-order-types", "tPStew",
        {"code": TPL, "name": "Capital expenditure " + R, "requiresApproval": True, "approvalThreshold": 10000, "allowOverReceipt": False,
         "overReceiptPct": 0, "underReceiptPct": 0},
        [st(201), J, eq("j.status", "DRAFT"), setv("tplEtag", 'pm.response.headers.get("ETag")')], idem="po-t2-" + R),
    neg("a steward cannot approve (approver role needed)", "POST", "/api/v1/purchase-order-types/" + TPL + "/approve", "tPStew", 403, "APPROVER_ROLE_REQUIRED",
        {"comment": "x"}, ifmatch="{{tplEtag}}"),
    req("Platform approver approves it", "POST", "/api/v1/purchase-order-types/" + TPL + "/approve", "tPAppr", {"comment": "ok"},
        [st(200), J, eq("j.status", "ACTIVE")], ifmatch="{{tplEtag}}"),
    neg("a tenant cannot apply the template", "POST", "/api/v1/tenants/" + GLOBEX + "/apply-template", "tAdmin", 403, "PLATFORM_ADMIN_REQUIRED", None),
    req("Platform admin applies the template to GLOBEX", "POST", "/api/v1/tenants/" + GLOBEX + "/apply-template", "tPAdmin", None,
        [st(200), J, ok("j.purchase_order_type >= 1", "the new type copied")]),
    req("GLOBEX has it now", "GET", "/api/v1/purchase-order-types/" + TPL, "tGlobex", None, [st(200), J, eq("j.code", TPL), num("j.approvalThreshold", 10000)]),
    req("Tenants with order counts (platform admin)", "GET", "/api/v1/tenants", "tPAdmin", None,
        [st(200), J, "const list = Array.isArray(j) ? j : j.content;",
         ok('list.some(t => t.tenantCode === "ACME" && t.activeCounts["purchase-orders"] >= 2)', "ACME has orders")]),
]

# ----------------------------------------------------------------------------------------------- 9 audit
WANTED = ["PurchaseOrderCreated", "PurchaseOrderUpdated", "PurchaseOrderSubmitted", "PurchaseOrderRejected", "PurchaseOrderApprovalRecorded",
          "PurchaseOrderApproved", "PurchaseOrderIssued", "PurchaseOrderAcknowledged", "PurchaseOrderReceiptRecorded", "PurchaseOrderHoldPlaced",
          "PurchaseOrderHoldReleased", "PurchaseOrderDiscrepancyUpdated", "PurchaseOrderClosed", "PurchaseOrderChanged",
          "PurchaseOrderCancellationRequested", "PurchaseOrderLineCancelled", "PurchaseOrderCancelled"]
audit = [
    req("Order changes are audit evidence (polls audit-service)", "GET",
        "/api/v1/audit-events?sourceService=purchase-order-service&category=BUSINESS&size=200", "tAuditReader", None,
        [st(200), "const types = (pm.response.json().content || []).map(i => i.eventType);",
         "const wanted = " + json.dumps(WANTED) + ";",
         "const missing = wanted.filter(w => !types.includes(w));",
         "const polls = Number(pm.collectionVariables.get('auditPolls') || 0);",
         "if (missing.length && polls < 15) { pm.collectionVariables.set('auditPolls', polls + 1); const until = Date.now() + 1000; while (Date.now() < until) {} pm.execution.setNextRequest(pm.info.requestName); return; }",
         "pm.collectionVariables.set('auditPolls', 0);",
         "pm.test('in the audit trail: ' + wanted.join(', '), () => pm.expect(missing).to.eql([]));"], base="{{auditUrl}}"),
    req("Template application is configuration evidence", "GET",
        "/api/v1/audit-events?sourceService=purchase-order-service&category=CONFIGURATION&size=200", "tAuditReader", None,
        [st(200), "const types = (pm.response.json().content || []).map(i => i.eventType);",
         "const polls = Number(pm.collectionVariables.get('auditPolls') || 0);",
         "if (!types.includes('PurchaseOrderTemplateApplied') && polls < 15) { pm.collectionVariables.set('auditPolls', polls + 1); const until = Date.now() + 1000; while (Date.now() < until) {} pm.execution.setNextRequest(pm.info.requestName); return; }",
         "pm.collectionVariables.set('auditPolls', 0);",
         "pm.test('PurchaseOrderTemplateApplied recorded', () => pm.expect(types).to.include('PurchaseOrderTemplateApplied'));"], base="{{auditUrl}}"),
]

folders = [("0 Tokens", tokens), ("1 Tenant scope & roles", scope), ("2 Read models (seeded orders)", seeded),
           ("3 Create and edit a draft", create), ("4 Approval, issue, acknowledgment", flow), ("5 Receipts, holds, discrepancies, close", receiving),
           ("6 Two-stage approval, change, cancellations", twostage), ("7 No-approval types, supplier readiness, sourcing", other),
           ("8 Order types and the platform template", template), ("9 Audit evidence", audit)]

coll = {"info": {"name": "purchase-order-service",
                 "description": "Rollingstone SCM purchase orders: tenant scope and roles; the seeded orders (revision hash, expected receipts); a draft created "
                                "against supplier sourcing and contract prices (idempotent, ETag-guarded edits); one-stage approval with four eyes, rejection and "
                                "re-submission, issue as a hashed revision, supplier acknowledgment; receipts with tolerances, replays, reversals, holds and "
                                "discrepancies, closing short; two-stage approval above the type threshold, a change that is approved and issued again, a line "
                                "cancellation decided by a manager; types without approval and supplier readiness; template propagation; audit evidence. "
                                "Run with tools/api-testing/run-purchase-order-service.sh (secrets from infrastructure/.env).",
                 "schema": "https://schema.getpostman.com/json/collection/v2.1.0/collection.json"},
        "item": [{"name": n, "item": items} for n, items in folders],
        "variable": [{"key": "runId", "value": ""}]}

env = {"name": "purchase-order-service local", "values": [
    {"key": "baseUrl", "value": "http://localhost:7112", "enabled": True},
    {"key": "auditUrl", "value": "http://localhost:7102", "enabled": True},
    {"key": "tokenUrl", "value": "http://localhost:8080/realms/rollingstone-scm/protocol/openid-connect/token", "enabled": True}]
    + [{"key": t[3], "value": "", "type": "secret", "enabled": True} for t in TOKENS]
    + [{"key": "auditSecurityAdminSecret", "value": "", "type": "secret", "enabled": True}]}

os.makedirs(OUT, exist_ok=True)
with open(os.path.join(OUT, "purchase-order-service.postman_collection.json"), "w") as f:
    json.dump(coll, f, indent=1)
    f.write("\n")
with open(os.path.join(OUT, "local.postman_environment.json"), "w") as f:
    json.dump(env, f, indent=2)
    f.write("\n")
print(sum(len(i) for _, i in folders), "requests in", len(folders), "folders")
