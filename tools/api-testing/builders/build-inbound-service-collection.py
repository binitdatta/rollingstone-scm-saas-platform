#!/usr/bin/env python3
"""Generates postman/inbound-service/ (the collection and the local environment) from this file.

Edit the requests here, not in the JSON: the JSON is overwritten.

    python3 tools/api-testing/builders/build-inbound-service-collection.py
    cd tools/api-testing && ./run-inbound-service.sh

The run buys what it receives: it creates and issues three purchase orders in purchase-order-service, then announces,
receives and puts away against them, and checks the results in purchase-order-service (received quantities) and
inventory-service (stock in the base unit at the putaway location). Building blocks as in the purchase-order builder.
Python standard library only.
"""
import json, os, re, sys

ROOT = sys.argv[1] if len(sys.argv) > 1 else os.path.abspath(os.path.join(os.path.dirname(__file__), "..", "..", ".."))
OUT = os.path.join(ROOT, "postman", "inbound-service")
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
    # Postman does not resolve {{variables}} inside scripts: wrap such JS string literals in pm.variables.replaceIn
    expr = re.sub(r'"([^"]*\{\{[^"]*)"', lambda m: 'pm.variables.replaceIn("' + m.group(1) + '")', expr)
    return f'pm.test({json.dumps(label)}, () => pm.expect({expr}).to.be.true);'


def setv(var, expr):
    return f'pm.collectionVariables.set("{var}", {expr});'


J = "const j = pm.response.json();"


def neg(name, method, path, token, code, error, body=None, **kw):
    return req("NEG " + name, method, path, token, body, [st(code), err(error)], **kw)


# ----------------------------------------------------------------------------------------------- tokens
TOKENS = [  # (label, var, client id, secret var, role, tenant, audience)
    ("ACME associate", "tAssoc", "scm-test-inb-acme-associate", "acmeAssociateSecret", "warehouse-associate", ACME, "scm-inbound-service"),
    ("ACME second associate", "tAssoc2", "scm-test-inb-acme-associate2", "acmeAssociate2Secret", "warehouse-associate", ACME, "scm-inbound-service"),
    ("ACME supervisor", "tSup", "scm-test-inb-acme-supervisor", "acmeSupervisorSecret", "warehouse-supervisor", ACME, "scm-inbound-service"),
    ("ACME warehouse manager", "tMgr", "scm-test-inb-acme-manager", "acmeManagerSecret", "warehouse-manager", ACME, "scm-inbound-service"),
    ("ACME inventory controller", "tCtl", "scm-test-inb-acme-controller", "acmeControllerSecret", "inventory-controller", ACME, "scm-inbound-service"),
    ("ACME buyer (keys ASNs)", "tBuyer", "scm-test-inb-acme-buyer", "acmeBuyerSecret", "procurement-buyer", ACME, "scm-inbound-service"),
    ("ACME tenant-admin", "tAdmin", "scm-test-inb-acme-admin", "acmeAdminSecret", "tenant-admin", ACME, "scm-inbound-service"),
    ("ACME viewer", "tViewer", "scm-test-inb-acme-viewer", "acmeViewerSecret", "tenant-viewer", ACME, "scm-inbound-service"),
    ("ACME steward", "tSteward", "scm-test-inb-acme-steward", "acmeStewardSecret", "mdm-data-steward", ACME, "scm-inbound-service"),
    ("ACME approver", "tApprover", "scm-test-inb-acme-approver", "acmeApproverSecret", "mdm-approver", ACME, "scm-inbound-service"),
    ("GLOBEX associate", "tGlobex", "scm-test-inb-globex-associate", "globexAssociateSecret", "warehouse-associate", GLOBEX, "scm-inbound-service"),
    ("INITECH viewer", "tInitech", "scm-test-inb-initech-viewer", "initechViewerSecret", "tenant-viewer", INITECH, "scm-inbound-service"),
    ("platform admin", "tPAdmin", "scm-test-inb-platform-admin", "platformAdminSecret", "platform-admin", None, "scm-inbound-service"),
    ("platform support", "tPSupport", "scm-test-inb-platform-support", "platformSupportSecret", "platform-support", None, "scm-inbound-service"),
    ("purchase-order buyer", "tPoBuyer", "scm-test-po-acme-buyer", "poBuyerSecret", "procurement-buyer", ACME, "scm-purchase-order-service"),
    ("purchase-order second buyer", "tPoBuyer2", "scm-test-po-acme-buyer2", "poBuyer2Secret", "procurement-buyer", ACME, "scm-purchase-order-service"),
    ("inventory associate (reads stock)", "tInv", "scm-test-inventory-acme-associate", "invAssociateSecret", "warehouse-associate", ACME, "scm-inventory-service"),
]

RUN_PRE = [
    "const run = Date.now().toString(36).toUpperCase();",
    'pm.collectionVariables.set("runId", run);',
    "const day = n => new Date(Date.now() + n * 86400000).toISOString().substring(0, 10);",
    'pm.collectionVariables.set("today", day(0));',
    'pm.collectionVariables.set("d20", day(20));',
    'pm.collectionVariables.set("d200", day(200));',
    'pm.collectionVariables.set("nowIso", new Date(Date.now() - 3600000).toISOString());',
    'pm.collectionVariables.set("in2dIso", new Date(Date.now() + 2 * 86400000).toISOString());',
    'pm.collectionVariables.set("agoIso", new Date(Date.now() - 3 * 86400000).toISOString());',
]


def token(label, var, cid, secret, role, tenant, audience, first=False):
    tests = [st(200), "const t = pm.response.json().access_token;", setv(var, "t"),
             "const claims = JSON.parse(Buffer.from(t.split('.')[1], 'base64').toString());",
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
                        "description": f"client_credentials token for `{cid}`. The secret is injected from infrastructure/.env by tools/api-testing/run-inbound-service.sh."},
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


