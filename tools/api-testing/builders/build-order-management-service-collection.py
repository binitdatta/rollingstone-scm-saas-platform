#!/usr/bin/env python3
"""Generates postman/order-management-service/ (the collection and the local environment) from this file.

Edit the requests here, not in the JSON: the JSON is overwritten.

    python3 tools/api-testing/builders/build-order-management-service-collection.py
    cd tools/api-testing && ./run-order-management-service.sh

The run takes orders from ACME's seeded customers and checks every hand-off in inventory-service: reservations
(allocations) for placed lines in base units, the shortfall backordered and stock given back on cancel. Order A
(2 CS24 + 6 EA of COLA-330-CAN at DC-CHI, 54 cans) is released to warehouse-outbound and cancelled at the end: picking,
short picks and shipping are tested by the warehouse-outbound collection, which runs the whole loop through both
services. CLOTH-MICROFIBER-3PK stock is left as it was found. Building blocks as in the inbound builder. Python standard library only.
"""
import json, os, re, sys

ROOT = sys.argv[1] if len(sys.argv) > 1 else os.path.abspath(os.path.join(os.path.dirname(__file__), "..", "..", ".."))
OUT = os.path.join(ROOT, "postman", "order-management-service")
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
    v = str(value)
    if isinstance(value, str) and "{{" in value:
        v = "Number(pm.variables.replaceIn(" + json.dumps(value) + "))"
    return f'pm.test({json.dumps(label or (expr + " = " + str(value)))}, () => pm.expect(Number({expr})).to.eql({v}));'


def ok(expr, label):
    # Postman does not resolve {{variables}} inside scripts: wrap such JS string literals in pm.variables.replaceIn
    expr = re.sub(r'"([^"]*\{\{[^"]*)"', lambda m: 'pm.variables.replaceIn("' + m.group(1) + '")', expr)
    return f'pm.test({json.dumps(label)}, () => pm.expect({expr}).to.be.true);'


def setv(var, expr):
    return f'pm.collectionVariables.set("{var}", {expr});'


J = "const j = pm.response.json();"


def neg(name, method, path, token, code, error, body=None, **kw):
    return req("NEG " + name, method, path, token, body, [st(code), err(error)], **kw)


def post(name, path, token, body=None, code=200, tests=(), **kw):
    return req(name, "POST", path, token, body, [st(code), J] + list(tests), **kw)


# ----------------------------------------------------------------------------------------------- tokens
OM = "scm-order-management-service"
TOKENS = [  # (label, var, client id, secret var, role, tenant, audience)
    ("ACME customer service agent", "tAgent", "scm-test-om-acme-agent", "acmeAgentSecret", "customer-service-agent", ACME, OM),
    ("ACME order manager", "tOrders", "scm-test-om-acme-orders", "acmeOrdersSecret", "order-manager", ACME, OM),
    ("ACME second order manager", "tOrders2", "scm-test-om-acme-orders2", "acmeOrders2Secret", "order-manager", ACME, OM),
    ("ACME finance analyst", "tFinance", "scm-test-om-acme-finance", "acmeFinanceSecret", "finance-analyst", ACME, OM),
    ("ACME warehouse associate", "tAssoc", "scm-test-om-acme-associate", "acmeAssociateSecret", "warehouse-associate", ACME, OM),
    ("ACME tenant-admin", "tAdmin", "scm-test-om-acme-admin", "acmeAdminSecret", "tenant-admin", ACME, OM),
    ("ACME viewer", "tViewer", "scm-test-om-acme-viewer", "acmeViewerSecret", "tenant-viewer", ACME, OM),
    ("ACME steward", "tSteward", "scm-test-om-acme-steward", "acmeStewardSecret", "mdm-data-steward", ACME, OM),
    ("ACME approver", "tApprover", "scm-test-om-acme-approver", "acmeApproverSecret", "mdm-approver", ACME, OM),
    ("GLOBEX order manager", "tGlobex", "scm-test-om-globex-orders", "globexOrdersSecret", "order-manager", GLOBEX, OM),
    ("INITECH viewer", "tInitech", "scm-test-om-initech-viewer", "initechViewerSecret", "tenant-viewer", INITECH, OM),
    ("platform admin", "tPAdmin", "scm-test-om-platform-admin", "platformAdminSecret", "platform-admin", None, OM),
    ("platform steward", "tPSteward", "scm-test-om-platform-steward", "platformStewardSecret", "mdm-data-steward", None, OM),
    ("platform support", "tPSupport", "scm-test-om-platform-support", "platformSupportSecret", "platform-support", None, OM),
    ("warehouse supervisor (clears the test's order at the end)", "tWarehouse", "scm-test-wo-acme-supervisor", "woSupervisorSecret", "warehouse-supervisor", ACME,
     "scm-warehouse-outbound-service"),
    ("inventory associate (reads stock)", "tInv", "scm-test-inventory-acme-associate", "invAssociateSecret", "warehouse-associate", ACME,
     "scm-inventory-service"),
]

RUN_PRE = [
    "const run = Date.now().toString(36).toUpperCase();",
    'pm.collectionVariables.set("runId", run);',
    'pm.collectionVariables.set("in3dIso", new Date(Date.now() + 3 * 86400000).toISOString());',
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
                        "description": f"client_credentials token for `{cid}`. The secret is injected from infrastructure/.env by "
                                       "tools/api-testing/run-order-management-service.sh."},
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
A, B, C, D, E, G = ("SO-" + R + "-" + x for x in "ABCDEG")
CH = "CH" + R
ORD = "/api/v1/orders"
INV = "{{inventoryUrl}}"
SHIP_TO = {"name": "Midwest Grocers DC", "line1": "2400 Channahon Rd", "city": "Joliet", "subdivision": "US-IL", "postalCode": "60436",
           "countryCode": "US"}


