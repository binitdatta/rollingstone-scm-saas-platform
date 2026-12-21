#!/usr/bin/env python3
"""Generates postman/shipping-service/ (the collection and the local environment) from this file.

Edit the requests here, not in the JSON: the JSON is overwritten.

    python3 tools/api-testing/builders/build-shipping-service-collection.py
    cd tools/api-testing && ./run-shipping-service.sh

The run drives a parcel from order to truck through four services and Kafka:
  order-management releases order S (10 EA of COLA-330-CAN from DC-CHI) -> warehouse-outbound releases it to picking,
  the associate picks 1 EA into tote 2 and the rest into tote 1 and hands both off: STAGED -> OutboundStaged ->
  shipping-service makes the shipment (OPEN, two packages) -> carrier checks with carrier-master (PRF/FTL-REEFER is no
  parcel service, LSC is a draft, SBX has no OVERNIGHT) -> SBX/GROUND, weights (70 kg is over GROUND's 68 kg: the
  simulator refuses, a shipping exception; a supervisor resolves one) -> booked (labels, tracking numbers) -> voided
  and booked again (label version 2) -> on the SBX manifest -> the supervisor closes it: SHIPPED -> ShipmentShipped ->
  warehouse-outbound SHIPPED -> order-management SHIPPED, closed.
Each run issues 10 EA of COLA-330-CAN at DC-CHI. Python standard library only.
"""
import json, os, re, sys

ROOT = sys.argv[1] if len(sys.argv) > 1 else os.path.abspath(os.path.join(os.path.dirname(__file__), "..", "..", ".."))
OUT = os.path.join(ROOT, "postman", "shipping-service")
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