def poll(name, path, token, cond, tests=(), base="{{baseUrl}}", tries=20):
    """GET until cond (a JS expression over j) holds, at most `tries` times one second apart, then run the tests."""
    return req(name, "GET", path, token, None,
               [st(200), J, f"const done = ({cond});", "const n = Number(pm.collectionVariables.get('polls') || 0);",
                f"if (!done && n < {tries}) {{ pm.collectionVariables.set('polls', n + 1); const until = Date.now() + 1000; while (Date.now() < until) {{}} pm.execution.setNextRequest(pm.info.requestName); return; }}",
                "pm.collectionVariables.set('polls', 0);", ok("done", "reached: " + cond)] + list(tests), base=base)


R = "{{runId}}"
PA, PB, PC = ("PI-" + R + "-" + x for x in "ABC")          # purchase orders bought for this run
ASN1, ASN2 = "ASN-" + R + "-1", "ASN-" + R + "-2"
IA, IB, IC = ("IB-" + R + "-" + x for x in "ABC")          # inbound orders
LOT = "L-" + R
PO = "/api/v1/purchase-orders"
# carton-flow lanes take mixed lots (a new lot every run); pallet-rack positions take one lot only
RCV_LOC, RES_LOC, RES_LOC2, RACK = "WH-CHI-RCV-RCV-01", "WH-CHI-PICK-A-A01-01-A", "WH-CHI-PICK-A-A01-02-A", "WH-CHI-RES-A-R01-01-1"


def po_body(number, qty, price=None):
    return {"poNumber": number, "orderTypeCode": "STANDARD", "organizationCode": "ACME-NA-PROC", "legalEntityCode": "ACME-US",
            "supplierCode": "SUP-CANCO", "supplierSiteCode": "DET-PLANT", "currencyCode": "USD", "incotermCode": "FOB", "orderDate": "{{today}}",
            "lines": [{"itemCode": "COLA-330-CAN", "supplierSku": "CC-330-24", "quantity": qty, "uomCode": "CS24", "facilityCode": "DC-CHI",
                       "deliveryDate": "{{d20}}", **({"unitPrice": price} if price else {})}]}


def buy(number, qty, price=None):
    """Create, submit, approve (second buyer: four eyes) and issue a purchase order in purchase-order-service."""
    pb = "{{poUrl}}"
    return [
        req("Buy " + number + ": " + str(qty) + " CS24 COLA-330-CAN to DC-CHI (purchase-order-service)", "POST", PO, "tPoBuyer", po_body(number, qty, price),
            [st(201)], idem="inb-po-" + number, base=pb),
        req("Submit " + number, "POST", PO + "/" + number + "/submit", "tPoBuyer", None, [st(200), J, eq("j.status", "PENDING_APPROVAL")], base=pb),
        req("Second buyer approves " + number, "POST", PO + "/" + number + "/approve", "tPoBuyer2", {"comment": "ok"}, [st(200), J, eq("j.status", "APPROVED")], base=pb),
        req("Issue " + number, "POST", PO + "/" + number + "/issue", "tPoBuyer", None, [st(200), J, eq("j.status", "ISSUED")], base=pb),
    ]


def asn_body(number, po, qty, packages=None, ref="SHIP-1", **kw):
    b = {"asnNumber": number, "supplierCode": "SUP-CANCO", "supplierSiteCode": "DET-PLANT", "facilityCode": "DC-CHI",
         "shipmentReference": ref + "-" + R, "transportMode": "TRUCK", "shippedAt": "{{nowIso}}", "expectedArrival": "{{in2dIso}}",
         "lines": [{"poNumber": po, "poLineNumber": 1, "scheduleNumber": 1, "quantity": qty, "uomCode": "CS24", "lotCode": LOT}]}
    if packages:
        b["packages"] = packages
    b.update(kw)
    return b


def rline(qty, n=1, rejected=None, loc=RCV_LOC, package=None, lpn=None):
    b = {"orderLineNumber": n, "quantity": qty, "receivingLocationCode": loc, "lotCode": LOT}
    if rejected is not None:
        b["rejectedQty"] = rejected
    if package:
        b["asnPackageCode"] = package
    if lpn:
        b["lpn"] = lpn
    return b


def post(name, path, token, body=None, code=200, tests=(), **kw):
    return req(name, "POST", path, token, body, [st(code), J] + list(tests), **kw)


A_PKGS = [{"packageCode": "P1-" + R, "packageType": "PALLET", "contents": [{"lineNumber": 1, "quantity": 400}]},
          {"packageCode": "P2-" + R, "packageType": "PALLET", "contents": [{"lineNumber": 1, "quantity": 200}]}]

# ----------------------------------------------------------------------------------------------- 1 scope and roles
scope = [
    req("NEG No token", "GET", "/api/v1/asns", None, None,
        [st(401), err("AUTHENTICATION_REQUIRED"),
         'pm.test("RFC 9457 problem+json", () => pm.expect(pm.response.headers.get("Content-Type")).to.include("application/problem+json"));']),
    req("Who am I: associate", "GET", "/api/v1/me", "tAssoc", None,
        [st(200), J, eq("j.tenantId", ACME), ok('["RECEIVE","PUTAWAY"].every(c => j.capabilities.includes(c))', "associate may RECEIVE and PUTAWAY"),
         ok('!j.capabilities.includes("SUPERVISE") && !j.capabilities.includes("ASN")', "but not SUPERVISE or key ASNs")]),
    req("Who am I: buyer", "GET", "/api/v1/me", "tBuyer", None,
        [st(200), J, ok('j.capabilities.includes("ASN") && !j.capabilities.includes("RECEIVE")', "buyer keys ASNs, does not receive")]),
    req("Who am I: supervisor", "GET", "/api/v1/me", "tSup", None,
        [st(200), J, ok('["ASN","RECEIVE","PUTAWAY","SUPERVISE"].every(c => j.capabilities.includes(c))', "supervisor does it all on the floor")]),
    neg("a viewer cannot write at all (URL rule)", "POST", "/api/v1/inbound-orders", "tViewer", 403, "ACCESS_DENIED", {"poNumber": "PO-X"}),
    neg("a buyer cannot plan receipts", "POST", "/api/v1/inbound-orders", "tBuyer", 403, "RECEIVE_ROLE_REQUIRED", {"poNumber": "PO-X"}),
    neg("an associate cannot key ASNs", "POST", "/api/v1/asns", "tAssoc", 403, "ASN_ROLE_REQUIRED", asn_body("ASN-X-" + R, "PO-X", 1)),
    neg("platform admin cannot receive for a tenant", "POST", "/api/v1/inbound-orders", "tPAdmin", 403, "TENANT_DATA_OWNED_BY_TENANT",
        {"poNumber": "PO-X"}, tenant=ACME),
    neg("a tenant user cannot point at another tenant", "GET", "/api/v1/asns", "tAssoc", 403, "TENANT_SCOPE_VIOLATION", tenant=GLOBEX),
    req("Platform support reads ACME's dashboard", "GET", "/api/v1/dashboard", "tPSupport", None,
        [st(200), J, ok('["asns","inboundOrders","openReceipts","receiptCommands","putawayTasks","openDiscrepancies"].every(k => k in j)', "dashboard sections")],
        tenant=ACME),
    neg("INITECH has no receiving (tenant not provisioned here)", "GET", "/api/v1/inbound-orders", "tInitech", 403, "TENANT_NOT_PROVISIONED"),
    req("Inbound order types (copied from the platform template)", "GET", "/api/v1/inbound-order-types", "tViewer", None,
        [st(200), J, ok('["STANDARD","ASN_REQUIRED","DIRECT"].every(c => j.content.some(t => t.code === c))', "the three platform types"),
         ok('j.content.some(t => t.code === "DIRECT" && t.putawayRequired === false)', "DIRECT needs no putaway")]),
]