def order(number, account, lines, channel="WEB", **kw):
    b = {"orderNumber": number, "channelCode": channel, "customerAccountNumber": account, "legalEntityCode": "ACME-US", "currencyCode": "USD",
         "shipTo": SHIP_TO, "lines": lines}
    b.update(kw)
    return b


def line(item, qty, uom, price, n=None):
    l = {"itemCode": item, "quantity": qty, "uomCode": uom, "unitPrice": price}
    if n:
        l["lineNumber"] = n
    return l


A_LINES = [line("COLA-330-CAN", 2, "CS24", 14.40, 1), line("COLA-330-CAN", 4, "EA", 0.65, 2)]
LINE0 = "j.lines.find(l => l.lineNumber === 1)"
LINE1 = "j.lines.find(l => l.lineNumber === 2)"

# ----------------------------------------------------------------------------------------------- 1 scope and roles
scope = [
    req("NEG No token", "GET", ORD, None, None,
        [st(401), err("AUTHENTICATION_REQUIRED"),
         'pm.test("RFC 9457 problem+json", () => pm.expect(pm.response.headers.get("Content-Type")).to.include("application/problem+json"));']),
    req("Who am I: agent", "GET", "/api/v1/me", "tAgent", None,
        [st(200), J, eq("j.tenantId", ACME), ok('j.capabilities.includes("TAKE_ORDER")', "agent takes orders"),
         ok('!j.capabilities.includes("MANAGE") && !j.capabilities.includes("HOLD")', "but does not manage or hold them")]),
    req("Who am I: order manager", "GET", "/api/v1/me", "tOrders", None,
        [st(200), J, ok('["TAKE_ORDER","MANAGE","HOLD","SETUP_EDIT","SETUP_APPROVE"].every(c => j.capabilities.includes(c))', "order manager does it all"),
         ]),
    req("Who am I: finance", "GET", "/api/v1/me", "tFinance", None,
        [st(200), J, ok('j.capabilities.includes("HOLD") && !j.capabilities.includes("TAKE_ORDER")', "finance holds, does not take orders")]),
    req("Who am I: warehouse associate", "GET", "/api/v1/me", "tAssoc", None,
        [st(200), J, ok('!j.capabilities.includes("TAKE_ORDER") && !j.capabilities.includes("MANAGE")', "an associate works in warehouse-outbound, not here")]),
    neg("a viewer cannot write at all (URL rule)", "POST", ORD, "tViewer", 403, "ACCESS_DENIED", order("SO-X-" + R, "MW-100045", A_LINES)),
    neg("finance cannot take orders", "POST", ORD, "tFinance", 403, "TAKE_ORDER_ROLE_REQUIRED", order("SO-X-" + R, "MW-100045", A_LINES),
        idem="om-n-fin-" + R),
    neg("platform admin cannot take orders for a tenant", "POST", ORD, "tPAdmin", 403, "TENANT_DATA_OWNED_BY_TENANT",
        order("SO-X-" + R, "MW-100045", A_LINES), tenant=ACME, idem="om-n-padm-" + R),
    neg("a tenant user cannot point at another tenant", "GET", ORD, "tAgent", 403, "TENANT_SCOPE_VIOLATION", tenant=GLOBEX),
    req("Platform support reads ACME's dashboard", "GET", "/api/v1/dashboard", "tPSupport", None,
        [st(200), J, ok('["orders","activeHolds","openBackorders","inventoryCommands","fulfillmentOrders"].every(k => k in j)', "dashboard sections")],
        tenant=ACME),
    neg("INITECH has no order data (tenant not provisioned here)", "GET", ORD, "tInitech", 403, "TENANT_NOT_PROVISIONED"),
    req("GLOBEX sees none of ACME's orders", "GET", ORD + "?q=SO-" + R, "tGlobex", None, [st(200), J, num("j.totalElements", 0)]),
]

# ----------------------------------------------------------------------------------------------- 2 sales channels
channels = [
    req("Sales channels (copied from the platform template)", "GET", "/api/v1/sales-channels", "tViewer", None,
        [st(200), J, ok('["WEB","CALL_CENTER","B2B","STORE"].every(c => j.content.some(t => t.code === c))', "the four platform channels"),
         ok('j.content.some(t => t.code === "WEB" && t.defaultFacilityCode === "DC-CHI")', "WEB ships from DC-CHI (dev seed)")]),
    neg("an agent cannot define channels", "POST", "/api/v1/sales-channels", "tAgent", 403, "SETUP_EDIT_ROLE_REQUIRED",
        {"code": CH, "name": "x", "channelType": "MARKETPLACE"}, idem="om-ch0-" + R),
    neg("unknown channel type", "POST", "/api/v1/sales-channels", "tSteward", 422, "UNKNOWN_CHANNEL_TYPE",
        {"code": CH, "name": "x", "channelType": "TELEPATHY"}, idem="om-ch1-" + R),
    neg("unknown default facility", "POST", "/api/v1/sales-channels", "tSteward", 422, "INVALID_REFERENCE",
        {"code": CH, "name": "x", "channelType": "MARKETPLACE", "defaultFacilityCode": "DC-NOWHERE"}, idem="om-ch2-" + R),
    req("Steward drafts channel " + CH, "POST", "/api/v1/sales-channels", "tSteward",
        {"code": CH, "name": "Marketplace " + R, "channelType": "MARKETPLACE", "defaultFacilityCode": "DC-CHI"},
        [st(201), J, eq("j.status", "DRAFT"), setv("chEtag", 'pm.response.headers.get("ETag")')], idem="om-ch3-" + R),
    neg("an order on a draft channel", "POST", ORD, "tAgent", 422, "CHANNEL_NOT_ACTIVE",
        order("SO-X-" + R, "MW-100045", A_LINES, channel=CH), idem="om-ch4-" + R),
    neg("the steward cannot approve", "POST", "/api/v1/sales-channels/" + CH + "/approve", "tSteward", 403, "APPROVER_ROLE_REQUIRED",
        {"comment": "x"}, ifmatch="{{chEtag}}"),
    req("Approver approves it", "POST", "/api/v1/sales-channels/" + CH + "/approve", "tApprover", {"comment": "ok"},
        [st(200), J, eq("j.status", "ACTIVE")], ifmatch="{{chEtag}}"),
    neg("a template channel cannot name a facility", "POST", "/api/v1/sales-channels", "tPSteward", 422, "NO_FACILITY_IN_TEMPLATE",
        {"code": "T" + CH, "name": "x", "channelType": "WEB", "defaultFacilityCode": "DC-CHI"}, idem="om-ch5-" + R),
]