# ----------------------------------------------------------------------------------------------- tokens
SHIP = "scm-shipping-service"
WO = "scm-warehouse-outbound-service"
OM = "scm-order-management-service"
TOKENS = [  # (label, var, client id, secret var, role, tenant, audience)
    ("ACME warehouse associate", "tAssoc", "scm-test-ship-acme-associate", "acmeAssociateSecret", "warehouse-associate", ACME, SHIP),
    ("ACME warehouse supervisor", "tSup", "scm-test-ship-acme-supervisor", "acmeSupervisorSecret", "warehouse-supervisor", ACME, SHIP),
    ("ACME warehouse manager", "tMgr", "scm-test-ship-acme-manager", "acmeManagerSecret", "warehouse-manager", ACME, SHIP),
    ("ACME tenant-admin", "tAdmin", "scm-test-ship-acme-admin", "acmeAdminSecret", "tenant-admin", ACME, SHIP),
    ("ACME viewer", "tViewer", "scm-test-ship-acme-viewer", "acmeViewerSecret", "tenant-viewer", ACME, SHIP),
    ("ACME order manager (no shipping role)", "tOrderMgr", "scm-test-ship-acme-orders", "acmeOrdersSecret", "order-manager", ACME, SHIP),
    ("GLOBEX warehouse manager", "tGlobex", "scm-test-ship-globex-manager", "globexManagerSecret", "warehouse-manager", GLOBEX, SHIP),
    ("INITECH viewer", "tInitech", "scm-test-ship-initech-viewer", "initechViewerSecret", "tenant-viewer", INITECH, SHIP),
    ("platform support", "tPSupport", "scm-test-ship-platform-support", "platformSupportSecret", "platform-support", None, SHIP),
    ("platform admin", "tPAdmin", "scm-test-ship-platform-admin", "platformAdminSecret", "platform-admin", None, SHIP),
    ("order manager (order-management)", "tOrders", "scm-test-om-acme-orders", "omOrdersSecret", "order-manager", ACME, OM),
    ("warehouse supervisor (warehouse-outbound)", "tWoSup", "scm-test-wo-acme-supervisor", "woSupervisorSecret", "warehouse-supervisor", ACME, WO),
    ("warehouse associate (warehouse-outbound)", "tWoAssoc", "scm-test-wo-acme-associate", "woAssociateSecret", "warehouse-associate", ACME, WO),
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
    return {"name": "Token: " + label,
            "request": {"method": "POST", "header": [{"key": "Content-Type", "value": "application/x-www-form-urlencoded"}],
                        "body": {"mode": "urlencoded", "urlencoded": [
                            {"key": "grant_type", "value": "client_credentials"}, {"key": "client_id", "value": cid},
                            {"key": "client_secret", "value": "{{" + secret + "}}"}]},
                        "url": {"raw": "{{tokenUrl}}", "host": ["{{tokenUrl}}"]}, "auth": {"type": "noauth"},
                        "description": f"client_credentials token for `{cid}`. The secret is injected from infrastructure/.env by "
                                       "tools/api-testing/run-shipping-service.sh."},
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
S = "SO-" + R + "-SH"
SH = "/api/v1/shipments"
SN = SH + "/{{shipNo}}"
OB = "/api/v1/outbound-orders"
OMU = "{{omUrl}}"
WOU = "{{outboundUrl}}"
T1, T2 = "T" + R + "A", "T" + R + "B"
SHIP_TO = {"name": "Midwest Grocers DC", "line1": "2400 Channahon Rd", "city": "Joliet", "subdivision": "US-IL", "postalCode": "60436",
           "countryCode": "US"}
PKG1 = 'j.packages.find(p => p.packageCode === pm.variables.replaceIn("' + T1 + '"))'
PKG2 = 'j.packages.find(p => p.packageCode === pm.variables.replaceIn("' + T2 + '"))'

# ----------------------------------------------------------------------------------------------- 1 scope and roles
scope = [
    req("NEG No token", "GET", SH, None, None,
        [st(401), err("AUTHENTICATION_REQUIRED"),
         'pm.test("RFC 9457 problem+json", () => pm.expect(pm.response.headers.get("Content-Type")).to.include("application/problem+json"));']),
    req("Who am I: associate", "GET", "/api/v1/me", "tAssoc", None,
        [st(200), J, eq("j.tenantId", ACME), ok('j.capabilities.includes("SHIP") && !j.capabilities.includes("SUPERVISE")', "ships, does not supervise")]),
    req("Who am I: supervisor", "GET", "/api/v1/me", "tSup", None, [st(200), J, ok('["SHIP","SUPERVISE"].every(c => j.capabilities.includes(c))', "ships and supervises")]),
    req("Who am I: tenant-admin", "GET", "/api/v1/me", "tAdmin", None, [st(200), J, ok('["SHIP","SUPERVISE"].every(c => j.capabilities.includes(c))', "everything")]),
    req("Who am I: viewer", "GET", "/api/v1/me", "tViewer", None, [st(200), J, ok('!["SHIP","SUPERVISE"].some(c => j.capabilities.includes(c))', "reads only")]),
    req("Who am I: order manager", "GET", "/api/v1/me", "tOrderMgr", None, [st(200), J, ok('!j.capabilities.includes("SHIP")', "no shipping role")]),
    req("Who am I: platform support", "GET", "/api/v1/me", "tPSupport", None, [st(200), J, ok('j.capabilities.includes("READ_ALL_TENANTS")', "reads all tenants")]),
    req("Tenants (platform support)", "GET", "/api/v1/tenants", "tPSupport", None,
        [st(200), J, ok('j.some(t => t.tenantCode === "ACME" && t.status === "ACTIVE" && t.counts.shipments !== undefined)', "ACME ACTIVE with counts")]),
    neg("a tenant user cannot list tenants", "GET", "/api/v1/tenants", "tAssoc", 403, "PLATFORM_STAFF_ONLY"),
    req("Dashboard (supervisor)", "GET", "/api/v1/dashboard", "tSup", None,
        [st(200), J, ok("j.shipments.OPEN !== undefined && j.openManifests !== undefined && j.openExceptions !== undefined", "shipments, manifests, exceptions")]),
    req("Platform support reads ACME's shipments (X-Tenant-Id)", "GET", SH, "tPSupport", None, [st(200), J], tenant=ACME),
    req("Platform staff without X-Tenant-Id see the platform's own scope: no shipments", "GET", SH, "tPSupport", None,
        [st(200), J, num("j.totalElements", 0)]),
    neg("platform staff cannot ship (no tenant)", "PUT", SH + "/SH-NONE-" + R + "/carrier", "tPAdmin", 422, "NO_SHIPMENTS_IN_TEMPLATE",
        {"carrierCode": "SBX", "serviceCode": "GROUND"}),
]

# ----------------------------------------------------------------------------------------------- 2 carriers (carrier-master)
carriers = [
    req("SBX services: GROUND and EXPRESS are bookable parcel services", "GET", "/api/v1/carriers/sbx/services", "tAssoc", None,
        [st(200), J, eq("j.carrierCode", "SBX"), eq("j.status", "ACTIVE"),
         ok('j.services.some(s => s.serviceCode === "GROUND" && s.mode === "PARCEL" && s.bookable && Number(s.maxWeightKg) === 68)', "GROUND: parcel, 68 kg, bookable")]),
    req("PRF: a reefer truck service is not bookable here", "GET", "/api/v1/carriers/PRF/services", "tAssoc", None,
        [st(200), J, ok('j.services.every(s => !s.bookable)', "nothing bookable")]),
    req("LSC: a DRAFT carrier is not bookable", "GET", "/api/v1/carriers/LSC/services", "tAssoc", None,
        [st(200), J, eq("j.status", "DRAFT"), ok('j.services.every(s => !s.bookable)', "nothing bookable")]),
    neg("unknown carrier", "GET", "/api/v1/carriers/ZZZ" + R + "/services", "tAssoc", 404, "RESOURCE_NOT_FOUND"),
]

# ----------------------------------------------------------------------------------------------- 3 a staged order arrives
PLAN = [st(200), J,
        "const works = ((j.pickRuns[0] || {}).work || []).map(w => w.workNumber);",
        'pm.test("pick work to do", () => pm.expect(works.length).to.be.above(0));',
        "const found = []; let done = 0;",
        "works.forEach(w => pm.sendRequest({url: pm.variables.get('outboundUrl') + '/api/v1/pick-work/' + encodeURIComponent(w), method: 'GET',",
        "    header: {Authorization: 'Bearer ' + pm.collectionVariables.get('tWoAssoc')}}, (e, r) => {",
        "  if (!e && r.code === 200) { r.json().pickLines.forEach(p => found.push(Object.assign({work: w}, p))); }",
        "  done++;",
        "  if (done === works.length) {",
        "    const s = found.find(p => Number(p.open) >= 2);",
        '    pm.test("a pick line with 2 EA or more open", () => pm.expect(s).to.exist);',
        "    if (s) { pm.collectionVariables.set('wS', s.work); pm.collectionVariables.set('plS', s.id); }",
        "  }",
        "}));"]

NEXT = [st(200), J,
        "const works = ((j.pickRuns[0] || {}).work || []).map(w => w.workNumber);",
        "const rounds = Number(pm.collectionVariables.get('rounds') || 0);",
        "const open = []; let done = 0;",
        "works.forEach(w => pm.sendRequest({url: pm.variables.get('outboundUrl') + '/api/v1/pick-work/' + encodeURIComponent(w), method: 'GET',",
        "    header: {Authorization: 'Bearer ' + pm.collectionVariables.get('tWoAssoc')}}, (e, r) => {",
        "  if (!e && r.code === 200) { r.json().pickLines.filter(p => Number(p.open) > 0).forEach(p => open.push(Object.assign({work: w}, p))); }",
        "  done++;",
        "  if (done === works.length) {",
        "    if (open.length && rounds < 30) {",
        "      const p = open[0];",
        "      pm.collectionVariables.set('rounds', rounds + 1);",
        "      pm.collectionVariables.set('curWork', p.work); pm.collectionVariables.set('curLine', p.id); pm.collectionVariables.set('curQty', Number(p.open));",
        "      pm.execution.setNextRequest('warehouse-outbound: pick the next open pick line into tote 1');",
        "    } else {",
        "      pm.collectionVariables.set('rounds', 0);",
        '      pm.test("nothing left to pick", () => pm.expect(open.length).to.eql(0));',
        "      pm.execution.setNextRequest('warehouse-outbound: every pick confirmed by inventory');",
        "    }",
        "  }",
        "}));"]

staged = [
    post("order-management: draft " + S, "/api/v1/orders", "tOrders",
         {"orderNumber": S, "channelCode": "WEB", "customerAccountNumber": "MW-100045", "legalEntityCode": "ACME-US", "currencyCode": "USD",
          "shipTo": SHIP_TO, "lines": [{"itemCode": "COLA-330-CAN", "quantity": 10, "uomCode": "EA", "unitPrice": 0.65, "lineNumber": 1}]},
         code=201, base=OMU, idem="sh-om-" + R),
    post("order-management: place " + S, "/api/v1/orders/" + S + "/place", "tOrders", {"comment": "shipping run"}, base=OMU),
    poll("order-management: inventory reserved " + S, "/api/v1/orders/" + S, "tOrders", 'j.status === "ALLOCATED"', base=OMU),
    post("order-management: release " + S + " to the warehouse", "/api/v1/orders/" + S + "/release", "tOrders", {"comment": "go"},
         tests=[eq("j.status", "RELEASED"), setv("fS", "j.fulfillments[0].fulfillmentNumber")], base=OMU),
    poll("warehouse-outbound: the outbound order (FulfillmentReleased)", OB + "?q={{fS}}", "tWoSup", "j.totalElements === 1",
         [setv("obS", "j.content[0].outboundNumber")], base=WOU),
    neg("no shipment before the order is staged", "GET", SH + "/by-outbound/{{obS}}", "tViewer", 404, "RESOURCE_NOT_FOUND"),
    post("warehouse-outbound: release to picking", OB + "/{{obS}}/release", "tWoSup", {"comment": "shipping run"}, tests=[eq("j.status", "RELEASED")], base=WOU),
    req("warehouse-outbound: plan the picks", "GET", OB + "/{{obS}}", "tWoAssoc", None, PLAN, base=WOU),
    req("warehouse-outbound: pick 1 EA into tote 2", "POST", "/api/v1/pick-work/{{wS}}/confirm", "tWoAssoc",
        '{"pickLineId": {{plS}}, "quantity": 1, "containerBarcode": "' + T2 + '"}', [st(200)], idem="sh-p2-" + R, base=WOU),
    req("warehouse-outbound: find the next open pick line", "GET", OB + "/{{obS}}", "tWoAssoc", None, NEXT, base=WOU),
    req("warehouse-outbound: pick the next open pick line into tote 1", "POST", "/api/v1/pick-work/{{curWork}}/confirm", "tWoAssoc",
        '{"pickLineId": {{curLine}}, "quantity": {{curQty}}, "containerBarcode": "' + T1 + '"}',
        [st(200), "pm.execution.setNextRequest('warehouse-outbound: find the next open pick line');"], idem="sh-l-{{curLine}}-" + R, base=WOU),
    poll("warehouse-outbound: every pick confirmed by inventory", OB + "/{{obS}}", "tWoSup",
         'j.status === "PICKED" && j.inventoryCommands.every(c => c.status === "CONFIRMED")', base=WOU),
    post("warehouse-outbound: hand tote 1 off", "/api/v1/containers/" + T1 + "/handoff", "tWoAssoc", {}, tests=[eq("j.status", "PICKED")], base=WOU),
    post("warehouse-outbound: hand tote 2 off: STAGED", "/api/v1/containers/" + T2 + "/handoff", "tWoAssoc", {}, tests=[eq("j.status", "STAGED")], base=WOU),
    poll_found("The shipment arrived (OutboundStaged over Kafka)", SH + "/by-outbound/{{obS}}", "tViewer",
               [eq("j.status", "OPEN"), eq("j.mode", "PARCEL"), eq("j.facilityCode", "DC-CHI"), eq("j.ownerCode", "ACME-US"), eq("j.customerCode", "MW-100045"),
                eq("j.orderNumber", S), eq("j.fulfillmentNumber", "{{fS}}"), eq("j.shipTo.name", "Midwest Grocers DC"), eq("j.shipTo.city", "Joliet"),
                num("j.lines.length", 1), num("j.lines[0].planned", 10), num("j.lines[0].shipped", 0), eq("j.lines[0].uom", "EA"),
                num("j.packages.length", 2, "two packages: one per tote"), num(PKG2 + ".contents[0].quantity", 1, "tote 2 holds 1 EA"),
                num(PKG1 + ".contents[0].quantity", 9, "tote 1 holds 9 EA"), ok("j.packages.every(p => p.status === 'OPEN' && p.weight === null)", "not weighed"),
                ok('j.shipmentNumber.startsWith("SH-")', "SH- number"), setv("shipNo", "j.shipmentNumber")]),
    req("Shipments list: the new one is OPEN", "GET", SH + "?status=OPEN&q={{shipNo}}", "tViewer", None,
        [st(200), J, num("j.totalElements", 1), eq("j.content[0].outboundNumber", "{{obS}}")]),
    poll("warehouse-outbound shows the shipment (ShipmentCreated)", OB + "/{{obS}}", "tWoSup",
         'j.shipments.length === 1 && j.shipments[0].status === "OPEN"', [eq("j.shipments[0].shipmentNumber", "{{shipNo}}")], base=WOU),
    neg("warehouse-outbound: a STAGED order is not held there", "POST", OB + "/{{obS}}/holds", "tWoSup", 409, "ALREADY_STAGED",
        {"holdType": "MANUAL", "reasonCode": "LATE_CHANGE"}, base=WOU),
    neg("GLOBEX cannot open it", "GET", SN, "tGlobex", 404, "RESOURCE_NOT_FOUND"),
    neg("unknown shipment", "GET", SH + "/SH-NONE-" + R, "tViewer", 404, "RESOURCE_NOT_FOUND"),
]

# ----------------------------------------------------------------------------------------------- 4 carrier and weights
pack = [
    neg("a viewer cannot write (URL rule)", "PUT", SN + "/carrier", "tViewer", 403, "ACCESS_DENIED", {"carrierCode": "SBX", "serviceCode": "GROUND"}),
    neg("an order manager cannot write here (URL rule)", "PUT", SN + "/carrier", "tOrderMgr", 403, "ACCESS_DENIED", {"carrierCode": "SBX", "serviceCode": "GROUND"}),
    neg("GLOBEX cannot choose its carrier", "PUT", SN + "/carrier", "tGlobex", 404, "RESOURCE_NOT_FOUND", {"carrierCode": "SBX", "serviceCode": "GROUND"}),
    neg("no booking without a carrier", "POST", SN + "/book", "tAssoc", 422, "NO_CARRIER"),
    neg("carrier and service are required", "PUT", SN + "/carrier", "tAssoc", 400, "VALIDATION_FAILED", {"carrierCode": "SBX"}),
    neg("PRF / FTL-REEFER is not a parcel service", "PUT", SN + "/carrier", "tAssoc", 422, "MODE_NOT_PARCEL", {"carrierCode": "PRF", "serviceCode": "FTL-REEFER"}),
    neg("LSC is a DRAFT carrier", "PUT", SN + "/carrier", "tAssoc", 422, "CARRIER_NOT_ACTIVE", {"carrierCode": "LSC", "serviceCode": "SAME-DAY"}),
    neg("SBX sells no OVERNIGHT", "PUT", SN + "/carrier", "tAssoc", 422, "SERVICE_NOT_OFFERED", {"carrierCode": "SBX", "serviceCode": "OVERNIGHT"}),
    neg("unknown carrier cannot be chosen", "PUT", SN + "/carrier", "tAssoc", 422, "UNKNOWN_CARRIER", {"carrierCode": "ZZZ" + R, "serviceCode": "GROUND"}),
    req("Associate chooses sbx / ground (upper-cased)", "PUT", SN + "/carrier", "tAssoc", {"carrierCode": "sbx", "serviceCode": "ground"},
        [st(200), J, eq("j.carrierCode", "SBX"), eq("j.serviceCode", "GROUND"), eq("j.status", "OPEN"), ok("pm.response.headers.get('ETag') !== undefined", "ETag")]),
    neg("no booking before every package is weighed", "POST", SN + "/book", "tAssoc", 422, "PACKAGE_NOT_WEIGHED"),
    neg("unknown package", "POST", SN + "/packages/NOPE-" + R + "/weight", "tAssoc", 404, "RESOURCE_NOT_FOUND", {"weight": 1, "weightUom": "KG"}),
    neg("a weight must be positive", "POST", SN + "/packages/" + T1 + "/weight", "tAssoc", 400, "VALIDATION_FAILED", {"weight": 0, "weightUom": "KG"}),
    neg("KG or LB only", "POST", SN + "/packages/" + T1 + "/weight", "tAssoc", 400, "VALIDATION_FAILED", {"weight": 5, "weightUom": "OZ"}),
    post("Tote 1 weighs 70 kg", SN + "/packages/" + T1 + "/weight", "tAssoc", {"weight": 70, "weightUom": "kg"},
         tests=[eq(PKG1 + ".status", "WEIGHED"), num(PKG1 + ".weight", 70), eq(PKG1 + ".weightUom", "KG")]),
    post("Tote 2 weighs 2.5 lb", SN + "/packages/" + T2 + "/weight", "tAssoc", {"weight": 2.5, "weightUom": "LB"},
         tests=[num(PKG2 + ".weight", 2.5), eq(PKG2 + ".weightUom", "LB"), num(PKG2 + ".weightKg", 1.134, "1.134 kg")]),
]

# ----------------------------------------------------------------------------------------------- 5 booking (carrier simulator)
booking = [
    req("NEG the carrier refuses 70 kg on GROUND (68 kg a package)", "POST", SN + "/book", "tAssoc", None,
        [st(422), err("CARRIER_REFUSED"), 'pm.test("names the reason", () => pm.expect(pm.response.json().detail).to.include("OVER_WEIGHT_LIMIT"));']),
    req("The refusal is kept: REFUSED booking, an open exception, still OPEN", "GET", SN, "tAssoc", None,
        [st(200), J, eq("j.status", "OPEN"), num("j.bookings.length", 1), eq("j.bookings[0].status", "REFUSED"), eq("j.bookings[0].reasonCode", "OVER_WEIGHT_LIMIT"),
         ok('j.exceptions.length === 1 && j.exceptions[0].status === "OPEN"', "one OPEN exception"), setv("x1", "j.exceptions[0].id")]),
    req("Open shipping exceptions list it", "GET", "/api/v1/shipping-exceptions?size=100", "tSup", None,
        [st(200), J, ok('j.content.some(x => x.shipmentNumber === pm.collectionVariables.get("shipNo") && x.reasonCode === "OVER_WEIGHT_LIMIT")', "listed")]),
    neg("an associate cannot resolve exceptions", "POST", SN + "/exceptions/{{x1}}/resolve", "tAssoc", 403, "SUPERVISE_ROLE_REQUIRED", {"comment": "x"}),
    post("Supervisor resolves it", SN + "/exceptions/{{x1}}/resolve", "tSup", {"comment": "repacking tote 1"},
         tests=[ok('j.exceptions.every(x => x.status === "RESOLVED")', "RESOLVED")]),
    neg("resolved twice", "POST", SN + "/exceptions/{{x1}}/resolve", "tSup", 409, "INVALID_TRANSITION", {"comment": "again"}),
    req("NEG refused again (still 70 kg)", "POST", SN + "/book", "tAssoc", None, [st(422), err("CARRIER_REFUSED")]),
    post("Tote 1 repacked: 12.5 kg", SN + "/packages/" + T1 + "/weight", "tAssoc", {"weight": 12.5, "weightUom": "KG"}, tests=[num(PKG1 + ".weight", 12.5)]),
    post("Associate books: labels with tracking numbers", SN + "/book", "tAssoc", None,
         tests=[eq("j.status", "BOOKED"), ok('j.bookingReference.startsWith("BK-SBX-")', "BK-SBX- reference"),
                ok("j.packages.every(p => p.status === 'LABELED' && p.trackingNumber && p.trackingNumber.startsWith('SBX'))", "every package LABELED with an SBX tracking number"),
                ok("j.packages.every(p => p.labels.length === 1 && p.labels[0].text.includes('STAND-IN LABEL'))", "one stand-in label each"),
                ok("j.exceptions.every(x => x.status === 'RESOLVED')", "the second refusal is resolved by the booking"),
                ok("j.bookings.filter(b => b.status === 'REFUSED').length === 2 && j.bookings.filter(b => b.status === 'BOOKED').length === 1", "2 refused, 1 booked"),
                setv("trk1", PKG1 + ".trackingNumber")]),
    poll("warehouse-outbound shows it BOOKED (ShipmentBooked)", OB + "/{{obS}}", "tWoSup", 'j.shipments[0].status === "BOOKED" && !!j.shipments[0].trackingNumber',
         [eq("j.shipments[0].carrierCode", "SBX")], base=WOU),
    neg("booked twice", "POST", SN + "/book", "tAssoc", 409, "INVALID_TRANSITION"),
    neg("the carrier is fixed once booked", "PUT", SN + "/carrier", "tAssoc", 409, "INVALID_TRANSITION", {"carrierCode": "SBX", "serviceCode": "EXPRESS"}),
    neg("weights are fixed once booked", "POST", SN + "/packages/" + T1 + "/weight", "tAssoc", 409, "INVALID_TRANSITION", {"weight": 11, "weightUom": "KG"}),
    neg("an associate cannot void a booking", "POST", SN + "/void-booking", "tAssoc", 403, "SUPERVISE_ROLE_REQUIRED", {"comment": "x"}),
    post("Supervisor voids the booking", SN + "/void-booking", "tSup", {"comment": "wrong label printer"},
         tests=[eq("j.status", "OPEN"), ok("j.packages.every(p => p.status === 'WEIGHED' && p.trackingNumber === null)", "labels void, packages WEIGHED"),
                ok("j.bookings.some(b => b.status === 'VOIDED')", "booking VOIDED")]),
    poll("warehouse-outbound shows it OPEN again (ShipmentBookingVoided)", OB + "/{{obS}}", "tWoSup", 'j.shipments[0].status === "OPEN"', base=WOU),
    post("Associate books again: label version 2", SN + "/book", "tAssoc", None,
         tests=[eq("j.status", "BOOKED"), ok(PKG1 + ".labels.length === 2 && " + PKG1 + ".labels.some(l => l.version === 2 && l.status === 'ACTIVE')", "v2 ACTIVE, v1 VOID"),
                ok(PKG1 + ".trackingNumber !== pm.collectionVariables.get('trk1')", "a new tracking number"), setv("trk2", PKG1 + ".trackingNumber")]),
]

# ----------------------------------------------------------------------------------------------- 6 manifest and ship
manifest = [
    neg("a viewer cannot manifest (URL rule)", "POST", SN + "/manifest", "tViewer", 403, "ACCESS_DENIED"),
    post("Associate puts it on the SBX manifest", SN + "/manifest", "tAssoc", None,
         tests=[eq("j.status", "MANIFESTED"), ok('j.manifestNumber.startsWith("MF-SBX-")', "MF-SBX- manifest"),
                ok("j.packages.every(p => p.status === 'MANIFESTED')", "packages MANIFESTED"), setv("mf", "j.manifestNumber")]),
    neg("manifested twice", "POST", SN + "/manifest", "tAssoc", 409, "INVALID_TRANSITION"),
    neg("no void once manifested", "POST", SN + "/void-booking", "tSup", 409, "INVALID_TRANSITION", {"comment": "late"}),
    poll("warehouse-outbound shows it MANIFESTED", OB + "/{{obS}}", "tWoSup", 'j.shipments[0].status === "MANIFESTED"', base=WOU),
    req("The manifest: OPEN, DC-CHI, SBX, this shipment's 2 packages", "GET", "/api/v1/manifests/{{mf}}", "tViewer", None,
        [st(200), J, eq("j.status", "OPEN"), eq("j.facilityCode", "DC-CHI"), eq("j.carrierCode", "SBX"),
         ok('j.shipments.some(s => s.shipmentNumber === pm.collectionVariables.get("shipNo") && s.packages.length === 2)', "this shipment, 2 packages"),
         ok("Number(j.totalWeightKg) >= 13.634", "total weight counts 12.5 kg + 1.134 kg")]),
    req("Open SBX manifests", "GET", "/api/v1/manifests?status=OPEN&carrier=sbx", "tViewer", None,
        [st(200), J, ok('j.content.some(m => m.manifestNumber === pm.collectionVariables.get("mf"))', "listed")]),
    neg("GLOBEX cannot open the manifest", "GET", "/api/v1/manifests/{{mf}}", "tGlobex", 404, "RESOURCE_NOT_FOUND"),
    neg("an associate cannot close a manifest", "POST", "/api/v1/manifests/{{mf}}/close", "tAssoc", 403, "SUPERVISE_ROLE_REQUIRED", {"comment": "x"}),
    neg("unknown manifest", "POST", "/api/v1/manifests/MF-NONE-" + R + "/close", "tSup", 404, "RESOURCE_NOT_FOUND", {"comment": "x"}),
    post("Supervisor closes the manifest: the carrier collected", "/api/v1/manifests/{{mf}}/close", "tSup", {"comment": "trailer 7 left 16:40"},
         tests=[eq("j.status", "CLOSED"), ok("j.closedAt !== null", "closedAt"), ok("j.shipments.every(s => s.status === 'SHIPPED')", "every shipment on it SHIPPED")]),
    neg("closed twice", "POST", "/api/v1/manifests/{{mf}}/close", "tSup", 409, "INVALID_TRANSITION", {"comment": "again"}),
    req("The shipment: SHIPPED, confirmed, everything shipped", "GET", SN, "tViewer", None,
        [st(200), J, eq("j.status", "SHIPPED"), ok("j.shippedAt !== null", "shippedAt"), eq("j.shipConfirmation.status", "COMMITTED"),
         num("j.lines[0].shipped", 10), ok("j.packages.every(p => p.status === 'SHIPPED')", "packages SHIPPED"), setv("trkFirst", "j.packages[0].trackingNumber"),
         ok("j.history.map(h => h.to).join(',').includes('BOOKED,OPEN,BOOKED,MANIFESTED,SHIPPED')", "history OPEN ... SHIPPED")]),
    poll("warehouse-outbound: the outbound order is SHIPPED (ShipmentShipped)", OB + "/{{obS}}", "tWoSup", 'j.status === "SHIPPED"',
         [eq("j.shipments[0].status", "SHIPPED"), eq("j.shipments[0].trackingNumber", "{{trkFirst}}", "the first package's tracking number"), eq("j.shipments[0].carrierCode", "SBX"),
          num("j.lines[0].shipped", 10), num("j.shipments[0].lines[0].quantity", 10)], base=WOU),
    poll("order-management: the order is SHIPPED (OutboundShipped)", "/api/v1/orders/" + S, "tOrders", 'j.status === "SHIPPED"',
         [num("j.lines[0].shippedQty", 10)], base=OMU),
    req("order-management: the fulfillment order is SHIPPED", "GET", "/api/v1/fulfillment-orders/{{fS}}", "tOrders", None,
        [st(200), J, eq("j.status", "SHIPPED")], base=OMU),
    post("order-management: close " + S, "/api/v1/orders/" + S + "/close", "tOrders", {"comment": "delivered"}, tests=[eq("j.status", "CLOSED")], base=OMU),
]

# ----------------------------------------------------------------------------------------------- 7 lists and isolation
lists = [
    req("Shipped shipments of this run", "GET", SH + "?status=SHIPPED&q={{shipNo}}", "tViewer", None, [st(200), J, num("j.totalElements", 1)]),
    req("Shipments filtered by carrier", "GET", SH + "?carrier=SBX&size=5", "tViewer", None, [st(200), J, ok("j.content.every(s => s.carrierCode === 'SBX')", "SBX only")]),
    neg("unknown status filter", "GET", SH + "?status=LOST", "tViewer", 400, "INVALID_FILTER"),
    neg("unknown manifest status filter", "GET", "/api/v1/manifests?status=LOST", "tViewer", 400, "INVALID_FILTER"),
    req("GLOBEX sees none of ACME's shipments", "GET", SH + "?size=100", "tGlobex", None,
        [st(200), J, ok('j.content.every(s => s.ownerCode !== "ACME-US")', "no ACME shipment")]),
    neg("INITECH is not provisioned for shipping", "GET", SH, "tInitech", 403, "TENANT_NOT_PROVISIONED"),
    neg("GLOBEX cannot find it by outbound number", "GET", SH + "/by-outbound/{{obS}}", "tGlobex", 404, "RESOURCE_NOT_FOUND"),
    req("Dashboard after the run", "GET", "/api/v1/dashboard", "tMgr", None, [st(200), J, ok("Number(j.shipments.SHIPPED) >= 1", "a shipped shipment")]),
]

# ----------------------------------------------------------------------------------------------- 8 audit
WANTED = ["ShipmentCreated", "ShipmentCarrierChosen", "ShipmentPackageWeighed", "ShipmentBookingRefused", "ShippingExceptionResolved", "ShipmentBooked",
          "ShipmentBookingVoided", "CarrierManifestOpened", "ShipmentManifested", "ShipmentShipped", "CarrierManifestClosed"]
audit = [
    req("Shipping events are audit evidence (polls audit-service)", "GET",
        "/api/v1/audit-events?sourceService=shipping-service&category=BUSINESS&size=200", "tAuditReader", None,
        [st(200), "const types = (pm.response.json().content || []).map(i => i.eventType);",
         "const wanted = " + json.dumps(WANTED) + ";",
         "const missing = wanted.filter(w => !types.includes(w));",
         "const polls = Number(pm.collectionVariables.get('auditPolls') || 0);",
         "if (missing.length && polls < 15) { pm.collectionVariables.set('auditPolls', polls + 1); const until = Date.now() + 1000; while (Date.now() < until) {} pm.execution.setNextRequest(pm.info.requestName); return; }",
         "pm.collectionVariables.set('auditPolls', 0);",
         "pm.test('in the audit trail: ' + wanted.join(', '), () => pm.expect(missing, 'missing').to.eql([]));"], base="{{auditUrl}}"),
    req("warehouse-outbound announced the staged order and the shipping", "GET",
        "/api/v1/audit-events?sourceService=warehouse-outbound-service&category=BUSINESS&size=200", "tAuditReader", None,
        [st(200), "const types = (pm.response.json().content || []).map(i => i.eventType);",
         "pm.test('OutboundStaged and OutboundShipped', () => pm.expect(['OutboundStaged','OutboundShipped'].filter(w => !types.includes(w))).to.eql([]));"],
        base="{{auditUrl}}"),
]

folders = [("0 Tokens", tokens), ("1 Tenant scope & roles", scope), ("2 Carriers (carrier-master)", carriers),
           ("3 A staged order becomes a shipment", staged), ("4 Carrier service and weights", pack), ("5 Booking (carrier simulator)", booking),
           ("6 Manifest and ship", manifest), ("7 Lists and isolation", lists), ("8 Audit evidence", audit)]

coll = {"info": {"name": "shipping-service",
                 "description": "Rollingstone SCM shipping: tenant scope and roles; carriers and services checked with carrier-master; a staged "
                                "outbound order arriving from warehouse-outbound over Kafka as a shipment with one package per tote; carrier "
                                "service rules; weights; the carrier simulator's refusal (over the weight limit) kept with a shipping exception; "
                                "booking with labels and tracking numbers; void and book again; the carrier's manifest; closing it ships the "
                                "shipment, warehouse-outbound and order-management follow; audit evidence. Run with "
                                "tools/api-testing/run-shipping-service.sh (secrets from infrastructure/.env).",
                 "schema": "https://schema.getpostman.com/json/collection/v2.1.0/collection.json"},
        "item": [{"name": n, "item": items} for n, items in folders],
        "variable": [{"key": "runId", "value": ""}]}

env = {"name": "shipping-service local", "values": [
    {"key": "baseUrl", "value": "http://localhost:7116", "enabled": True},
    {"key": "outboundUrl", "value": "http://localhost:7115", "enabled": True},
    {"key": "omUrl", "value": "http://localhost:7114", "enabled": True},
    {"key": "auditUrl", "value": "http://localhost:7102", "enabled": True},
    {"key": "tokenUrl", "value": "http://localhost:8080/realms/rollingstone-scm/protocol/openid-connect/token", "enabled": True}]
    + [{"key": t[3], "value": "", "type": "secret", "enabled": True} for t in TOKENS]
    + [{"key": "auditSecurityAdminSecret", "value": "", "type": "secret", "enabled": True}]}

names = [r["name"] for _, items in folders for r in items]
dupes = sorted({n for n in names if names.count(n) > 1})
if dupes:
    sys.exit("duplicate request names: " + ", ".join(dupes))

os.makedirs(OUT, exist_ok=True)
with open(os.path.join(OUT, "shipping-service.postman_collection.json"), "w") as f:
    json.dump(coll, f, indent=1)
    f.write("\n")
with open(os.path.join(OUT, "local.postman_environment.json"), "w") as f:
    json.dump(env, f, indent=2)
    f.write("\n")
print(sum(len(i) for _, i in folders), "requests in", len(folders), "folders")