# ----------------------------------------------------------------------------------------------- 2 buy
buying = buy(PA, 600) + buy(PB, 100) + buy(PC, 100)   # 100 cases: the supplier minimum

# ----------------------------------------------------------------------------------------------- 3 ASN
asn = [
    neg("ASN from the wrong supplier", "POST", "/api/v1/asns", "tBuyer", 422, "SUPPLIER_MISMATCH",
        asn_body(ASN1, PA, 600, supplierCode="SUP-PRAIRIE", supplierSiteCode="MAD-PLANT"), idem="inb-asn-n1-" + R),
    neg("ASN for a line the order does not have", "POST", "/api/v1/asns", "tBuyer", 422, "UNKNOWN_PO_LINE",
        dict(asn_body(ASN1, PA, 600), lines=[{"poNumber": PA, "poLineNumber": 9, "quantity": 1, "uomCode": "CS24"}]), idem="inb-asn-n2-" + R),
    neg("ASN for more than is open (600 + 5 %)", "POST", "/api/v1/asns", "tBuyer", 422, "ASN_QUANTITY_EXCEEDS_OPEN", asn_body(ASN1, PA, 700),
        idem="inb-asn-n3-" + R),
    neg("ASN in another unit", "POST", "/api/v1/asns", "tBuyer", 422, "ASN_UNIT_MISMATCH",
        dict(asn_body(ASN1, PA, 600), lines=[{"poNumber": PA, "poLineNumber": 1, "quantity": 1, "uomCode": "EA"}]), idem="inb-asn-n4-" + R),
    neg("ASN arriving before it shipped", "POST", "/api/v1/asns", "tBuyer", 422, "ARRIVAL_BEFORE_SHIPMENT",
        asn_body(ASN1, PA, 600, expectedArrival="{{agoIso}}"), idem="inb-asn-n5-" + R),
    neg("pallets holding more than shipped", "POST", "/api/v1/asns", "tBuyer", 422, "PACKED_MORE_THAN_SHIPPED",
        asn_body(ASN1, PA, 600, packages=[{"packageCode": "PX", "packageType": "PALLET", "contents": [{"lineNumber": 1, "quantity": 601}]}]),
        idem="inb-asn-n6-" + R),
    neg("ASN for an order that does not exist", "POST", "/api/v1/asns", "tBuyer", 422, "UNKNOWN_PURCHASE_ORDER", asn_body(ASN1, "PO-NONE-" + R, 1),
        idem="inb-asn-n7-" + R),
    req("Buyer announces " + ASN1 + ": 600 CS24 on two pallets", "POST", "/api/v1/asns", "tBuyer", asn_body(ASN1, PA, 600, A_PKGS),
        [st(201), J, eq("j.status", "ANNOUNCED"), num("j.revision", 1), eq("j.purchaseOrders[0].poNumber", PA), num("j.lines[0].shippedQty", 600),
         eq("j.lines[0].itemCode", "COLA-330-CAN"), num("j.packages.length", 2), num("j.packages[0].contents[0].quantity", 400),
         eq('pm.response.headers.get("Idempotent-Replayed")', "false")], idem="inb-asn1-" + R),
    req("Replay: same Idempotency-Key, same ASN", "POST", "/api/v1/asns", "tBuyer", asn_body(ASN1, PA, 600, A_PKGS),
        [st(200), J, eq('pm.response.headers.get("Idempotent-Replayed")', "true"), eq("j.asnNumber", ASN1)], idem="inb-asn1-" + R),
    neg("the same ASN number again", "POST", "/api/v1/asns", "tBuyer", 409, "ASN_NUMBER_EXISTS", asn_body(ASN1, PA, 600), idem="inb-asn1b-" + R),
    req("Read " + ASN1, "GET", "/api/v1/asns/" + ASN1, "tViewer", None,
        [st(200), J, num("j.lines[0].openQty", 600), setv("asnEtag", 'pm.response.headers.get("ETag")')]),
    req("Revise it (new shipment reference): revision 2", "PUT", "/api/v1/asns/" + ASN1, "tBuyer", asn_body(ASN1, PA, 600, A_PKGS, ref="SHIP-1B"),
        [st(200), J, num("j.revision", 2), eq("j.shipmentReference", "SHIP-1B-" + R)], ifmatch="{{asnEtag}}"),
    neg("a stale If-Match is refused", "PUT", "/api/v1/asns/" + ASN1, "tBuyer", 412, "VERSION_MISMATCH", asn_body(ASN1, PA, 600, A_PKGS),
        ifmatch="{{asnEtag}}"),
    req("ASN list by supplier", "GET", "/api/v1/asns?supplier=SUP-CANCO&q=" + R, "tViewer", None,
        [st(200), J, ok(f'j.content.some(a => a.asnNumber === "{ASN1}")', "the new ASN is listed")]),
    req("Buyer announces " + ASN2 + " for " + PC, "POST", "/api/v1/asns", "tBuyer", asn_body(ASN2, PC, 50, ref="SHIP-2"),
        [st(201), J, eq("j.status", "ANNOUNCED")], idem="inb-asn2-" + R),
    neg("cancelling needs a reason code", "POST", "/api/v1/asns/" + ASN2 + "/cancel", "tBuyer", 400, "VALIDATION_FAILED", {"comment": "x"}),
    post("Buyer cancels " + ASN2 + " (supplier split the shipment)", "/api/v1/asns/" + ASN2 + "/cancel", "tBuyer",
         {"reasonCode": "SUPPLIER_CHANGE", "comment": "Supplier will ship in January"}, tests=[eq("j.status", "CANCELLED"),
         num("j.cancellations.length", 1), eq("j.cancellations[0].reasonCode", "SUPPLIER_CHANGE")]),
    neg("a cancelled ASN cannot be cancelled again", "POST", "/api/v1/asns/" + ASN2 + "/cancel", "tBuyer", 409, "INVALID_TRANSITION",
        {"reasonCode": "X"}),
    neg("GLOBEX cannot see ACME's ASN", "GET", "/api/v1/asns/" + ASN1, "tGlobex", 404, "RESOURCE_NOT_FOUND"),
]