# ----------------------------------------------------------------------------------------------- 3 drafts
drafts = [
    neg("unknown channel", "POST", ORD, "tAgent", 422, "UNKNOWN_CHANNEL", order(A, "MW-100045", A_LINES, channel="FAX"), idem="om-d1-" + R),
    neg("unknown item", "POST", ORD, "tAgent", 422, "UNKNOWN_ITEM", order(A, "MW-100045", [line("NO-SUCH-ITEM", 1, "EA", 1)]), idem="om-d2-" + R),
    neg("a unit the item is not sold in", "POST", ORD, "tAgent", 422, "UNKNOWN_UNIT", order(A, "MW-100045", [line("COLA-330-CAN", 1, "PALLET9", 1)]),
        idem="om-d3-" + R),
    neg("unknown customer account", "POST", ORD, "tAgent", 422, "UNKNOWN_CUSTOMER_ACCOUNT", order(A, "NO-SUCH-ACCT", A_LINES), idem="om-d4-" + R),
    neg("unknown currency", "POST", ORD, "tAgent", 422, "INVALID_REFERENCE", order(A, "MW-100045", A_LINES, currencyCode="ZZZ"), idem="om-d5-" + R),
    neg("a discount bigger than the order", "POST", ORD, "tAgent", 422, "NEGATIVE_TOTAL", order(A, "MW-100045", A_LINES, discountTotal=1000),
        idem="om-d6-" + R),
    neg("no lines", "POST", ORD, "tAgent", 400, "VALIDATION_FAILED", order(A, "MW-100045", []), idem="om-d7-" + R),
    neg("a free SAMPLE line with a price", "POST", ORD, "tAgent", 422, "SAMPLE_HAS_NO_PRICE", order(A, "MW-100045", A_LINES, orderType="SAMPLE"),
        idem="om-d8-" + R),
    req("Agent takes order " + A + " (draft): 2 CS24 + 4 EA cola", "POST", ORD, "tAgent",
        order(A, "MW-100045", A_LINES, taxTotal=2.50, freightTotal=10, discountTotal=1, comment="dock 4, mornings"),
        [st(201), J, eq("j.status", "DRAFT"), eq("j.orderNumber", A), eq("j.channelCode", "WEB"),
         num("j.subtotal", 31.40, "subtotal 2 x 14.40 + 4 x 0.65 = 31.40"), num("j.grandTotal", 42.90, "total 31.40 + 2.50 + 10 - 1 = 42.90"),
         eq("j.deliveryGroups[0].shipFromFacilityCode", "DC-CHI", "ships from the WEB channel's facility"),
         num(LINE0 + ".baseUnitsPerUom", 24, "1 CS24 = 24 EA"), eq(LINE0 + ".baseUomCode", "EA"), eq(LINE0 + ".status", "OPEN"),
         num("j.inventoryCommands.length", 0, "nothing asked of inventory yet"),
         setv("etagA", 'pm.response.headers.get("ETag")')], idem="om-a1-" + R),
    req("Same Idempotency-Key: the first order, not a second", "POST", ORD, "tAgent", order(A, "MW-100045", A_LINES, taxTotal=2.50, freightTotal=10,
        discountTotal=1, comment="dock 4, mornings"),
        [st(200), J, eq("j.orderNumber", A), ok('pm.response.headers.get("Idempotent-Replayed") === "true"', "Idempotent-Replayed: true")],
        idem="om-a1-" + R),
    neg("same order number, new key", "POST", ORD, "tAgent", 409, "ORDER_NUMBER_EXISTS", order(A, "MW-100045", A_LINES), idem="om-a2-" + R),
    neg("change without If-Match", "PUT", ORD + "/" + A, "tAgent", 428, "IF_MATCH_REQUIRED", order(A, "MW-100045", A_LINES)),
    neg("change with a stale version", "PUT", ORD + "/" + A, "tAgent", 412, "VERSION_MISMATCH", order(A, "MW-100045", A_LINES), ifmatch='"999"'),
    req("Agent changes the draft: 6 EA on line 2", "PUT", ORD + "/" + A, "tAgent",
        order(A, "MW-100045", [A_LINES[0], line("COLA-330-CAN", 6, "EA", 0.65, 2)], taxTotal=2.50, freightTotal=10, discountTotal=1),
        [st(200), J, num(LINE1 + ".quantity", 6), num("j.grandTotal", 44.20, "total 32.70 + 2.50 + 10 - 1 = 44.20"), eq("j.status", "DRAFT")],
        ifmatch="{{etagA}}"),
    req("Orders list finds it", "GET", ORD + "?q=" + A + "&status=DRAFT", "tViewer", None, [st(200), J, num("j.totalElements", 1)]),
]

