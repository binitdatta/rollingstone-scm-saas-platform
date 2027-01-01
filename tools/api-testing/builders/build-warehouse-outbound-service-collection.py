#!/usr/bin/env python3
"""Generates postman/warehouse-outbound-service/ (the collection and the local environment) from this file.

Edit the requests here, not in the JSON: the JSON is overwritten.

    python3 tools/api-testing/builders/build-warehouse-outbound-service-collection.py
    cd tools/api-testing && ./run-warehouse-outbound-service.sh

The run drives the whole outbound loop through both services and Kafka:
  order-management releases order A (1 CS24 + 6 EA of COLA-330-CAN from DC-CHI) -> FulfillmentReleased ->
  warehouse-outbound makes outbound order A (OutboundAccepted -> the hand-off in order-management is ACCEPTED) ->
  holds, release to picking (pick run, work per location, a pick line per reserved balance) -> claims, a short pick of
  2 EA (inventory releases them from the balance; order-management shrinks the line and backorders 2 EA) and pick
  confirms into one tote (inventory issues each pick) -> hand-off to staging: STAGED -> OutboundStaged -> shipping-service
  makes the shipment; the run books it with SBX/GROUND, manifests it and closes the manifest -> ShipmentShipped -> the
  order is SHIPPED here and order-management counts it shipped; it then cancels the backordered 2 EA and closes the order.
  Order B (3 EA) shows cancellations before picking: one EA of its line, then the whole order (stock given back).
Which balances hold the stock changes from run to run, so the picks are found at run time (pm.sendRequest over the
work of the order). Each run issues 28 EA of COLA-330-CAN at DC-CHI. Python standard library only.
"""
import json, os, re, sys

ROOT = sys.argv[1] if len(sys.argv) > 1 else os.path.abspath(os.path.join(os.path.dirname(__file__), "..", "..", ".."))
OUT = os.path.join(ROOT, "postman", "warehouse-outbound-service")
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


def skip_unless(var):
    """Pre-request: skip this request when the collection variable is empty (e.g. a pick line without an LPN)."""
    return [f'if (!pm.collectionVariables.get("{var}")) {{ pm.execution.skipRequest(); }}']


# ----------------------------------------------------------------------------------------------- tokens
WO = "scm-warehouse-outbound-service"
OM = "scm-order-management-service"
SHIP = "scm-shipping-service"
TOKENS = [  # (label, var, client id, secret var, role, tenant, audience)
    ("ACME warehouse associate", "tAssoc", "scm-test-wo-acme-associate", "acmeAssociateSecret", "warehouse-associate", ACME, WO),
    ("ACME second associate", "tAssoc2", "scm-test-wo-acme-associate2", "acmeAssociate2Secret", "warehouse-associate", ACME, WO),
    ("ACME warehouse supervisor", "tSup", "scm-test-wo-acme-supervisor", "acmeSupervisorSecret", "warehouse-supervisor", ACME, WO),
    ("ACME warehouse manager", "tMgr", "scm-test-wo-acme-manager", "acmeManagerSecret", "warehouse-manager", ACME, WO),
    ("ACME tenant-admin", "tAdmin", "scm-test-wo-acme-admin", "acmeAdminSecret", "tenant-admin", ACME, WO),
    ("ACME viewer", "tViewer", "scm-test-wo-acme-viewer", "acmeViewerSecret", "tenant-viewer", ACME, WO),
    ("ACME steward", "tSteward", "scm-test-wo-acme-steward", "acmeStewardSecret", "mdm-data-steward", ACME, WO),
    ("ACME approver", "tApprover", "scm-test-wo-acme-approver", "acmeApproverSecret", "mdm-approver", ACME, WO),
    ("GLOBEX warehouse manager", "tGlobex", "scm-test-wo-globex-manager", "globexManagerSecret", "warehouse-manager", GLOBEX, WO),
    ("INITECH viewer", "tInitech", "scm-test-wo-initech-viewer", "initechViewerSecret", "tenant-viewer", INITECH, WO),
    ("platform admin", "tPAdmin", "scm-test-wo-platform-admin", "platformAdminSecret", "platform-admin", None, WO),
    ("platform steward", "tPSteward", "scm-test-wo-platform-steward", "platformStewardSecret", "mdm-data-steward", None, WO),
    ("platform approver", "tPApprover", "scm-test-wo-platform-approver", "platformApproverSecret", "mdm-approver", None, WO),
    ("platform support", "tPSupport", "scm-test-wo-platform-support", "platformSupportSecret", "platform-support", None, WO),
    ("order manager (order-management)", "tOrders", "scm-test-om-acme-orders", "omOrdersSecret", "order-manager", ACME, OM),
    ("inventory associate (reads stock)", "tInv", "scm-test-inventory-acme-associate", "invAssociateSecret", "warehouse-associate", ACME,
     "scm-inventory-service"),
    ("shipping associate (shipping-service)", "tShipAssoc", "scm-test-ship-acme-associate", "shipAssociateSecret", "warehouse-associate", ACME, SHIP),
    ("shipping supervisor (shipping-service)", "tShipSup", "scm-test-ship-acme-supervisor", "shipSupervisorSecret", "warehouse-supervisor", ACME, SHIP),
]

RUN_PRE = [
    "const run = Date.now().toString(36).toUpperCase();",
    'pm.collectionVariables.set("runId", run);',
]