# ----------------------------------------------------------------------------------------------- 4 receive against the ASN
OA = "/api/v1/inbound-orders/" + IA
receive_asn = [
    neg("an order needs a source", "POST", "/api/v1/inbound-orders", "tAssoc", 422, "SOURCE_REQUIRED", {"inboundNumber": IA}, idem="inb-ia-n1-" + R),
    neg("a cancelled ASN cannot be received", "POST", "/api/v1/inbound-orders", "tAssoc", 422, "ASN_NOT_RECEIVABLE", {"asnNumber": ASN2}, idem="inb-ia-n2-" + R),
    req("Associate plans " + IA + " from " + ASN1, "POST", "/api/v1/inbound-orders", "tAssoc", {"asnNumber": ASN1, "inboundNumber": IA},
        [st(201), J, eq("j.status", "OPEN"), eq("j.sourceType", "ASN"), eq("j.sourceNumber", ASN1), eq("j.orderTypeCode", "STANDARD"),
         eq("j.facilityCode", "DC-CHI"), num("j.lines.length", 1), num("j.lines[0].expectedQty", 600), eq("j.lines[0].ownerCode", "ACME-US"),
         eq("j.lines[0].poNumber", PA), num("j.lines[0].overReceiptPct", 5), num("j.lines[0].baseUnitsPerUom", 24)], idem="inb-ia-" + R),
    neg("the ASN is planned already", "POST", "/api/v1/inbound-orders", "tAssoc", 409, "ASN_ALREADY_PLANNED", {"asnNumber": ASN1}, idem="inb-ia-n3-" + R),
    req("Read the ASN's ETag", "GET", "/api/v1/asns/" + ASN1, "tBuyer", None,
        [st(200), J, ok(f'j.inboundOrders.some(o => o.inboundNumber === "{IA}")', "the ASN shows its inbound order"),
         setv("asnEtag", 'pm.response.headers.get("ETag")')]),
    neg("a planned ASN cannot be revised", "PUT", "/api/v1/asns/" + ASN1, "tBuyer", 409, "ASN_HAS_INBOUND_ORDER", asn_body(ASN1, PA, 600, A_PKGS),
        ifmatch="{{asnEtag}}"),
    neg("nor cancelled", "POST", "/api/v1/asns/" + ASN1 + "/cancel", "tBuyer", 409, "ASN_HAS_INBOUND_ORDER", {"reasonCode": "X"}),
    req("Associate opens a receipt at the dock", "POST", OA + "/receipts", "tAssoc", {"dockCode": "DOCK-01"},
        [st(201), J, eq("j.status", "OPEN"), eq("j.inboundNumber", IA), eq("j.dockCode", "DOCK-01"), setv("rcvA1", "j.receiptNumber")], idem="inb-ra1-" + R),
    req("The truck has arrived: ASN is ARRIVED", "GET", "/api/v1/asns/" + ASN1, "tViewer", None, [st(200), J, eq("j.status", "ARRIVED")]),
    neg("one open receipt per order", "POST", OA + "/receipts", "tAssoc", 409, "RECEIPT_ALREADY_OPEN", {"dockCode": "DOCK-02"}, idem="inb-ra1b-" + R),
    neg("more than 600 + 5 % is refused", "POST", "/api/v1/receipts/{{rcvA1}}/lines", "tAssoc", 422, "OVER_RECEIPT_NOT_ALLOWED", rline(631),
        idem="inb-la-n1-" + R),
    neg("a location that does not exist", "POST", "/api/v1/receipts/{{rcvA1}}/lines", "tAssoc", 422, "UNKNOWN_LOCATION",
        rline(10, loc="WH-CHI-NOPE-" + R), idem="inb-la-n3-" + R),
    neg("more rejected than counted", "POST", "/api/v1/receipts/{{rcvA1}}/lines", "tAssoc", 422, "INVALID_REJECTED_QTY", rline(10, rejected=11),
        idem="inb-la-n4-" + R),
    neg("a package the ASN does not have", "POST", "/api/v1/receipts/{{rcvA1}}/lines", "tAssoc", 422, "UNKNOWN_ASN_PACKAGE",
        rline(10, package="P9-" + R), idem="inb-la-n5-" + R),
    neg("an order line that does not exist", "POST", "/api/v1/receipts/{{rcvA1}}/lines", "tAssoc", 422, "UNKNOWN_ORDER_LINE", rline(10, n=7),
        idem="inb-la-n6-" + R),
    neg("a buyer cannot count", "POST", "/api/v1/receipts/{{rcvA1}}/lines", "tBuyer", 403, "RECEIVE_ROLE_REQUIRED", rline(10), idem="inb-la-n7-" + R),
    req("Count pallet P1: 400 cases, 10 crushed, onto LPN", "POST", "/api/v1/receipts/{{rcvA1}}/lines", "tAssoc",
        rline(400, rejected=10, package="P1-" + R, lpn="LPN-" + R + "-1"),
        [st(201), J, num("j.lines.length", 1), num("j.lines[0].quantity", 400), num("j.lines[0].acceptedQty", 390), num("j.lines[0].rejectedQty", 10),
         eq("j.lines[0].lpn", "LPN-" + R + "-1"), eq("j.lines[0].receivingLocationCode", RCV_LOC)], idem="inb-la1-" + R),
    req("Confirm the receipt: commands sent to inventory and purchase-order", "POST", "/api/v1/receipts/{{rcvA1}}/confirm", "tAssoc", None,
        [st(200), J, eq("j.status", "CONFIRMED"), num("j.lines[0].commands.length", 2),
         ok('j.lines[0].commands.some(c => c.target === "INVENTORY" && Number(c.quantity) === 9360 && c.quantityUnit === "STOCK")',
            "inventory receives 390 CS24 = 9360 EA"),
         ok('j.lines[0].commands.some(c => c.target === "PURCHASE_ORDER" && Number(c.quantity) === 400)', "the order is told all 400 arrived"),
         ok('j.discrepancies.some(d => d.type === "DAMAGE" && Number(d.actualQty) === 390)', "DAMAGE discrepancy for the crushed cases"),
         num("j.putawayTasks.length", 1), setv("pwA1", "j.putawayTasks[0].workNumber"),
         setv("dmgA1", 'j.discrepancies.find(d => d.type === "DAMAGE").id')]),
    poll("Both targets confirmed (first receipt)", "/api/v1/receipts/{{rcvA1}}", "tAssoc", "j.commandSummary.CONFIRMED === 2",
         [num("j.commandSummary.FAILED", 0),
          ok('j.lines[0].commands.every(c => c.status === "CONFIRMED" && c.targetReference)', "each target returned its reference")]),
    neg("confirming twice", "POST", "/api/v1/receipts/{{rcvA1}}/confirm", "tAssoc", 409, "RECEIPT_NOT_OPEN"),
    req("purchase-order-service counted 400 received", "GET", PO + "/" + PA, "tPoBuyer", None,
        [st(200), J, num("j.lines[0].receivedQty", 400), eq("j.status", "PARTIALLY_RECEIVED")], base="{{poUrl}}"),
    req("Inbound order is RECEIVING, 200 open", "GET", OA, "tViewer", None,
        [st(200), J, eq("j.status", "RECEIVING"), num("j.lines[0].receivedQty", 400), num("j.lines[0].openQty", 200)]),
    req("ASN is RECEIVING", "GET", "/api/v1/asns/" + ASN1, "tViewer", None, [st(200), J, eq("j.status", "RECEIVING"), num("j.lines[0].receivedQty", 400)]),
]