# ----------------------------------------------------------------------------------------------- 4 place, hold, release
place_ship = [
    neg("an associate cannot place orders", "POST", ORD + "/" + A + "/place", "tAssoc", 403, "TAKE_ORDER_ROLE_REQUIRED"),
    post("Agent places " + A + ": inventory reserves both lines", ORD + "/" + A + "/place", "tAgent", {"comment": "customer confirmed by phone"},
         tests=[ok('["ALLOCATED","PLACED"].includes(j.status)', "placed")]),
    poll("Inventory answered: ALLOCATED", ORD + "/" + A, "tAgent", 'j.status === "ALLOCATED"',
         [eq("j.revision", 1), eq(LINE0 + ".status", "ALLOCATED"), num(LINE0 + ".allocatedQty", 2, "line 1: 2 CS24 reserved"),
          num(LINE0 + ".reservations[0].reserved", 48, "inventory holds 48 EA"), eq(LINE0 + ".reservations[0].facilityCode", "DC-CHI"),
          eq(LINE0 + ".reservations[0].ownerCode", "ACME-US"), num(LINE1 + ".reservations[0].reserved", 6),
          num("j.commandSummary.CONFIRMED", 2, "two ALLOCATE commands confirmed"), eq("j.onHold", False),
          setv("keyA1", LINE0 + ".reservations[0].allocationKey"), setv("etagA2", 'pm.response.headers.get("ETag")')]),
    req("inventory-service holds the allocation for the order line", "GET", "/api/v1/allocations/{{keyA1}}", "tInv", None,
        [st(200), J, eq("j.status", "ALLOCATED"), num("j.reserved", 48), eq("j.itemCode", "COLA-330-CAN"), eq("j.facilityCode", "DC-CHI")], base=INV),
    neg("placed twice", "POST", ORD + "/" + A + "/place", "tAgent", 409, "INVALID_TRANSITION"),
    neg("a placed order cannot be edited", "PUT", ORD + "/" + A, "tAgent", 409, "INVALID_TRANSITION", order(A, "MW-100045", A_LINES), ifmatch="{{etagA2}}"),
    req("The order as placed (revision 1)", "GET", ORD + "/" + A + "/revisions/1", "tViewer", None,
        [st(200), J, eq("j.orderNumber", A), num("j.lines.length", 2)]),
    post("Finance puts it on a MANUAL hold", ORD + "/" + A + "/holds", "tFinance", {"holdType": "MANUAL", "reasonCode": "ADDRESS_CHECK", "comment": "check dock"},
         tests=[eq("j.onHold", True)]),
    neg("one active hold per type", "POST", ORD + "/" + A + "/holds", "tFinance", 409, "HOLD_ALREADY_ACTIVE",
        {"holdType": "MANUAL", "reasonCode": "AGAIN"}),
    neg("unknown hold type", "POST", ORD + "/" + A + "/holds", "tFinance", 422, "UNKNOWN_HOLD_TYPE", {"holdType": "WEATHER", "reasonCode": "RAIN"}),
    neg("nothing is released while on hold", "POST", ORD + "/" + A + "/release", "tOrders", 422, "ORDER_ON_HOLD"),
    neg("an agent cannot lift holds", "POST", ORD + "/" + A + "/holds/MANUAL/release", "tAgent", 403, "HOLD_ROLE_REQUIRED"),
    post("Finance lifts the hold", ORD + "/" + A + "/holds/MANUAL/release", "tFinance", {"comment": "address ok"}, tests=[eq("j.onHold", False)]),
    neg("an agent cannot release to the warehouse", "POST", ORD + "/" + A + "/release", "tAgent", 403, "MANAGE_ROLE_REQUIRED"),
    post("Order manager releases " + A + " to the warehouse", ORD + "/" + A + "/release", "tOrders", {"comment": "go"},
         tests=[num("j.released", 1, "one fulfillment order (one facility)"), eq("j.status", "RELEASED"), eq(LINE0 + ".status", "RELEASED"),
                eq("j.fulfillments[0].facilityCode", "DC-CHI"), eq("j.fulfillments[0].handoff[0].targetSystem", "WAREHOUSE_OUTBOUND"),
                eq("j.fulfillments[0].handoff[0].status", "WAITING"), setv("fA", "j.fulfillments[0].fulfillmentNumber")]),
    neg("nothing left to release", "POST", ORD + "/" + A + "/release", "tOrders", 422, "NOTHING_TO_RELEASE"),
    req("Fulfillment order (what the warehouse sees)", "GET", "/api/v1/fulfillment-orders/{{fA}}", "tAssoc", None,
        [st(200), J, eq("j.status", "RELEASED"), eq("j.orderNumber", A), num("j.lines.length", 2), num("j.lines[0].quantity", 2)]),
    req("Fulfillment orders list", "GET", "/api/v1/fulfillment-orders?status=RELEASED&q={{fA}}", "tAssoc", None, [st(200), J, num("j.totalElements", 1)]),
    req("NEG the stand-in shipment is gone (warehouse-outbound ships)", "POST", "/api/v1/fulfillment-orders/{{fA}}/ship", "tOrders", {},
        ['pm.test("no such endpoint (404/405)", () => pm.expect([404, 405]).to.include(pm.response.code));']),
    neg("an associate cannot resend the hand-off", "POST", "/api/v1/fulfillment-orders/{{fA}}/resend-handoff", "tAssoc", 403,
        "MANAGE_ROLE_REQUIRED"),
    neg("resend the hand-off of an unknown fulfillment order", "POST", "/api/v1/fulfillment-orders/F-NONE-" + R + "/resend-handoff", "tOrders", 404,
        "RESOURCE_NOT_FOUND"),
    req("Order manager resends the hand-off (200 while WAITING; 409 NOT_WAITING once warehouse-outbound accepted it)", "POST",
        "/api/v1/fulfillment-orders/{{fA}}/resend-handoff", "tOrders", None,
        ['pm.test("HTTP 200 or 409", () => pm.expect([200, 409]).to.include(pm.response.code));',
         "const j = pm.response.json();",
         'if (pm.response.code === 200) { pm.test("still WAITING, same fulfillment order", () => { pm.expect(j.handoff[0].status).to.eql("WAITING"); '
         'pm.expect(j.fulfillmentNumber).to.eql(pm.collectionVariables.get("fA")); }); }',
         'else { pm.test("errorCode NOT_WAITING", () => pm.expect(j.errorCode).to.eql("NOT_WAITING")); }']),
    neg("stock with the warehouse cannot be cancelled here", "POST", ORD + "/" + A + "/cancel-line", "tOrders", 422, "NOTHING_TO_CANCEL",
        {"lineNumber": 2, "reasonCode": "CUSTOMER_REQUEST"}, idem="om-a-c1-" + R),
    neg("a released order cannot close (nothing shipped yet)", "POST", ORD + "/" + A + "/close", "tOrders", 409, "INVALID_TRANSITION"),
    req("History so far", "GET", ORD + "/" + A, "tViewer", None,
        [st(200), J, ok('["DRAFT","PLACED","ALLOCATED","RELEASED"].every(s => j.history.some(h => h.to === s))', "DRAFT > PLACED > ALLOCATED > RELEASED")]),
]