def token(label, var, cid, secret, role, tenant, audience, first=False):
    tests = [st(200), "const t = pm.response.json().access_token;", setv(var, "t"),
             "const claims = JSON.parse(Buffer.from(t.split('.')[1], 'base64').toString());",
             f'pm.test("audience includes {audience}", () => pm.expect([].concat(claims.aud)).to.include("{audience}"));',
             f'pm.test("roles include {role}", () => pm.expect(claims.roles).to.include("{role}"));']
    tests.append(eq("claims.tenant_id", tenant, "tenant_id claim") if tenant else
                 'pm.test("no tenant_id claim", () => pm.expect(claims.tenant_id).to.be.undefined);')
    if var in ("tAssoc", "tAssoc2"):
        tests.append(setv(var + "Name", "claims.preferred_username || claims.sub"))  # the worker: username, else the subject
    return {"name": "Token: " + label,
            "request": {"method": "POST", "header": [{"key": "Content-Type", "value": "application/x-www-form-urlencoded"}],
                        "body": {"mode": "urlencoded", "urlencoded": [
                            {"key": "grant_type", "value": "client_credentials"}, {"key": "client_id", "value": cid},
                            {"key": "client_secret", "value": "{{" + secret + "}}"}]},
                        "url": {"raw": "{{tokenUrl}}", "host": ["{{tokenUrl}}"]}, "auth": {"type": "noauth"},
                        "description": f"client_credentials token for `{cid}`. The secret is injected from infrastructure/.env by "
                                       "tools/api-testing/run-warehouse-outbound-service.sh."},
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


def poll(name, path, token, cond, tests=(), base="{{baseUrl}}", tries=25):
    """GET until cond (a JS expression over j) holds, at most `tries` times one second apart, then run the tests."""
    return req(name, "GET", path, token, None,
               [st(200), J, f"const done = ({cond});", "const n = Number(pm.collectionVariables.get('polls') || 0);",
                f"if (!done && n < {tries}) {{ pm.collectionVariables.set('polls', n + 1); const until = Date.now() + 1000; while (Date.now() < until) {{}} pm.execution.setNextRequest(pm.info.requestName); return; }}",
                "pm.collectionVariables.set('polls', 0);", ok("done", "reached: " + cond)] + list(tests), base=base)


def poll_found(name, path, token, tests=(), base="{{baseUrl}}", tries=25):
    """GET until it stops answering 404 (another service has not made it yet), then expect 200 and run the tests."""
    return req(name, "GET", path, token, None,
               ["const n = Number(pm.collectionVariables.get('polls') || 0);",
                f"if (pm.response.code === 404 && n < {tries}) {{ pm.collectionVariables.set('polls', n + 1); const until = Date.now() + 1000; while (Date.now() < until) {{}} pm.execution.setNextRequest(pm.info.requestName); return; }}",
                "pm.collectionVariables.set('polls', 0);", st(200), J] + list(tests), base=base)


R = "{{runId}}"
A, B = ("SO-" + R + "-W" + x for x in "AB")
OB = "/api/v1/outbound-orders"
PW = "/api/v1/pick-work"
OMU = "{{omUrl}}"
INV = "{{inventoryUrl}}"
SHU = "{{shippingUrl}}"
TOTE = "T" + R
SHIP_TO = {"name": "Midwest Grocers DC", "line1": "2400 Channahon Rd", "city": "Joliet", "subdivision": "US-IL", "postalCode": "60436",
           "countryCode": "US"}
LINE1 = "j.lines.find(l => l.lineNumber === 1)"
LINE2 = "j.lines.find(l => l.lineNumber === 2)"


def line(item, qty, uom, price, n):
    return {"itemCode": item, "quantity": qty, "uomCode": uom, "unitPrice": price, "lineNumber": n}


def om_order(number, lines):
    return {"orderNumber": number, "channelCode": "WEB", "customerAccountNumber": "MW-100045", "legalEntityCode": "ACME-US", "currencyCode": "USD",
            "shipTo": SHIP_TO, "lines": lines}


def om_release(number, lines, fvar, ovar, tag):
    """order-management: draft, place, wait for inventory, release; then wait for warehouse-outbound's outbound order."""
    return [
        post("order-management: draft " + number, "/api/v1/orders", "tOrders", om_order(number, lines), code=201, base=OMU, idem="wo-om-" + tag + "-" + R),
        post("order-management: place " + number, "/api/v1/orders/" + number + "/place", "tOrders", {"comment": "warehouse-outbound run"}, base=OMU),
        poll("order-management: inventory reserved " + number, "/api/v1/orders/" + number, "tOrders", 'j.status === "ALLOCATED"', base=OMU),
        post("order-management: release " + number + " to the warehouse", "/api/v1/orders/" + number + "/release", "tOrders", {"comment": "go"},
             tests=[eq("j.status", "RELEASED"), eq("j.fulfillments[0].handoff[0].status", "WAITING", "hand-off WAITING until the warehouse answers"),
                    setv(fvar, "j.fulfillments[0].fulfillmentNumber")], base=OMU),
        poll("warehouse-outbound made the outbound order for " + number + " (FulfillmentReleased over Kafka)", OB + "?q={{" + fvar + "}}", "tViewer",
             "j.totalElements === 1", [setv(ovar, "j.content[0].outboundNumber"), eq("j.content[0].status", "RECEIVED")]),
    ]


# ----------------------------------------------------------------------------------------------- 1 scope and roles
scope = [
    req("NEG No token", "GET", OB, None, None,
        [st(401), err("AUTHENTICATION_REQUIRED"),
         'pm.test("RFC 9457 problem+json", () => pm.expect(pm.response.headers.get("Content-Type")).to.include("application/problem+json"));']),
    req("Who am I: associate", "GET", "/api/v1/me", "tAssoc", None,
        [st(200), J, eq("j.tenantId", ACME), ok('j.capabilities.includes("PICK") && !j.capabilities.includes("SHIP")', "picks; shipping is shipping-service's"),
         ok('!j.capabilities.includes("RELEASE") && !j.capabilities.includes("SUPERVISE")', "does not release or supervise")]),
    req("Who am I: supervisor", "GET", "/api/v1/me", "tSup", None,
        [st(200), J, ok('["RELEASE","PICK","SUPERVISE"].every(c => j.capabilities.includes(c))', "releases, picks, supervises"),
         ok('!j.capabilities.includes("SETUP_EDIT")', "no setup")]),
    req("Who am I: manager", "GET", "/api/v1/me", "tMgr", None,
        [st(200), J, ok('["SETUP_EDIT","SETUP_APPROVE","RELEASE","PICK","SUPERVISE"].every(c => j.capabilities.includes(c))', "everything")]),
    req("Who am I: viewer", "GET", "/api/v1/me", "tViewer", None,
        [st(200), J, ok('!["RELEASE","PICK"].some(c => j.capabilities.includes(c))', "reads only")]),
    req("Dashboard (supervisor)", "GET", "/api/v1/dashboard", "tSup", None,
        [st(200), J, ok('j.outboundOrders !== undefined && j.pickWork !== undefined && j.inventoryCommands !== undefined', "outbound, picking, commands")]),
    req("GLOBEX sees none of ACME's outbound orders", "GET", OB + "?size=100", "tGlobex", None,
        [st(200), J, ok('j.content.every(o => o.ownerCode !== "ACME-US")', "no ACME order")]),
]

# ----------------------------------------------------------------------------------------------- 2 pick strategies (setup)
PS = "PS" + R
setup = [
    req("Pick strategies: the platform's DISCRETE and Chicago's own", "GET", "/api/v1/pick-strategies", "tViewer", None,
        [st(200), J, ok('j.content.some(s => s.code === "DC-CHI-DISCRETE" && s.facilityCode === "DC-CHI" && s.stagingLocation === "WH-CHI-STG-OUT-STG-01")',
                        "DC-CHI-DISCRETE stages at WH-CHI-STG-OUT-STG-01")]),
    neg("an associate cannot define strategies", "POST", "/api/v1/pick-strategies", "tAssoc", 403, "SETUP_EDIT_ROLE_REQUIRED",
        {"code": PS, "name": "x", "method": "DISCRETE", "containerType": "TOTE"}, idem="wo-ps0-" + R),
    neg("unknown method", "POST", "/api/v1/pick-strategies", "tSteward", 422, "UNKNOWN_METHOD",
        {"code": PS, "name": "x", "method": "WAVE", "containerType": "TOTE"}, idem="wo-ps1-" + R),
    neg("unknown container type", "POST", "/api/v1/pick-strategies", "tSteward", 422, "UNKNOWN_CONTAINER_TYPE",
        {"code": PS, "name": "x", "method": "DISCRETE", "containerType": "BUCKET"}, idem="wo-ps2-" + R),
    neg("a staging location needs a facility", "POST", "/api/v1/pick-strategies", "tSteward", 422, "STAGING_NEEDS_FACILITY",
        {"code": PS, "name": "x", "method": "DISCRETE", "containerType": "TOTE", "stagingLocation": "WH-CHI-STG-OUT-STG-01"}, idem="wo-ps3-" + R),
    neg("unknown staging location (warehouse-config)", "POST", "/api/v1/pick-strategies", "tSteward", 422, "UNKNOWN_LOCATION",
        {"code": PS, "name": "x", "method": "DISCRETE", "containerType": "TOTE", "facilityCode": "DC-CHI", "stagingLocation": "WH-CHI-NOPE-" + R},
        idem="wo-ps4-" + R),
    req("Steward drafts " + PS + " (tenant-wide, cartons)", "POST", "/api/v1/pick-strategies", "tSteward",
        {"code": PS, "name": "Cartons " + R, "method": "DISCRETE", "containerType": "CARTON"},
        [st(201), J, eq("j.status", "DRAFT"), setv("psEtag", 'pm.response.headers.get("ETag")')], idem="wo-ps5-" + R),
    neg("the steward cannot approve", "POST", "/api/v1/pick-strategies/" + PS + "/approve", "tSteward", 403, "APPROVER_ROLE_REQUIRED",
        {"comment": "x"}, ifmatch="{{psEtag}}"),
    req("Approver rejects it (it never competes with DC-CHI-DISCRETE)", "POST", "/api/v1/pick-strategies/" + PS + "/reject", "tApprover",
        {"comment": "not needed"}, [st(200), J, ok('j.status !== "ACTIVE"', "not active")], ifmatch="{{psEtag}}"),
    neg("a template strategy cannot name a facility", "POST", "/api/v1/pick-strategies", "tPSteward", 422, "NO_FACILITY_IN_TEMPLATE",
        {"code": "T" + PS, "name": "x", "method": "DISCRETE", "containerType": "TOTE", "facilityCode": "DC-CHI"}, idem="wo-ps6-" + R),
]

# ----------------------------------------------------------------------------------------------- 3 intake (Kafka from order-management)
intake = om_release(A, [line("COLA-330-CAN", 1, "CS24", 14.40, 1), line("COLA-330-CAN", 6, "EA", 0.65, 2)], "fA", "obA", "a") + [
    req("Outbound order A: what order-management sent", "GET", OB + "/{{obA}}", "tViewer", None,
        [st(200), J, eq("j.status", "RECEIVED"), eq("j.orderNumber", A), eq("j.fulfillmentNumber", "{{fA}}"), eq("j.sourceSystem", "ORDER_MANAGEMENT"),
         eq("j.facilityCode", "DC-CHI"), eq("j.ownerCode", "ACME-US"), eq("j.customerCode", "MW-100045"), eq("j.channelCode", "WEB"),
         eq("j.shipTo.city", "Joliet"), eq("j.shipTo.countryCode", "US"), num("j.lines.length", 2), eq("j.onHold", False),
         num("j.lines[0].requested", 24, "line 1: 24 EA (base units)"), eq("j.lines[0].baseUom", "EA"), eq("j.lines[0].orderUom", "CS24"),
         num("j.lines[0].requestedInOrderUnits", 1, "= 1 CS24"), num("j.lines[1].requested", 6),
         ok('j.lines.every(l => l.allocationKey && l.allocationKey.startsWith("OM-"))', "every line names order-management's allocation key"),
         setv("keyA1", "j.lines[0].allocationKey"), setv("keyA2", "j.lines[1].allocationKey"), setv("obAId", "j.id")]),
    poll("order-management: the hand-off is ACCEPTED (OutboundAccepted over Kafka)", "/api/v1/fulfillment-orders/{{fA}}", "tOrders",
         'j.handoff[0].status === "ACCEPTED"', [ok('Number(j.handoff[0].externalReference) === Number(pm.collectionVariables.get("obAId"))',
                                                  "external reference = the outbound order's id")], base=OMU),
    req("Outbound orders list", "GET", OB + "?status=RECEIVED&q={{obA}}", "tViewer", None, [st(200), J, num("j.totalElements", 1)]),
    neg("GLOBEX cannot open it", "GET", OB + "/{{obA}}", "tGlobex", 404, "RESOURCE_NOT_FOUND"),
    neg("unknown outbound order", "GET", OB + "/OB-NONE-" + R, "tViewer", 404, "RESOURCE_NOT_FOUND"),
]

# ----------------------------------------------------------------------------------------------- 4 holds and release
release = [
    neg("an associate cannot place holds", "POST", OB + "/{{obA}}/holds", "tAssoc", 403, "RELEASE_ROLE_REQUIRED",
        {"holdType": "QUALITY", "reasonCode": "CHECK"}),
    neg("a viewer cannot write at all (URL rule)", "POST", OB + "/{{obA}}/holds", "tViewer", 403, "ACCESS_DENIED",
        {"holdType": "QUALITY", "reasonCode": "CHECK"}),
    post("Supervisor puts A on a QUALITY hold", OB + "/{{obA}}/holds", "tSup", {"holdType": "QUALITY", "reasonCode": "SEAL_CHECK", "comment": "check the seals"},
         tests=[eq("j.onHold", True), ok('j.holds.some(h => h.holdType === "QUALITY" && h.status === "ACTIVE")', "QUALITY hold ACTIVE")]),
    neg("one active hold per type", "POST", OB + "/{{obA}}/holds", "tSup", 409, "ALREADY_ON_HOLD", {"holdType": "QUALITY", "reasonCode": "AGAIN"}),
    neg("unknown hold type", "POST", OB + "/{{obA}}/holds", "tSup", 422, "UNKNOWN_HOLD_TYPE", {"holdType": "WEATHER", "reasonCode": "RAIN"}),
    neg("nothing is released to picking while on hold", "POST", OB + "/{{obA}}/release", "tSup", 409, "ON_HOLD", {"comment": "go"}),
    post("Supervisor lifts the hold", OB + "/{{obA}}/holds/QUALITY/release", "tSup", {"comment": "seals fine"}, tests=[eq("j.onHold", False)]),
    neg("no such hold to lift", "POST", OB + "/{{obA}}/holds/QUALITY/release", "tSup", 409, "NOT_ON_HOLD", {"comment": "again"}),
    neg("an associate cannot release to picking", "POST", OB + "/{{obA}}/release", "tAssoc", 403, "RELEASE_ROLE_REQUIRED", {"comment": "go"}),
    post("Supervisor releases A to picking (DC-CHI-DISCRETE)", OB + "/{{obA}}/release", "tSup", {"comment": "wave 1"},
         tests=[eq("j.status", "RELEASED"), num("j.pickRuns.length", 1), eq("j.pickRuns[0].strategy", "DC-CHI-DISCRETE"),
                ok("j.pickRuns[0].work.length >= 1", "pick work per location"),
                ok('j.lines.every(l => (l.allocation || []).reduce((t, a) => t + Number(a.reserved), 0) === Number(l.requested))', "inventory holds every line in full"),
                setv("w1", "j.pickRuns[0].work[0].workNumber")]),
    neg("released twice", "POST", OB + "/{{obA}}/release", "tSup", 409, "INVALID_TRANSITION", {"comment": "again"}),
    neg("lines are not cancelled here once picking started", "POST", OB + "/{{obA}}/lines/1/cancel", "tSup", 409, "INVALID_TRANSITION",
        {"quantity": 1, "reasonCode": "CUSTOMER_REQUEST"}),
]

# ----------------------------------------------------------------------------------------------- 5 picking
# Which balances (locations) hold the stock is only known now: read every work of the order and pick the short-pick target -
# a pick line of order line 2 (EA) with at least 2 EA open.
PLAN = [st(200), J,
        "const works = ((j.pickRuns[0] || {}).work || []).map(w => w.workNumber);",
        'pm.test("pick work to do", () => pm.expect(works.length).to.be.above(0));',
        "const found = []; let done = 0;",
        "works.forEach(w => pm.sendRequest({url: pm.variables.get('baseUrl') + '/api/v1/pick-work/' + encodeURIComponent(w), method: 'GET',",
        "    header: {Authorization: 'Bearer ' + pm.collectionVariables.get('tAssoc')}}, (e, r) => {",
        "  if (!e && r.code === 200) { r.json().pickLines.forEach(p => found.push(Object.assign({work: w}, p))); }",
        "  done++;",
        "  if (done === works.length) {",
        "    const s = found.find(p => p.orderLineNumber === 2 && Number(p.open) >= 2);",
        '    pm.test("a pick line of order line 2 with 2 EA or more open", () => pm.expect(s).to.exist);',
        '    pm.test("every pick line names a location and a balance", () => pm.expect(found.every(p => p.location && p.balanceId)).to.be.true);',
        "    if (s) {",
        "      pm.collectionVariables.set('wS', s.work); pm.collectionVariables.set('plS', s.id); pm.collectionVariables.set('openS', Number(s.open));",
        "      pm.collectionVariables.set('restS', Number(s.open) - 2); pm.collectionVariables.set('overS', Number(s.open) + 1);",
        "      pm.collectionVariables.set('lotS', s.lotCode || ''); pm.collectionVariables.set('lpnS', s.lpn || '');",
        "      pm.collectionVariables.set('restSOrEmpty', Number(s.open) > 2 ? '1' : '');",
        "    }",
        "  }",
        "}));"]

# The rest of the picks, one confirm per open pick line, until nothing is open (at most 30 rounds).
NEXT = [st(200), J,
        "const works = ((j.pickRuns[0] || {}).work || []).map(w => w.workNumber);",
        "const rounds = Number(pm.collectionVariables.get('rounds') || 0);",
        "const open = []; let done = 0;",
        "works.forEach(w => pm.sendRequest({url: pm.variables.get('baseUrl') + '/api/v1/pick-work/' + encodeURIComponent(w), method: 'GET',",
        "    header: {Authorization: 'Bearer ' + pm.collectionVariables.get('tAssoc')}}, (e, r) => {",
        "  if (!e && r.code === 200) { r.json().pickLines.filter(p => Number(p.open) > 0).forEach(p => open.push(Object.assign({work: w}, p))); }",
        "  done++;",
        "  if (done === works.length) {",
        "    if (open.length && rounds < 30) {",
        "      const p = open[0];",
        "      pm.collectionVariables.set('rounds', rounds + 1);",
        "      pm.collectionVariables.set('curWork', p.work); pm.collectionVariables.set('curLine', p.id); pm.collectionVariables.set('curQty', Number(p.open));",
        "      pm.execution.setNextRequest('Loop: associate picks the next open pick line');",
        "    } else {",
        "      pm.collectionVariables.set('rounds', 0);",
        '      pm.test("nothing left to pick", () => pm.expect(open.length).to.eql(0));',
        "      pm.execution.setNextRequest('Wait: inventory confirmed every pick');",
        "    }",
        "  }",
        "}));"]

picking = [
    req("Plan the picks (every pick line of A's work)", "GET", OB + "/{{obA}}", "tAssoc", None, PLAN),
    req("Pick work list: {{wS}} is OPEN, nobody's", "GET", PW + "?q={{wS}}", "tAssoc", None,
        [st(200), J, num("j.totalElements", 1), eq("j.content[0].status", "OPEN"), ok("!j.content[0].worker", "nobody's")]),
    post("Associate claims {{wS}}", PW + "/{{wS}}/claim", "tAssoc", {},
         tests=[eq("j.status", "ASSIGNED"), eq("j.worker", "{{tAssocName}}", "assigned to the associate")]),
    neg("the second associate cannot claim it", "POST", PW + "/{{wS}}/claim", "tAssoc2", 409, "WORK_ASSIGNED_TO_OTHER", {}),
    neg("the second associate cannot pick on it", "POST", PW + "/{{wS}}/confirm", "tAssoc2", 409, "WORK_ASSIGNED_TO_OTHER",
        '{"pickLineId": {{plS}}, "quantity": 1, "containerBarcode": "' + TOTE + '"}', idem="wo-x1-" + R),
    neg("an associate cannot assign work to someone else", "POST", PW + "/{{wS}}/claim", "tAssoc", 403, "SUPERVISOR_ONLY",
        {"worker": "someone.else"}),
    neg("pick more than the line holds", "POST", PW + "/{{wS}}/confirm", "tAssoc", 422, "OVER_PICK",
        '{"pickLineId": {{plS}}, "quantity": {{overS}}, "containerBarcode": "' + TOTE + '"}', idem="wo-x2-" + R),
    neg("a serial number for goods without one", "POST", PW + "/{{wS}}/confirm", "tAssoc", 422, "NOT_SERIALIZED",
        '{"pickLineId": {{plS}}, "quantity": 1, "containerBarcode": "' + TOTE + '", "serialNumbers": ["X-1"]}', idem="wo-x6-" + R),
    req("NEG scanned the wrong lot", "POST", PW + "/{{wS}}/confirm", "tAssoc",
        '{"pickLineId": {{plS}}, "quantity": 1, "containerBarcode": "' + TOTE + '", "lotCode": "LOT-NOPE-' + R + '"}',
        [st(422), err("WRONG_LOT")], idem="wo-x3-" + R, pre=skip_unless("lotS")),
    req("NEG scanned the wrong LPN", "POST", PW + "/{{wS}}/confirm", "tAssoc",
        '{"pickLineId": {{plS}}, "quantity": 1, "containerBarcode": "' + TOTE + '", "lpn": "LPN-NOPE-' + R + '"}',
        [st(422), err("WRONG_LPN")], idem="wo-x4-" + R, pre=skip_unless("lpnS")),
    neg("unknown short reason", "POST", PW + "/{{wS}}/short", "tAssoc", 422, "UNKNOWN_SHORT_REASON",
        '{"pickLineId": {{plS}}, "quantity": 2, "reasonCode": "ALIENS"}'),
    neg("short more than open", "POST", PW + "/{{wS}}/short", "tAssoc", 422, "SHORT_MORE_THAN_OPEN",
        '{"pickLineId": {{plS}}, "quantity": {{overS}}, "reasonCode": "DAMAGED"}'),
    req("Associate reports 2 EA DAMAGED (short pick)", "POST", PW + "/{{wS}}/short", "tAssoc",
        '{"pickLineId": {{plS}}, "quantity": 2, "reasonCode": "DAMAGED", "comment": "two crushed cans"}',
        [st(200), J, ok('j.shortPicks.some(s => Number(s.quantity) === 2 && s.reasonCode === "DAMAGED")', "short pick recorded"),
         ok('j.pickLines.some(p => p.id === Number(pm.collectionVariables.get("plS")) && Number(p.short) === 2)', "the pick line shows 2 short")]),
    req("Associate picks the rest of that line into tote " + TOTE + " (lot and LPN scanned)", "POST", PW + "/{{wS}}/confirm", "tAssoc",
        '{"pickLineId": {{plS}}, "quantity": {{restS}}, "containerBarcode": "' + "t" + R + '", "lotCode": "{{lotS}}", "lpn": "{{lpnS}}"}',
        [st(200), J, ok('j.pickLines.some(p => p.id === Number(pm.collectionVariables.get("plS")) && Number(p.open) === 0)', "line done"),
         ok('j.openContainers.includes(pm.variables.replaceIn("' + TOTE + '"))', "tote barcode in upper case, OPEN")],
        idem="wo-c1-" + R, pre=skip_unless("restSOrEmpty")),
    req("Same scan again (same key): counted once", "POST", PW + "/{{wS}}/confirm", "tAssoc",
        '{"pickLineId": {{plS}}, "quantity": {{restS}}, "containerBarcode": "' + "t" + R + '", "lotCode": "{{lotS}}", "lpn": "{{lpnS}}"}',
        [st(200), ok('pm.response.headers.get("Idempotent-Replayed") === "true"', "Idempotent-Replayed: true")],
        idem="wo-c1-" + R, pre=skip_unless("restSOrEmpty")),
    neg("nothing left on that line", "POST", PW + "/{{wS}}/confirm", "tAssoc", 409, "NOTHING_OPEN",
        '{"pickLineId": {{plS}}, "quantity": 1, "containerBarcode": "' + TOTE + '"}', idem="wo-x5-" + R),
    req("Loop: find the next open pick line", "GET", OB + "/{{obA}}", "tAssoc", None, NEXT),
    req("Loop: associate picks the next open pick line", "POST", PW + "/{{curWork}}/confirm", "tAssoc",
        '{"pickLineId": {{curLine}}, "quantity": {{curQty}}, "containerBarcode": "' + TOTE + '"}',
        [st(200), "pm.execution.setNextRequest('Loop: find the next open pick line');"], idem="wo-l-{{curLine}}-" + R),
    poll("Wait: inventory confirmed every pick", OB + "/{{obA}}", "tSup",
         'j.status === "PICKED" && j.inventoryCommands.every(c => c.status === "CONFIRMED")',
         [num(LINE2 + ".short", 2, "line 2: 2 EA short"), num(LINE2 + ".picked", 4), num(LINE1 + ".picked", 24),
          ok('j.shortages.length === 1 && j.shortages[0].reasonCode === "SHORT_PICK"', "one shortage: the short pick (nothing NOT_RESERVED)"),
          ok('j.inventoryCommands.filter(c => c.type === "RELEASE").length === 1', "one RELEASE (the short pick)"),
          ok('j.inventoryCommands.filter(c => c.type === "ISSUE").every(c => c.balanceId)', "every ISSUE names its balance"),
          ok('j.pickRuns[0].work.every(w => w.status === "COMPLETED")', "every work COMPLETED")]),
    req("The last pick, for the next two requests", "GET", PW + "/{{curWork}}", "tSup", None,
        [st(200), J, ok("j.pickLines.every(p => p.serialRequired === false)", "cola has no serial numbers"), setv("pickS", "j.confirmations[0].id")]),
    neg("an associate cannot correct the serial numbers of a pick", "POST", PW + "/{{curWork}}/picks/{{pickS}}/serials", "tAssoc", 403, "SUPERVISE_ROLE_REQUIRED",
        {"serialNumbers": ["X-1"]}),
    neg("a pick inventory booked keeps its serial numbers", "POST", PW + "/{{curWork}}/picks/{{pickS}}/serials", "tSup", 409, "PICK_NOT_FAILED",
        {"serialNumbers": ["X-1"]}),
    req("inventory-service: line 2 allocation issued 4, released 2", "GET", "/api/v1/allocations/{{keyA2}}", "tInv", None,
        [st(200), J, num("j.issued", 4), num("j.released", 2)], base=INV),
    req("inventory-service: line 1 allocation issued 24", "GET", "/api/v1/allocations/{{keyA1}}", "tInv", None,
        [st(200), J, num("j.issued", 24)], base=INV),
    poll("order-management: line 2 backordered 2 EA, its fulfillment line now 4 (OutboundShorted)", "/api/v1/orders/" + A, "tOrders",
         "Number(j.lines.find(l => l.lineNumber === 2).backorderedQty || 0) === 2 && Number(j.lines.find(l => l.lineNumber === 2).reservations[0].issued) === 4",
         [num(LINE2 + ".reservations[0].released", 2), ok("Number(" + LINE2 + ".reservations[0].issued) === 4", "issued 4 mirrored (OutboundPicked)")],
         base=OMU),
    req("order-management: the fulfillment order records picks and the short", "GET", "/api/v1/fulfillment-orders/{{fA}}", "tOrders", None,
        [st(200), J, num("j.lines.find(l => l.lineNumber === 2).quantity", 4), eq("j.status", "RELEASED")], base=OMU),
    neg("a finished work cannot be unassigned", "POST", PW + "/{{wS}}/unassign", "tSup", 409, "INVALID_TRANSITION", {}),
]

# ----------------------------------------------------------------------------------------------- 6 hand-off, shipped by shipping-service
SH = "/api/v1/shipments/{{shipA}}"
ship = [
    neg("unknown container", "POST", "/api/v1/containers/NOPE-" + R + "/handoff", "tAssoc", 404, "RESOURCE_NOT_FOUND", {}),
    neg("a staging location of another kind is refused", "POST", "/api/v1/containers/" + TOTE + "/handoff", "tAssoc", 422, "UNKNOWN_LOCATION",
        {"location": "WH-CHI-NOPE-" + R}),
    post("Associate hands tote " + TOTE + " off at the strategy's staging location", "/api/v1/containers/" + TOTE + "/handoff", "tAssoc", {},
         tests=[eq("j.status", "STAGED"), ok('j.pickRuns[0].containers.some(c => c.barcode === pm.variables.replaceIn("' + TOTE + '") && c.status === "HANDED_OFF" '
                                             '&& c.stagedAt === "WH-CHI-STG-OUT-STG-01")', "tote HANDED_OFF at WH-CHI-STG-OUT-STG-01")]),
    neg("handed off twice", "POST", "/api/v1/containers/" + TOTE + "/handoff", "tAssoc", 404, "RESOURCE_NOT_FOUND", {}),
    neg("a STAGED order is shipping-service's: no hold here", "POST", OB + "/{{obA}}/holds", "tSup", 409, "ALREADY_STAGED",
        {"holdType": "MANUAL", "reasonCode": "LATE_CHANGE"}),
    req("The stand-in ship is gone", "POST", OB + "/{{obA}}/ship", "tAssoc", {"carrierCode": "UPS"},
        ['pm.test("no such endpoint (404 or 405)", () => pm.expect([404, 405]).to.include(pm.response.code));']),
    poll_found("shipping-service made the shipment of A (OutboundStaged over Kafka)", "/api/v1/shipments/by-outbound/{{obA}}", "tShipAssoc",
               [eq("j.status", "OPEN"), num("j.packages.length", 1), eq("j.packages[0].packageCode", TOTE),
                                      eq("j.shipTo.city", "Joliet"), num(LINE1 + ".planned", 24), num(LINE2 + ".planned", 4),
                                      setv("shipA", "j.shipmentNumber")], base=SHU),
    poll("The outbound order shows the shipment (ShipmentCreated)", OB + "/{{obA}}", "tViewer",
         'j.shipments.length === 1 && j.shipments[0].status === "OPEN"', [eq("j.shipments[0].shipmentNumber", "{{shipA}}")]),
    req("shipping: SBX / GROUND", "PUT", SH + "/carrier", "tShipAssoc", {"carrierCode": "sbx", "serviceCode": "ground"},
        [st(200), J, eq("j.carrierCode", "SBX"), eq("j.serviceCode", "GROUND")], base=SHU),
    post("shipping: the tote weighs 9.5 kg", SH + "/packages/" + TOTE + "/weight", "tShipAssoc", {"weight": 9.5, "weightUom": "KG"},
         tests=[eq("j.packages[0].status", "WEIGHED")], base=SHU),
    post("shipping: book (label, tracking number)", SH + "/book", "tShipAssoc", None,
         tests=[eq("j.status", "BOOKED"), ok('j.packages[0].trackingNumber.startsWith("SBX")', "SBX tracking number"), setv("trkA", "j.packages[0].trackingNumber")],
         base=SHU),
    poll("The outbound order shows it BOOKED with its tracking number", OB + "/{{obA}}", "tViewer",
         'j.shipments[0].status === "BOOKED" && j.shipments[0].trackingNumber === pm.collectionVariables.get("trkA")'),
    post("shipping: on the SBX manifest", SH + "/manifest", "tShipAssoc", None, tests=[eq("j.status", "MANIFESTED"), setv("mfA", "j.manifestNumber")], base=SHU),
    post("shipping: the supervisor closes the manifest (the carrier collected)", "/api/v1/manifests/{{mfA}}/close", "tShipSup", {"comment": "trailer left"},
         tests=[eq("j.status", "CLOSED")], base=SHU),
    poll("A is SHIPPED here (ShipmentShipped)", OB + "/{{obA}}", "tViewer", 'j.status === "SHIPPED"',
         [num("j.shipments.length", 1), eq("j.shipments[0].status", "SHIPPED"), eq("j.shipments[0].carrierCode", "SBX"),
          eq("j.shipments[0].trackingNumber", "{{trkA}}"), num(LINE1 + ".shipped", 24), num(LINE2 + ".shipped", 4)]),
    poll("order-management: A shipped from the warehouse (OutboundShipped)", "/api/v1/orders/" + A, "tOrders",
         'j.status === "PARTIALLY_SHIPPED"',
         [num(LINE1 + ".shippedQty", 1, "line 1: 1 CS24 shipped"), num(LINE2 + ".shippedQty", 4, "line 2: 4 EA shipped, 2 backordered")], base=OMU),
    req("order-management: fulfillment order SHIPPED", "GET", "/api/v1/fulfillment-orders/{{fA}}", "tOrders", None,
        [st(200), J, eq("j.status", "SHIPPED"), ok("j.lines.every(l => Number(l.openQty) === 0)", "nothing open")], base=OMU),
    post("order-management: the customer does not want the 2 backordered EA", "/api/v1/orders/" + A + "/cancel-line", "tOrders",
         {"lineNumber": 2, "reasonCode": "CUSTOMER_REQUEST", "comment": "keep the 4"}, base=OMU, idem="wo-om-cl-" + R),
    poll("order-management: A SHIPPED", "/api/v1/orders/" + A, "tOrders", 'j.status === "SHIPPED"', base=OMU),
    post("order-management: close A", "/api/v1/orders/" + A + "/close", "tOrders", {"comment": "delivered"}, tests=[eq("j.status", "CLOSED")], base=OMU),
]

# ----------------------------------------------------------------------------------------------- 7 cancel before picking
cancel = om_release(B, [line("COLA-330-CAN", 3, "EA", 0.65, 1)], "fB", "obB", "b") + [
    neg("an associate cannot cancel", "POST", OB + "/{{obB}}/lines/1/cancel", "tAssoc", 403, "RELEASE_ROLE_REQUIRED",
        {"quantity": 1, "reasonCode": "CUSTOMER_REQUEST"}),
    neg("cancel more than open", "POST", OB + "/{{obB}}/lines/1/cancel", "tSup", 422, "CANCEL_MORE_THAN_OPEN",
        {"quantity": 4, "reasonCode": "CUSTOMER_REQUEST"}),
    post("Supervisor cancels 1 EA of B's line", OB + "/{{obB}}/lines/1/cancel", "tSup", {"quantity": 1, "reasonCode": "CUSTOMER_REQUEST", "comment": "phone call"},
         tests=[num("j.lines[0].cancelled", 1), num("j.lines[0].open", 2), eq("j.status", "RECEIVED")]),
    poll("Inventory gave 1 EA back", OB + "/{{obB}}", "tSup", 'j.inventoryCommands.length === 1 && j.inventoryCommands[0].status === "CONFIRMED"',
         [eq("j.inventoryCommands[0].type", "RELEASE"), setv("keyB", "j.lines[0].allocationKey")]),
    poll("order-management: B's fulfillment line is 2 EA, 1 EA backordered", "/api/v1/orders/" + B, "tOrders",
         "Number(j.lines[0].backorderedQty || 0) === 1", [num("j.lines[0].reservations[0].released", 1)], base=OMU),
    post("Supervisor cancels the rest of B", OB + "/{{obB}}/cancel", "tSup", {"reasonCode": "CUSTOMER_REQUEST", "comment": "customer cancelled"},
         tests=[eq("j.status", "CANCELLED")]),
    neg("a cancelled order is not released", "POST", OB + "/{{obB}}/release", "tSup", 409, "INVALID_TRANSITION", {"comment": "go"}),
    poll("Inventory gave everything back", "/api/v1/allocations/{{keyB}}", "tInv", "Number(j.released) === 3", base=INV),
    poll("order-management: B's fulfillment order CANCELLED, 3 EA backordered", "/api/v1/fulfillment-orders/{{fB}}", "tOrders",
         'j.status === "CANCELLED"', base=OMU),
    post("order-management: cancel order B", "/api/v1/orders/" + B + "/cancel", "tOrders", {"reasonCode": "CUSTOMER_REQUEST", "comment": "cancelled at the warehouse"},
         tests=[ok('["CANCELLED"].includes(j.status)', "CANCELLED")], base=OMU),
]

# ----------------------------------------------------------------------------------------------- 8 lists
lists = [
    req("My pick work (associate)", "GET", PW + "?mine=true&size=100", "tAssoc", None,
        [st(200), J, ok('j.content.some(w => w.workNumber === pm.collectionVariables.get("wS"))', "the work the associate claimed"),
         ok('(d => d.lastIndexOf(false) < (d.indexOf(true) < 0 ? d.length : d.indexOf(true)))(j.content.map(w => ["COMPLETED", "CANCELLED"].includes(w.status)))',
            "work still to do stands above finished work")]),
    req("Failed inventory commands (supervisor)", "GET", "/api/v1/inventory-commands/failed", "tSup", None, [st(200), J]),
    neg("nothing to resend on A", "POST", OB + "/{{obA}}/resend", "tSup", 409, "NOTHING_TO_RESEND"),
    neg("an associate cannot resend", "POST", OB + "/{{obA}}/resend", "tAssoc", 403, "SUPERVISE_ROLE_REQUIRED"),
    req("Outbound orders of this run", "GET", OB + "?q=SO-" + R + "&size=50", "tViewer", None,
        [st(200), J, num("j.totalElements", 2), ok('j.content.some(o => o.status === "SHIPPED") && j.content.some(o => o.status === "CANCELLED")',
                                                   "one SHIPPED, one CANCELLED")]),
    neg("unknown status filter", "GET", OB + "?status=LOST", "tViewer", 400, "INVALID_FILTER"),
    req("Dashboard after the run", "GET", "/api/v1/dashboard", "tMgr", None,
        [st(200), J, ok("Number(j.outboundOrders.SHIPPED) >= 1", "a shipped order")]),
]

# ----------------------------------------------------------------------------------------------- 9 audit
WANTED = ["OutboundAccepted", "OutboundHoldPlaced", "OutboundHoldReleased", "OutboundReleasedToPicking", "PickWorkAssigned", "PickConfirmed",
          "PickShorted", "OutboundPicked", "OutboundShorted", "ContainerHandedOff", "OutboundStaged", "OutboundShipped", "OutboundStatusChanged"]
audit = [
    req("Outbound events are audit evidence (polls audit-service)", "GET",
        "/api/v1/audit-events?sourceService=warehouse-outbound-service&category=BUSINESS&size=200", "tAuditReader", None,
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
         "pm.test('stock issued by the scm-warehouse-outbound-service account', () => pm.expect(items.some(i => i.actorClientId === 'scm-warehouse-outbound-service' && i.actorType === 'SERVICE')).to.be.true);"],
        base="{{auditUrl}}"),
    req("order-management recorded what the warehouse reported", "GET",
        "/api/v1/audit-events?sourceService=order-management-service&category=BUSINESS&size=200", "tAuditReader", None,
        [st(200), "const types = (pm.response.json().content || []).map(i => i.eventType);",
         "pm.test('FulfillmentAccepted, FulfillmentPicked, FulfillmentShorted, FulfillmentShipped', () => pm.expect(['FulfillmentAccepted','FulfillmentPicked','FulfillmentShorted','FulfillmentShipped'].filter(w => !types.includes(w))).to.eql([]));"],
        base="{{auditUrl}}"),
]