# ----------------------------------------------------------------------------------------------- 5 putaway
T = "/api/v1/putaway-tasks/{{pwA1}}"
putaway = [
    poll("Putaway task is OPEN once inventory holds the stock", T, "tAssoc", 'j.status === "OPEN"',
         [num("j.plannedQty", 9360), num("j.openQty", 9360), eq("j.uomCode", "EA"), eq("j.orderUomCode", "CS24"), eq("j.fromLocationCode", RCV_LOC),
          ok("j.inventoryBalanceId > 0", "linked to the inventory balance"), setv("balA1", "j.inventoryBalanceId")]),
    req("inventory-service holds 9360 EA at the receiving location", "GET", "/api/v1/stock-balances/{{balA1}}", "tInv", None,
        [st(200), J, eq("j.locationCode", RCV_LOC), eq("j.uom", "EA"), eq("j.lotCode", LOT), eq("j.ownerCode", "ACME-US"),
         ok("Number(j.onHand) >= 9360", "9360 EA on hand")], base="{{inventoryUrl}}"),
    neg("a buyer cannot put away", "POST", T + "/confirm", "tBuyer", 403, "PUTAWAY_ROLE_REQUIRED", {"toLocationCode": RES_LOC}, idem="inb-pw-n1-" + R),
    neg("an inventory controller does not put away either", "POST", T + "/confirm", "tCtl", 403, "PUTAWAY_ROLE_REQUIRED", {"toLocationCode": RES_LOC},
        idem="inb-pw-n2-" + R),
    neg("putting it back where it is", "POST", T + "/confirm", "tAssoc", 422, "SAME_LOCATION", {"toLocationCode": RCV_LOC}, idem="inb-pw-n3-" + R),
    neg("more than is open", "POST", T + "/confirm", "tAssoc", 422, "PUTAWAY_MORE_THAN_OPEN", {"toLocationCode": RES_LOC, "quantity": 9361},
        idem="inb-pw-n4-" + R),
    req("Scan into a pallet-rack position holding another lot", "POST", T + "/confirm", "tAssoc", {"toLocationCode": RACK, "quantity": 100},
        [st(200), J, num("j.moves.length", 1)], idem="inb-pw0-" + R),
    poll("Inventory refused it (one lot per rack position): the task stays open", T, "tAssoc", 'j.moves[0].status !== "PENDING"',
         [eq("j.moves[0].status", "FAILED"), ok('j.moves[0].lastError.includes("one lot only")', "inventory's reason is kept"),
          num("j.confirmedQty", 0), num("j.openQty", 9360), eq("j.status", "OPEN")]),
    req("Move 9000 EA to the carton-flow lane", "POST", T + "/confirm", "tAssoc", {"toLocationCode": RES_LOC, "quantity": 9000},
        [st(200), J, num("j.moves.length", 2)], idem="inb-pw1-" + R),
    poll("Inventory confirmed the move: IN_PROGRESS, 360 open", T, "tAssoc", 'j.moves.some(m => m.status === "CONFIRMED")',
         [eq("j.status", "IN_PROGRESS"), num("j.confirmedQty", 9000), num("j.openQty", 360),
          ok('j.moves.some(m => m.status === "CONFIRMED" && m.inventoryMovementId > 0)', "inventory movement linked")]),
    req("Replay of the same scan changes nothing", "POST", T + "/confirm", "tAssoc", {"toLocationCode": RES_LOC, "quantity": 9000},
        [st(200), J, eq('pm.response.headers.get("Idempotent-Replayed")', "true"), num("j.moves.length", 2)], idem="inb-pw1-" + R),
    req("Second associate moves the rest (no quantity = all open)", "POST", T + "/confirm", "tAssoc2", {"toLocationCode": RES_LOC2},
        [st(200), J], idem="inb-pw2-" + R),
    poll("Task COMPLETED", T, "tAssoc", 'j.status === "COMPLETED"', [num("j.confirmedQty", 9360), num("j.openQty", 0), num("j.moves.length", 3)]),
    neg("a completed task takes no more scans", "POST", T + "/confirm", "tAssoc", 409, "INVALID_TRANSITION", {"toLocationCode": RES_LOC},
        idem="inb-pw3-" + R),
    req("Open putaway tasks list", "GET", "/api/v1/putaway-tasks?status=COMPLETED&q=" + R, "tViewer", None, [st(200), J]),
]