# ----------------------------------------------------------------------------------------------- 5 backorders
CLOTH_Q = "{{clothQty}}"
backorders = [
    req("What inventory can still reserve of CLOTH-MICROFIBER-3PK at DC-CHI", "GET",
        "/api/v1/availability?facility=DC-CHI&owner=ACME-US&item=CLOTH-MICROFIBER-3PK", "tInv", None,
        [st(200), J, "const free = Math.max(0, Number(j.allocatable));", setv("clothFree", "free"), setv("clothQty", "free + 5"),
         ok("free >= 0", "allocatable read")], base=INV),
    req("Order manager takes " + B + ": 5 more cloths than DC-CHI has", "POST", ORD, "tOrders",
        '{\n  "orderNumber": "' + B + '", "channelCode": "CALL_CENTER", "customerAccountNumber": "MW-100045", "legalEntityCode": "ACME-US",\n'
        '  "currencyCode": "USD", "shipTo": ' + json.dumps(SHIP_TO) + ',\n'
        '  "deliveryGroups": [{"groupNumber": 1, "shipFromFacilityCode": "DC-CHI", "serviceLevel": "EXPRESS", "requestedEnd": "{{in3dIso}}"}],\n'
        '  "lines": [{"lineNumber": 1, "itemCode": "CLOTH-MICROFIBER-3PK", "quantity": ' + CLOTH_Q + ', "uomCode": "EA", "unitPrice": 3.99}]\n}',
        [st(201), J, eq("j.status", "DRAFT"), eq("j.deliveryGroups[0].serviceLevel", "EXPRESS")], idem="om-b1-" + R),
    post("Place " + B, ORD + "/" + B + "/place", "tOrders"),
    poll("Inventory reserved what it had; the rest is backordered", ORD + "/" + B, "tOrders", 'j.status !== "PLACED"',
         [num(LINE0 + ".backorderedQty", 5, "5 backordered"), num(LINE0 + ".allocatedQty", "{{clothFree}}", "the rest reserved"),
          ok('j.status === (Number(pm.collectionVariables.get("clothFree")) > 0 ? "PARTIALLY_ALLOCATED" : "BACKORDERED")', "PARTIALLY_ALLOCATED (or BACKORDERED when none was free)"),
          eq("j.openBackorders", True)]),
    req("Backorders list shows it", "GET", "/api/v1/backorders?size=100", "tOrders", None,
        [st(200), J, ok('j.content.some(b => b.orderNumber === "' + B + '" && Number(b.quantity) === 5)', "5 EA of " + B)]),
    post("Ask inventory again: still nothing more", ORD + "/" + B + "/reallocate", "tOrders",
         tests=[num("j.reallocated", 1), num(LINE0 + ".backorderedQty", 5, "still 5 backordered"),
                ok(LINE0 + '.reservations.some(r => r.status === "NOT_AVAILABLE")', "the new reservation: NOT_AVAILABLE")]),
    neg("stock expected: not in the past", "POST", ORD + "/" + B + "/expected-supply", "tOrders", 422, "DATE_IN_THE_PAST", {"expectedOn": "2020-01-01"}),
    neg("stock expected: a day is needed", "POST", ORD + "/" + B + "/expected-supply", "tOrders", 400, "VALIDATION_FAILED", {}),
    neg("an agent cannot set the expected day", "POST", ORD + "/" + B + "/expected-supply", "tAgent", 403, "MANAGE_ROLE_REQUIRED", {"expectedOn": "2099-01-31"}),
    post("Stock is expected on 2099-01-31", ORD + "/" + B + "/expected-supply", "tOrders", {"expectedOn": "2099-01-31", "comment": "supplier confirmed"},
         tests=[ok(LINE0 + '.backorders.some(b => b.status === "OPEN" && String(b.expectedSupplyAt).startsWith("2099-01-31"))', "the day is on the backorder")]),
    req("Backorders list shows the day", "GET", "/api/v1/backorders?size=100", "tOrders", None,
        [st(200), J, ok('j.content.some(b => b.orderNumber === "' + B + '" && String(b.expectedSupplyAt).startsWith("2099-01-31"))', "2099-01-31 on " + B)]),
    neg("no such facility to reserve at", "POST", ORD + "/" + B + "/reallocate", "tOrders", 422, "INVALID_REFERENCE", {"shipFromFacilityCode": "DC-NOWHERE"}),
    neg("line 9 is not short", "POST", ORD + "/" + B + "/reallocate", "tOrders", 422, "NOTHING_BACKORDERED", {"lineNumbers": [9]}),
    neg("cancel more than is open", "POST", ORD + "/" + B + "/cancel-line", "tOrders", 422, "CANCEL_MORE_THAN_OPEN",
        '{"lineNumber": 1, "quantity": 99999, "reasonCode": "CUSTOMER_REQUEST"}', idem="om-b-c0-" + R),
    post("Cancel the 5 backordered cloths (nothing to give back)", ORD + "/" + B + "/cancel-line", "tOrders",
         {"lineNumber": 1, "quantity": 5, "reasonCode": "OUT_OF_STOCK", "comment": "customer will reorder"},
         tests=[num(LINE0 + ".cancelledQty", 5), num(LINE0 + ".backorderedQty", 0), eq("j.openBackorders", False),
                ok('j.inventoryCommands.every(c => c.commandType === "ALLOCATE")', "no RELEASE needed")], idem="om-b-c1-" + R),
    req("Same cancellation again (same key): counted once", "POST", ORD + "/" + B + "/cancel-line", "tOrders",
        {"lineNumber": 1, "quantity": 5, "reasonCode": "OUT_OF_STOCK", "comment": "customer will reorder"},
        [st(200), J, num(LINE0 + ".cancelledQty", 5)], idem="om-b-c1-" + R),
    neg("cancelling a whole order needs a comment", "POST", ORD + "/" + B + "/cancel", "tOrders", 400, "VALIDATION_FAILED",
        {"reasonCode": "CUSTOMER_REQUEST"}),
    req("Cancel the rest of " + B + ": stock given back", "POST", ORD + "/" + B + "/cancel", "tOrders", {"reasonCode": "CUSTOMER_REQUEST", "comment": "changed mind"},
        ["const none = Number(pm.collectionVariables.get('clothFree')) === 0;",
         "pm.test(none ? 'HTTP 409 (nothing was free, so the line cancel already cancelled the order)' : 'HTTP 200', () => pm.response.to.have.status(none ? 409 : 200));",
         "if (none) pm.test('errorCode INVALID_TRANSITION', () => pm.expect(pm.response.json().errorCode).to.eql('INVALID_TRANSITION'));"]),
    poll("Inventory gave the stock back", ORD + "/" + B, "tOrders", 'j.status === "CANCELLED" && j.commandSummary.PENDING === 0',
         [ok('j.lines[0].status === "CANCELLED"', "line CANCELLED"),
          ok('Number(pm.collectionVariables.get("clothFree")) === 0 || j.inventoryCommands.some(c => c.commandType === "RELEASE" && c.status === "CONFIRMED")',
             "RELEASE confirmed by inventory")]),
    req("CLOTH-MICROFIBER-3PK is free again in inventory", "GET", "/api/v1/availability?facility=DC-CHI&owner=ACME-US&item=CLOTH-MICROFIBER-3PK", "tInv", None,
        [st(200), J, num("j.allocatable", "{{clothFree}}", "allocatable as before the run")], base=INV),
]