folders = [("0 Tokens", tokens), ("1 Tenant scope & roles", scope), ("2 Pick strategies", setup), ("3 Intake from order-management", intake),
           ("4 Holds and release to picking", release), ("5 Picking", picking), ("6 Hand-off, shipped by shipping-service", ship),
           ("7 Cancel before picking", cancel), ("8 Lists", lists), ("9 Audit evidence", audit)]

coll = {"info": {"name": "warehouse-outbound-service",
                 "description": "Rollingstone SCM warehouse outbound: tenant scope and roles; pick strategies (four eyes); fulfillment orders "
                                "released by order-management arriving over Kafka and accepted back; holds; release to picking (pick run, work "
                                "per location, a pick line per reserved balance); claims, wrong lot / LPN, over-picks, a short pick released in "
                                "inventory and backordered in order-management, idempotent pick confirms issuing stock in inventory; hand-off to "
                                "staging; shipped through shipping-service (OutboundStaged, ShipmentShipped), counted in order-management; cancellations giving stock back; audit evidence. Run with "
                                "tools/api-testing/run-warehouse-outbound-service.sh (secrets from infrastructure/.env).",
                 "schema": "https://schema.getpostman.com/json/collection/v2.1.0/collection.json"},
        "item": [{"name": n, "item": items} for n, items in folders],
        "variable": [{"key": "runId", "value": ""}]}