# ----------------------------------------------------------------------------------------------- 6 second receipt, close, discrepancies
finish_asn = [
    req("Open the second receipt", "POST", OA + "/receipts", "tAssoc", {"dockCode": "DOCK-01"}, [st(201), J, setv("rcvA2", "j.receiptNumber")],
        idem="inb-ra2-" + R),
    req("Count pallet P2: 200 cases", "POST", "/api/v1/receipts/{{rcvA2}}/lines", "tAssoc", rline(200, package="P2-" + R), [st(201), J],
        idem="inb-la2-" + R),
    post("Confirm it", "/api/v1/receipts/{{rcvA2}}/confirm", "tAssoc", tests=[eq("j.status", "CONFIRMED"),
         ok("!j.discrepancies.length", "no discrepancy: exactly what was shipped")]),
    poll("Both targets confirmed (second receipt)", "/api/v1/receipts/{{rcvA2}}", "tAssoc", "j.commandSummary.CONFIRMED === 2"),
    req("Order fully RECEIVED", "GET", OA, "tViewer", None, [st(200), J, eq("j.status", "RECEIVED"), num("j.lines[0].openQty", 0), num("j.receipts.length", 2)]),
    req("ASN RECEIVED", "GET", "/api/v1/asns/" + ASN1, "tViewer", None, [st(200), J, eq("j.status", "RECEIVED"), num("j.lines[0].openQty", 0)]),
    req("purchase-order-service: 600 received, nothing open", "GET", PO + "/" + PA, "tPoBuyer", None,
        [st(200), J, num("j.lines[0].receivedQty", 600)], base="{{poUrl}}"),
    neg("an associate cannot close an order", "POST", OA + "/close", "tAssoc", 403, "SUPERVISE_ROLE_REQUIRED", {"comment": "done"}),
    post("Supervisor closes " + IA, OA + "/close", "tSup", {"comment": "All in"}, tests=[eq("j.status", "CLOSED")]),
    req("...which closes the ASN", "GET", "/api/v1/asns/" + ASN1, "tViewer", None, [st(200), J, eq("j.status", "CLOSED")]),
    neg("an associate cannot resolve discrepancies", "POST", "/api/v1/discrepancies/{{dmgA1}}/resolve", "tAssoc", 403, "SUPERVISE_ROLE_REQUIRED",
        {"resolution": "RESOLVED", "note": "x"}),
    neg("an unknown resolution", "POST", "/api/v1/discrepancies/{{dmgA1}}/resolve", "tSup", 422, "INVALID_RESOLUTION", {"resolution": "LOST"}),
    neg("resolving needs a note", "POST", "/api/v1/discrepancies/{{dmgA1}}/resolve", "tSup", 422, "NOTE_REQUIRED", {"resolution": "RESOLVED"}),
    post("Supervisor starts investigating", "/api/v1/discrepancies/{{dmgA1}}/resolve", "tSup", {"resolution": "INVESTIGATING"},
         tests=[eq("j.status", "INVESTIGATING")]),
    post("Inventory controller resolves it (supplier credit)", "/api/v1/discrepancies/{{dmgA1}}/resolve", "tCtl",
         {"resolution": "RESOLVED", "resolutionCode": "SUPPLIER_CREDIT", "note": "Credit note requested for 10 cases"},
         tests=[eq("j.status", "RESOLVED"), eq("j.resolutionCode", "SUPPLIER_CREDIT")]),
    neg("a resolved discrepancy is closed", "POST", "/api/v1/discrepancies/{{dmgA1}}/resolve", "tSup", 409, "DISCREPANCY_CLOSED",
        {"resolution": "WAIVED", "note": "x"}),
]