# ----------------------------------------------------------------------------------------------- 6 credit hold
credit = [
    req("Agent takes " + C + " for QM-2001 (credit on hold in customer-master)", "POST", ORD, "tAgent",
        order(C, "QM-2001", [line("COLA-330-CAN", 1, "CS24", 14.40)]), [st(201), J, eq("j.status", "DRAFT")], idem="om-c1-" + R),
    post("Place it: placed, but on a CREDIT hold", ORD + "/" + C + "/place", "tAgent",
         tests=[eq("j.onHold", True), ok('j.holds.some(h => h.holdType === "CREDIT" && h.status === "ACTIVE")', "CREDIT hold ACTIVE"),
                ok('j.holds[0].comment.includes("QM-2001")', "the hold says why")]),
    poll("Stock is reserved all the same", ORD + "/" + C, "tAgent", 'j.status === "ALLOCATED"', [num(LINE0 + ".reservations[0].reserved", 24)]),
    neg("not released while on credit hold", "POST", ORD + "/" + C + "/release", "tOrders", 422, "ORDER_ON_HOLD"),
    neg("no hold of that type to lift", "POST", ORD + "/" + C + "/holds/FRAUD/release", "tFinance", 422, "NO_ACTIVE_HOLD"),
    post("Finance lifts the credit hold", ORD + "/" + C + "/holds/CREDIT/release", "tFinance", {"comment": "paid up"}, tests=[eq("j.onHold", False)]),
    post("Order manager cancels " + C, ORD + "/" + C + "/cancel", "tOrders", {"reasonCode": "CREDIT", "comment": "customer cancelled"}),
    poll("Cancelled; inventory gave the 24 EA back", ORD + "/" + C, "tOrders", 'j.status === "CANCELLED" && j.commandSummary.PENDING === 0',
         [ok('j.inventoryCommands.some(c => c.commandType === "RELEASE" && c.status === "CONFIRMED" && Number(c.result) === 24)', "RELEASE 24 confirmed"),
          setv("keyC", LINE0 + ".reservations[0].allocationKey")]),
    req("inventory-service: the allocation is released", "GET", "/api/v1/allocations/{{keyC}}", "tInv", None,
        [st(200), J, num("j.released", 24), num("j.open", 0)], base=INV),
]