env = {"name": "warehouse-outbound-service local", "values": [
    {"key": "baseUrl", "value": "http://localhost:7115", "enabled": True},
    {"key": "omUrl", "value": "http://localhost:7114", "enabled": True},
    {"key": "inventoryUrl", "value": "http://localhost:7111", "enabled": True},
    {"key": "shippingUrl", "value": "http://localhost:7116", "enabled": True},
    {"key": "auditUrl", "value": "http://localhost:7102", "enabled": True},
    {"key": "tokenUrl", "value": "http://localhost:8080/realms/rollingstone-scm/protocol/openid-connect/token", "enabled": True}]
    + [{"key": t[3], "value": "", "type": "secret", "enabled": True} for t in TOKENS]
    + [{"key": "auditSecurityAdminSecret", "value": "", "type": "secret", "enabled": True}]}

# polls and loops jump by request name (pm.execution.setNextRequest): names must be unique
names = [r["name"] for _, items in folders for r in items]
dupes = sorted({n for n in names if names.count(n) > 1})
if dupes:
    sys.exit("duplicate request names: " + ", ".join(dupes))

os.makedirs(OUT, exist_ok=True)
with open(os.path.join(OUT, "warehouse-outbound-service.postman_collection.json"), "w") as f:
    json.dump(coll, f, indent=1)
    f.write("\n")
with open(os.path.join(OUT, "local.postman_environment.json"), "w") as f:
    json.dump(env, f, indent=2)
    f.write("\n")
print(sum(len(i) for _, i in folders), "requests in", len(folders), "folders")