# ----------------------------------------------------------------------------------------------- 7 straight from the PO, close short
OB = "/api/v1/inbound-orders/" + IB
direct = [
    neg("ASN_REQUIRED orders need an ASN", "POST", "/api/v1/inbound-orders", "tAssoc", 422, "ASN_REQUIRED",
        {"poNumber": PB, "orderTypeCode": "ASN_REQUIRED", "facilityCode": "DC-CHI"}, idem="inb-ib-n1-" + R),
    neg("a purchase order that does not exist", "POST", "/api/v1/inbound-orders", "tAssoc", 422, "UNKNOWN_PURCHASE_ORDER",
        {"poNumber": "PO-NONE-" + R, "facilityCode": "DC-CHI"}, idem="inb-ib-n2-" + R),
    req("Associate plans " + IB + " straight from " + PB, "POST", "/api/v1/inbound-orders", "tAssoc", {"poNumber": PB, "inboundNumber": IB},
        [st(201), J, eq("j.sourceType", "PURCHASE_ORDER"), eq("j.facilityCode", "DC-CHI"), num("j.lines[0].expectedQty", 100),
         eq("j.lines[0].poNumber", PB), num("j.lines[0].scheduleNumber", 1)], idem="inb-ib-" + R),
    neg("the order is planned already", "POST", "/api/v1/inbound-orders", "tAssoc", 409, "PO_ALREADY_PLANNED", {"poNumber": PB}, idem="inb-ib-n3-" + R),
    req("Open a receipt", "POST", OB + "/receipts", "tAssoc", None, [st(201), J, setv("rcvB1", "j.receiptNumber")], idem="inb-rb1-" + R),
    req("Count 60", "POST", "/api/v1/receipts/{{rcvB1}}/lines", "tAssoc", rline(60), [st(201), J, num("j.lines.length", 1)], idem="inb-lb1-" + R),
    req("Miscount: remove the line", "DELETE", "/api/v1/receipts/{{rcvB1}}/lines/1", "tAssoc", None, [st(200), J, num("j.lines.length", 0)]),
    neg("nothing counted, nothing to confirm", "POST", "/api/v1/receipts/{{rcvB1}}/confirm", "tAssoc", 422, "NOTHING_RECEIVED"),
    neg("cancelling a receipt needs a comment", "POST", "/api/v1/receipts/{{rcvB1}}/cancel", "tAssoc", 422, "COMMENT_REQUIRED"),
    post("Cancel the receipt", "/api/v1/receipts/{{rcvB1}}/cancel", "tAssoc", {"comment": "Wrong truck"}, tests=[eq("j.status", "CANCELLED")]),
    req("Open a new receipt", "POST", OB + "/receipts", "tAssoc", None, [st(201), J, setv("rcvB2", "j.receiptNumber")], idem="inb-rb2-" + R),
    req("Count 60", "POST", "/api/v1/receipts/{{rcvB2}}/lines", "tAssoc", rline(60), [st(201), J], idem="inb-lb2-" + R),
    post("Confirm", "/api/v1/receipts/{{rcvB2}}/confirm", "tAssoc", tests=[eq("j.status", "CONFIRMED")]),
    poll("Both targets confirmed (direct receipt)", "/api/v1/receipts/{{rcvB2}}", "tAssoc", "j.commandSummary.CONFIRMED === 2"),
    neg("closing short needs a comment", "POST", OB + "/close", "tSup", 422, "COMMENT_REQUIRED"),
    post("Supervisor closes short (supplier will not ship the rest)", OB + "/close", "tSup", {"comment": "Supplier short-shipped 40 cases"},
         tests=[eq("j.status", "CLOSED")]),
    req("A SHORTAGE discrepancy records the 40 cases", "GET", "/api/v1/receipts/{{rcvB2}}", "tSup", None,
        [st(200), J, ok('j.discrepancies.some(d => d.type === "SHORTAGE" && Number(d.expectedQty) === 100 && Number(d.actualQty) === 60)', "SHORTAGE 100 / 60")]),
    req("Open discrepancies list", "GET", "/api/v1/discrepancies?status=OPEN", "tSup", None,
        [st(200), J, ok('j.content.some(d => d.type === "SHORTAGE")', "the shortage is open")]),
]

# ----------------------------------------------------------------------------------------------- 8 DIRECT (no putaway), cancel, failed list
OC = "/api/v1/inbound-orders/" + IC
other = [
    req("Plan " + IC + " from " + PC + " as DIRECT (no putaway)", "POST", "/api/v1/inbound-orders", "tAssoc",
        {"poNumber": PC, "orderTypeCode": "DIRECT", "facilityCode": "DC-CHI", "inboundNumber": IC},
        [st(201), J, eq("j.orderTypeCode", "DIRECT"), eq("j.putawayRequired", False)], idem="inb-ic-" + R),
    neg("an associate cannot cancel an order", "POST", OC + "/cancel", "tAssoc", 403, "SUPERVISE_ROLE_REQUIRED", {"comment": "x"}),
    post("Supervisor cancels it (nothing received yet)", OC + "/cancel", "tSup", {"comment": "Planned twice by mistake"}, tests=[eq("j.status", "CANCELLED")]),
    neg("a cancelled order takes no receipts", "POST", OC + "/receipts", "tAssoc", 409, "ORDER_NOT_RECEIVABLE", None, idem="inb-rc0-" + R),
    req("Plan it again", "POST", "/api/v1/inbound-orders", "tAssoc", {"poNumber": PC, "orderTypeCode": "DIRECT", "facilityCode": "DC-CHI",
                                                                        "inboundNumber": IC + "2"}, [st(201), J], idem="inb-ic2-" + R),
    req("Open a receipt", "POST", OC + "2/receipts", "tAssoc", None, [st(201), J, setv("rcvC", "j.receiptNumber")], idem="inb-rc1-" + R),
    req("Count all 100 at reserve directly", "POST", "/api/v1/receipts/{{rcvC}}/lines", "tAssoc", rline(100, loc=RES_LOC), [st(201), J], idem="inb-lc1-" + R),
    post("Confirm: no putaway task for DIRECT", "/api/v1/receipts/{{rcvC}}/confirm", "tAssoc", tests=[num("j.putawayTasks.length", 0)]),
    poll("Both targets confirmed (DIRECT receipt)", "/api/v1/receipts/{{rcvC}}", "tAssoc", "j.commandSummary.CONFIRMED === 2"),
    neg("nothing to resend once confirmed", "POST", "/api/v1/receipts/{{rcvC}}/resend", "tSup", 409, "NOTHING_TO_RESEND"),
    req("Failed commands (the supervisor's work list)", "GET", "/api/v1/receipt-commands/failed", "tSup", None, [st(200), J]),
    req("Dashboard after the run", "GET", "/api/v1/dashboard", "tSup", None, [st(200), J]),
]