# ----------------------------------------------------------------------------------------------- 6b another warehouse
other = [
    req("DC-NJ has no COLA-330-CAN, DC-CHI has", "GET", "/api/v1/availability/by-facility?owner=ACME-US&item=COLA-330-CAN", "tInv", None,
        [st(200), J, ok('j.facilities[0].facilityCode === "DC-CHI" && Number(j.facilities[0].allocatable) > 100', "DC-CHI has the most"),
         ok('!j.facilities.some(f => f.facilityCode === "DC-NJ" && Number(f.allocatable) > 0)', "none at DC-NJ")], base=INV),
    req("Agent takes " + G + ": 2 cases from DC-NJ", "POST", ORD, "tAgent",
        order(G, "MW-100045", [line("COLA-330-CAN", 2, "CS24", 14.40)], deliveryGroups=[{"groupNumber": 1, "shipFromFacilityCode": "DC-NJ"}]),
        [st(201), J, eq("j.deliveryGroups[0].shipFromFacilityCode", "DC-NJ")], idem="om-g1-" + R),
    post("Place " + G, ORD + "/" + G + "/place", "tAgent"),
    poll("DC-NJ has nothing: all of it is backordered", ORD + "/" + G, "tAgent", 'j.status === "BACKORDERED"', [num(LINE0 + ".backorderedQty", 2)]),
    post("Reserve it at DC-CHI instead", ORD + "/" + G + "/reallocate", "tOrders", {"shipFromFacilityCode": "DC-CHI", "lineNumbers": [1], "comment": "DC-CHI has it"},
         tests=[ok('j.deliveryGroups.some(g => g.shipFromFacilityCode === "DC-CHI")', "a delivery group at DC-CHI")]),
    poll("Reserved at DC-CHI", ORD + "/" + G, "tOrders", 'j.status === "ALLOCATED"',
         [num(LINE0 + ".backorderedQty", 0), ok(LINE0 + '.reservations.some(r => r.facilityCode === "DC-CHI" && Number(r.reserved) === 48)', "48 EA reserved at DC-CHI")]),
    neg("nothing is short any more", "POST", ORD + "/" + G + "/reallocate", "tOrders", 422, "NOTHING_BACKORDERED", {"shipFromFacilityCode": "DC-CHI"}),
    neg("nothing to wait for any more", "POST", ORD + "/" + G + "/expected-supply", "tOrders", 422, "NOTHING_BACKORDERED", {"expectedOn": "2099-01-31"}),
    post("Order manager cancels " + G, ORD + "/" + G + "/cancel", "tOrders", {"reasonCode": "CUSTOMER_REQUEST", "comment": "test order"}),
    poll("Cancelled; DC-CHI has its 48 EA back", ORD + "/" + G, "tOrders", 'j.status === "CANCELLED" && j.commandSummary.PENDING === 0',
         [ok('j.inventoryCommands.some(c => c.commandType === "RELEASE" && c.status === "CONFIRMED" && Number(c.result) === 48)', "RELEASE 48 confirmed")]),
]

# ----------------------------------------------------------------------------------------------- 7 credit under review, drafts cancelled
not_ready = [
    req("Agent drafts " + D + " for SD61-0001 (credit still under REVIEW in customer-master)", "POST", ORD, "tAgent",
        order(D, "SD61-0001", [line("COLA-330-CAN", 1, "CS24", 14.40)]), [st(201), J], idem="om-e1-" + R),
    post("Place it: placed, on a CREDIT hold", ORD + "/" + D + "/place", "tAgent",
         tests=[eq("j.onHold", True), ok('j.holds.some(h => h.holdType === "CREDIT" && h.comment.includes("REVIEW"))', "CREDIT hold: credit is REVIEW")]),
    poll("Reserved while on hold", ORD + "/" + D, "tAgent", 'j.status === "ALLOCATED"'),
    neg("an agent cannot cancel a placed order", "POST", ORD + "/" + D + "/cancel", "tAgent", 403, "MANAGE_ROLE_REQUIRED",
        {"reasonCode": "CUSTOMER_REQUEST", "comment": "x"}),
    post("Order manager cancels " + D, ORD + "/" + D + "/cancel", "tOrders", {"reasonCode": "CREDIT", "comment": "credit review pending"}),
    poll("Cancelled; the 24 EA given back", ORD + "/" + D, "tOrders", 'j.status === "CANCELLED" && j.commandSummary.PENDING === 0',
         [ok('j.inventoryCommands.some(c => c.commandType === "RELEASE" && c.status === "CONFIRMED")', "RELEASE confirmed")]),
    req("Agent drafts " + E, "POST", ORD, "tAgent", order(E, "MW-100045", [line("COLA-330-CAN", 1, "CS24", 14.40)]), [st(201), J], idem="om-f1-" + R),
    post("Agent cancels the draft", ORD + "/" + E + "/cancel", "tAgent", {"comment": "customer changed their mind"},
         tests=[eq("j.status", "CANCELLED"), num("j.inventoryCommands.length", 0, "nothing was ever asked of inventory")]),
    neg("a cancelled draft cannot be placed", "POST", ORD + "/" + E + "/place", "tAgent", 409, "INVALID_TRANSITION"),
]

# ----------------------------------------------------------------------------------------------- 8 lists and dashboard
lists = [
    req("Failed inventory commands (the order manager's work list)", "GET", "/api/v1/inventory-commands/failed", "tOrders", None, [st(200), J]),
    neg("nothing to resend on " + C, "POST", ORD + "/" + C + "/resend", "tOrders", 409, "NOTHING_TO_RESEND"),
    req("Orders of this run by status", "GET", ORD + "?q=SO-" + R + "&size=50", "tViewer", None,
        [st(200), J, num("j.totalElements", 6), ok('j.content.some(o => o.orderNumber === "' + A + '" && ["RELEASED","PARTIALLY_SHIPPED","SHIPPED"].includes(o.status))',
                                                    A + " with the warehouse")]),
    neg("unknown status filter", "GET", ORD + "?status=LOST", "tViewer", 400, "INVALID_FILTER"),
    req("Dashboard after the run", "GET", "/api/v1/dashboard", "tOrders", None, [st(200), J, ok("j.fulfillmentOrders.RELEASED + j.fulfillmentOrders.SHIPPED >= 1", "fulfillment orders with the warehouse")]),
]

# ----------------------------------------------------------------------------------------------- 9 audit
WANTED = ["OrderCreated", "OrderChanged", "OrderPlaced", "OrderStatusChanged", "OrderHoldPlaced", "OrderHoldReleased", "FulfillmentReleased",
          "InventoryCommandConfirmed", "BackordersReallocated", "BackordersExpected", "OrderLineCancelled", "OrderCancellationRequested",
          "OrderCancelled"]
audit = [
    req("Order events are audit evidence (polls audit-service)", "GET",
        "/api/v1/audit-events?sourceService=order-management-service&category=BUSINESS&size=200", "tAuditReader", None,
        [st(200), "const types = (pm.response.json().content || []).map(i => i.eventType);",
         "const wanted = " + json.dumps(WANTED) + ";",
         "const missing = wanted.filter(w => !types.includes(w));",
         "const polls = Number(pm.collectionVariables.get('auditPolls') || 0);",
         "if (missing.length && polls < 15) { pm.collectionVariables.set('auditPolls', polls + 1); const until = Date.now() + 1000; while (Date.now() < until) {} pm.execution.setNextRequest(pm.info.requestName); return; }",
         "pm.collectionVariables.set('auditPolls', 0);",
         "pm.test('in the audit trail: ' + wanted.join(', '), () => pm.expect(missing, 'missing').to.eql([]));"], base="{{auditUrl}}"),
    req("inventory-service names the trusted caller", "GET",
        "/api/v1/audit-events?sourceService=inventory-service&category=BUSINESS&size=100", "tAuditReader", None,
        [st(200), "const items = pm.response.json().content || [];",
         "pm.test('stock reserved by the scm-order-management-service account', () => pm.expect(items.some(i => i.actorClientId === 'scm-order-management-service' && i.actorType === 'SERVICE')).to.be.true);"],
        base="{{auditUrl}}"),
]

clean_up = [
    req("Read {0} (its ETag)".format(CH), "GET", "/api/v1/sales-channels/" + CH, "tSteward", None, [st(200), setv("retireEtag", 'pm.response.headers.get("ETag")')]),
    req("Clean up: retire " + CH + ", nobody should find it in a list to choose from", "POST", "/api/v1/sales-channels/" + CH + "/deactivate", "tSteward",
        {"comment": "Retired: made by an automated test"}, [st(200), J, ok('j.status !== "ACTIVE"', "no longer active")], ifmatch="{{retireEtag}}"),
    poll("Clean up: " + A + " waits at the warehouse", "/api/v1/outbound-orders?q=" + A, "tWarehouse", "j.content.length === 1",
         [ok("j.content.length === 1", "one outbound order"), setv("obA", "j.content[0].outboundNumber")], base="{{outboundUrl}}"),
    post("Clean up: the warehouse cancels it before picking", "/api/v1/outbound-orders/{{obA}}/cancel", "tWarehouse", {"reasonCode": "OTHER", "comment": "end of a test"},
         base="{{outboundUrl}}"),
    poll("Clean up: its lines wait for stock again", ORD + "/" + A, "tOrders", 'j.status === "BACKORDERED"', [eq("j.status", "BACKORDERED")]),
    post("Clean up: " + A + " is cancelled", ORD + "/" + A + "/cancel", "tOrders", {"reasonCode": "CUSTOMER_REQUEST", "comment": "end of a test"}, tests=[eq("j.status", "CANCELLED")]),
]

folders = [("0 Tokens", tokens), ("1 Tenant scope & roles", scope), ("2 Sales channels", channels), ("3 Drafts", drafts),
           ("4 Place, hold, release", place_ship), ("5 Backorders and cancellation", backorders), ("6 Another warehouse", other), ("6b Credit hold", credit),
           ("7 Credit review, draft cancel", not_ready), ("8 Lists", lists), ("9 Audit evidence", audit), ("10 Clean up", clean_up)]

coll = {"info": {"name": "order-management-service",
                 "description": "Rollingstone SCM order management: tenant scope and roles; sales channels (four eyes); drafts checked against the "
                                "channel, customer-master, enterprise, reference and item (units), idempotent, ETag-guarded; placing with customer "
                                "readiness, inventory reservations in base units through the command log, holds, release to the warehouse "
                                "(hand-off to warehouse-outbound, resend); backorders, reallocation (also at another warehouse), the day stock is expected, and cancellation giving stock back; "
                                "a credit hold from customer-master; an account that cannot order; audit evidence. Run with "
                                "tools/api-testing/run-order-management-service.sh (secrets from infrastructure/.env).",
                 "schema": "https://schema.getpostman.com/json/collection/v2.1.0/collection.json"},
        "item": [{"name": n, "item": items} for n, items in folders],
        "variable": [{"key": "runId", "value": ""}]}

env = {"name": "order-management-service local", "values": [
    {"key": "baseUrl", "value": "http://localhost:7114", "enabled": True},
    {"key": "inventoryUrl", "value": "http://localhost:7111", "enabled": True},
    {"key": "auditUrl", "value": "http://localhost:7102", "enabled": True},
    {"key": "outboundUrl", "value": "http://localhost:7115", "enabled": True},
    {"key": "tokenUrl", "value": "http://localhost:8080/realms/rollingstone-scm/protocol/openid-connect/token", "enabled": True}]
    + [{"key": t[3], "value": "", "type": "secret", "enabled": True} for t in TOKENS]
    + [{"key": "auditSecurityAdminSecret", "value": "", "type": "secret", "enabled": True}]}

os.makedirs(OUT, exist_ok=True)
with open(os.path.join(OUT, "order-management-service.postman_collection.json"), "w") as f:
    json.dump(coll, f, indent=1)
    f.write("\n")
with open(os.path.join(OUT, "local.postman_environment.json"), "w") as f:
    json.dump(env, f, indent=2)
    f.write("\n")
print(sum(len(i) for _, i in folders), "requests in", len(folders), "folders")