# ----------------------------------------------------------------------------------------------- 9 setup: inbound order types
TYPE = "IB" + R
setup = [
    neg("an associate cannot define order types", "POST", "/api/v1/inbound-order-types", "tAssoc", 403, "SETUP_EDIT_ROLE_REQUIRED",
        {"code": TYPE, "name": "x", "requiresAsn": False, "putawayRequired": True}, idem="inb-t0-" + R),
    req("Steward drafts type " + TYPE, "POST", "/api/v1/inbound-order-types", "tSteward",
        {"code": TYPE, "name": "Returns to vendor " + R, "requiresAsn": False, "putawayRequired": False},
        [st(201), J, eq("j.status", "DRAFT"), setv("typeEtag", 'pm.response.headers.get("ETag")')], idem="inb-t1-" + R),
    neg("a draft type cannot be used", "POST", "/api/v1/inbound-orders", "tAssoc", 422, "ORDER_TYPE_NOT_ACTIVE",
        {"poNumber": PA, "orderTypeCode": TYPE, "facilityCode": "DC-CHI"}, idem="inb-t-n1-" + R),
    neg("a steward cannot approve", "POST", "/api/v1/inbound-order-types/" + TYPE + "/approve", "tSteward", 403, "APPROVER_ROLE_REQUIRED",
        {"comment": "x"}, ifmatch="{{typeEtag}}"),
    req("Approver approves it", "POST", "/api/v1/inbound-order-types/" + TYPE + "/approve", "tApprover", {"comment": "ok"},
        [st(200), J, eq("j.status", "ACTIVE")], ifmatch="{{typeEtag}}"),
    req("Read {0} (its ETag)".format(TYPE), "GET", "/api/v1/inbound-order-types/" + TYPE, "tSteward", None, [st(200), setv("retireEtag", 'pm.response.headers.get("ETag")')]),
    req("Clean up: retire " + TYPE + ", nobody should find it in a list to choose from", "POST", "/api/v1/inbound-order-types/" + TYPE + "/deactivate", "tSteward",
        {"comment": "Retired: made by an automated test"}, [st(200), J, ok('j.status !== "ACTIVE"', "no longer active")], ifmatch="{{retireEtag}}"),
]

# ----------------------------------------------------------------------------------------------- 10 audit
WANTED = ["AsnAnnounced", "AsnRevised", "AsnArrived", "AsnReceiving", "AsnReceived", "AsnClosed", "AsnCancelled", "InboundOrderCreated",
          "InboundOrderCancelled", "InboundOrderClosed", "InboundOrderClosedShort", "ReceiptOpened", "ReceiptConfirmed", "ReceiptCancelled",
          "ReceiptCommandConfirmed", "PutawayMoveRequested", "PutawayConfirmed"]
audit = [
    req("Inbound events are audit evidence (polls audit-service)", "GET",
        "/api/v1/audit-events?sourceService=inbound-service&category=BUSINESS&size=200", "tAuditReader", None,
        [st(200), "const types = (pm.response.json().content || []).map(i => i.eventType);",
         "const wanted = " + json.dumps(WANTED) + ";",
         "const missing = wanted.filter(w => !types.includes(w));",
         "const polls = Number(pm.collectionVariables.get('auditPolls') || 0);",
         "if (missing.length && polls < 15) { pm.collectionVariables.set('auditPolls', polls + 1); const until = Date.now() + 1000; while (Date.now() < until) {} pm.execution.setNextRequest(pm.info.requestName); return; }",
         "pm.collectionVariables.set('auditPolls', 0);",
         "pm.test('in the audit trail: ' + wanted.join(', '), () => pm.expect(missing, 'missing').to.eql([]));"], base="{{auditUrl}}"),
    req("inventory-service names the trusted caller and the person", "GET",
        "/api/v1/audit-events?sourceService=inventory-service&category=BUSINESS&size=100", "tAuditReader", None,
        [st(200), "const items = pm.response.json().content || [];",
         "pm.test('stock received by the scm-inbound-service account', () => pm.expect(items.some(i => i.actorClientId === 'scm-inbound-service' && i.actorType === 'SERVICE')).to.be.true);"],
        base="{{auditUrl}}"),
]

folders = [("0 Tokens", tokens), ("1 Tenant scope & roles", scope), ("2 Buy (purchase-order-service)", buying), ("3 ASNs", asn),
           ("4 Receive against the ASN", receive_asn), ("5 Putaway (inventory moves)", putaway), ("6 Second receipt, close, discrepancies", finish_asn),
           ("7 Straight from the PO, close short", direct), ("8 DIRECT type, cancel, resend", other), ("9 Inbound order types", setup),
           ("10 Audit evidence", audit)]

coll = {"info": {"name": "inbound-service",
                 "description": "Rollingstone SCM inbound: tenant scope and roles; three purchase orders bought and issued in purchase-order-service; ASNs "
                                "checked against the live orders (supplier, lines, open quantity, unit, packages), idempotent, ETag-guarded revisions, "
                                "cancellation; an inbound order from the ASN, receipts with damage, the command log to inventory (base units) and "
                                "purchase-order (order units) confirmed per target, putaway moves confirmed by inventory, close and discrepancy "
                                "resolution; an order straight from a purchase order closed short; a DIRECT type without putaway; order types; audit "
                                "evidence. Run with tools/api-testing/run-inbound-service.sh (secrets from infrastructure/.env).",
                 "schema": "https://schema.getpostman.com/json/collection/v2.1.0/collection.json"},
        "item": [{"name": n, "item": items} for n, items in folders],
        "variable": [{"key": "runId", "value": ""}]}

env = {"name": "inbound-service local", "values": [
    {"key": "baseUrl", "value": "http://localhost:7113", "enabled": True},
    {"key": "poUrl", "value": "http://localhost:7112", "enabled": True},
    {"key": "inventoryUrl", "value": "http://localhost:7111", "enabled": True},
    {"key": "auditUrl", "value": "http://localhost:7102", "enabled": True},
    {"key": "tokenUrl", "value": "http://localhost:8080/realms/rollingstone-scm/protocol/openid-connect/token", "enabled": True}]
    + [{"key": t[3], "value": "", "type": "secret", "enabled": True} for t in TOKENS]
    + [{"key": "auditSecurityAdminSecret", "value": "", "type": "secret", "enabled": True}]}

os.makedirs(OUT, exist_ok=True)
with open(os.path.join(OUT, "inbound-service.postman_collection.json"), "w") as f:
    json.dump(coll, f, indent=1)
    f.write("\n")
with open(os.path.join(OUT, "local.postman_environment.json"), "w") as f:
    json.dump(env, f, indent=2)
    f.write("\n")
print(sum(len(i) for _, i in folders), "requests in", len(folders), "folders")
