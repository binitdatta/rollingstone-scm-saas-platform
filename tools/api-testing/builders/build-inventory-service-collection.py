#!/usr/bin/env python3
"""Generates postman/inventory-service/ (the collection and the local environment) from this file.

Edit the requests here, not in the JSON: the JSON is overwritten.

    python3 tools/api-testing/builders/build-inventory-service-collection.py
    cd tools/api-testing && ./run-inventory-service.sh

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
OUT = os.path.join(ROOT, "postman", "inventory-service")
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
    ("ACME associate", "tAssoc", "acme-associate", "acmeAssociateSecret", "warehouse-associate", ACME),
    ("ACME supervisor", "tSup", "acme-supervisor", "acmeSupervisorSecret", "warehouse-supervisor", ACME),
    ("ACME manager", "tMgr", "acme-manager", "acmeManagerSecret", "warehouse-manager", ACME),
    ("ACME quality inspector", "tQa", "acme-quality", "acmeQualitySecret", "quality-inspector", ACME),
    ("ACME order manager", "tOrders", "acme-orders", "acmeOrdersSecret", "order-manager", ACME),
    ("ACME inventory controller", "tCtl", "acme-controller", "acmeControllerSecret", "inventory-controller", ACME),
    ("ACME tenant-admin", "tAdmin", "acme-admin", "acmeAdminSecret", "tenant-admin", ACME),
    ("ACME viewer", "tViewer", "acme-viewer", "acmeViewerSecret", "tenant-viewer", ACME),
    ("ACME steward", "tSteward", "acme-steward", "acmeStewardSecret", "mdm-data-steward", ACME),
    ("ACME approver", "tApprover", "acme-approver", "acmeApproverSecret", "mdm-approver", ACME),
    ("GLOBEX associate", "tGlobex", "globex-associate", "globexAssociateSecret", "warehouse-associate", GLOBEX),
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
    "// milk keeps 7 days at least (item-service minRemainingDays): lot B expires before lot A, both well before the seeded milk",
    'pm.collectionVariables.set("expA", day(10));',
    'pm.collectionVariables.set("expB", day(9));',
    'pm.collectionVariables.set("expShort", day(3));',
    'pm.collectionVariables.set("mfg", day(-1));',
    'pm.collectionVariables.set("soon", new Date(Date.now() + 3600000).toISOString());',
]


def token(label, var, suffix, secret, role, tenant, first=False):
    cid = "scm-test-inventory-" + suffix
    tests = [st(200), "const t = pm.response.json().access_token;", setv(var, "t"),
             "const claims = JSON.parse(Buffer.from(t.split('.')[1], 'base64').toString());",
             'pm.test("audience includes scm-inventory-service", () => pm.expect([].concat(claims.aud)).to.include("scm-inventory-service"));',
             f'pm.test("roles include {role}", () => pm.expect(claims.roles).to.include("{role}"));']
    tests.append(eq("claims.tenant_id", tenant, "tenant_id claim") if tenant else
                 'pm.test("no tenant_id claim", () => pm.expect(claims.tenant_id).to.be.undefined);')
    return {"name": "Token: " + label,
            "request": {"method": "POST", "header": [{"key": "Content-Type", "value": "application/x-www-form-urlencoded"}],
                        "body": {"mode": "urlencoded", "urlencoded": [
                            {"key": "grant_type", "value": "client_credentials"}, {"key": "client_id", "value": cid},
                            {"key": "client_secret", "value": "{{" + secret + "}}"}]},
                        "url": {"raw": "{{tokenUrl}}", "host": ["{{tokenUrl}}"]}, "auth": {"type": "noauth"},
                        "description": f"client_credentials token for `{cid}`. The secret is injected from infrastructure/.env by tools/api-testing/run-inventory-service.sh."},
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

# ----------------------------------------------------------------------------------------------- 1 scope and roles
R = "{{runId}}"
NJ = "DC-NJ"
P1 = "WH-NJ-PICK-A-P-001"
P2 = "WH-NJ-PICK-A-P-002"


def receipt(item, qty, loc, lot=None, exp=None, lpn=None, status=None, serials=None, facility=NJ, owner="ACME-US", uom=None, ref=None, hu=None):
    b = {"facilityCode": facility, "ownerCode": owner, "itemCode": item, "locationCode": loc, "quantity": qty}
    if uom:
        b["uom"] = uom
    if lot:
        b["lotCode"] = lot
        b["manufacturedOn"] = "{{mfg}}"
    if exp:
        b["expiresOn"] = exp
    if lpn:
        b["lpn"] = lpn
    if hu:
        b["huType"] = hu
    if status:
        b["statusCode"] = status
    if serials is not None:
        b["serialNumbers"] = serials
    b["reference"] = ref or ("ASN-PM-" + R)
    return b


scope = [
    req("NEG No token", "GET", "/api/v1/stock-balances", None, None,
        [st(401), err("AUTHENTICATION_REQUIRED"),
         'pm.test("RFC 9457 problem+json", () => pm.expect(pm.response.headers.get("Content-Type")).to.include("application/problem+json"));']),
    req("Who am I: associate (capabilities)", "GET", "/api/v1/me", "tAssoc", None,
        [st(200), J, eq("j.tenantId", ACME), eq("j.scope", "OWN_TENANT"),
         ok('["HANDLE_STOCK"].every(c => j.capabilities.includes(c))', "associate may HANDLE_STOCK"),
         ok('!j.capabilities.includes("CONTROL") && !j.capabilities.includes("APPROVE_ADJUSTMENT")', "but not CONTROL or APPROVE_ADJUSTMENT")]),
    req("Who am I: controller", "GET", "/api/v1/me", "tCtl", None,
        [st(200), J, ok('["SETUP_EDIT","SETUP_APPROVE","HANDLE_STOCK","ALLOCATE","HOLD","SUPERVISE","APPROVE_ADJUSTMENT","RECALL","CONTROL"].every(c => j.capabilities.includes(c))',
                        "inventory-controller holds every permission")]),
    req("Who am I: platform admin (template only)", "GET", "/api/v1/me", "tPAdmin", None,
        [st(200), J, ok('j.capabilities.includes("APPLY_TEMPLATE") && !j.capabilities.includes("HANDLE_STOCK")', "template capabilities, no stock")]),
    neg("viewer cannot receive (refused by the security filter)", "POST", "/api/v1/receipts", "tViewer", 403, "ACCESS_DENIED",
        receipt("CLOTH-MICROFIBER-3PK", 1, P2), idem="pm-v-" + R),
    neg("order manager cannot receive", "POST", "/api/v1/receipts", "tOrders", 403, "HANDLE_STOCK_ROLE_REQUIRED",
        receipt("CLOTH-MICROFIBER-3PK", 1, P2), idem="pm-o-" + R),
    neg("platform admin: no stock in the template", "POST", "/api/v1/receipts", "tPAdmin", 422, "NO_STOCK_IN_TEMPLATE",
        receipt("CLOTH-MICROFIBER-3PK", 1, P2), idem="pm-pa-" + R),
    neg("platform support may read ACME but never post to it", "POST", "/api/v1/receipts", "tPSupport", 403, "ACCESS_DENIED",
        receipt("CLOTH-MICROFIBER-3PK", 1, P2), idem="pm-ps-" + R, tenant=ACME),
    neg("platform admin may read ACME but never post to it", "POST", "/api/v1/receipts", "tPAdmin", 403, "TENANT_DATA_OWNED_BY_TENANT",
        receipt("CLOTH-MICROFIBER-3PK", 1, P2), idem="pm-pa2-" + R, tenant=ACME),
    req("platform support reads ACME stock", "GET", "/api/v1/stock-balances?facility=DC-CHI&size=5", "tPSupport", None,
        [st(200), J, ok("j.totalElements > 0", "ACME has stock in DC-CHI")], tenant=ACME),
    neg("ACME user names GLOBEX", "GET", "/api/v1/stock-balances", "tAssoc", 403, "TENANT_SCOPE_VIOLATION", tenant=GLOBEX),
    neg("INITECH has no inventory yet", "GET", "/api/v1/stock-balances", "tInitech", 403, "TENANT_NOT_PROVISIONED"),
    neg("GLOBEX cannot see ACME's opening transaction", "GET", "/api/v1/transactions/TX-OPENING-ACME", "tGlobex", 404, "RESOURCE_NOT_FOUND"),
    neg("a stock command needs an Idempotency-Key", "POST", "/api/v1/receipts", "tAssoc", 428, "IDEMPOTENCY_KEY_REQUIRED",
        receipt("CLOTH-MICROFIBER-3PK", 1, P2)),
    neg("a malformed Idempotency-Key", "POST", "/api/v1/receipts", "tAssoc", 400, "INVALID_IDEMPOTENCY_KEY",
        receipt("CLOTH-MICROFIBER-3PK", 1, P2), idem="bad key!"),
    neg("bean validation: negative quantity", "POST", "/api/v1/receipts", "tAssoc", 400, "VALIDATION_FAILED",
        receipt("CLOTH-MICROFIBER-3PK", -1, P2), idem="pm-val-" + R),
]

# ----------------------------------------------------------------------------------------------- 2 seeded read models
seeded = [
    req("Opening transaction of ACME (append-only, never changes)", "GET", "/api/v1/transactions/TX-OPENING-ACME", "tAssoc", None,
        [st(200), J, eq("j.type", "RECEIVE"), num("j.lines.length", 8, "8 opening lines"),
         ok("j.lines.every(l => Number(l.before.onHand) === 0 && Number(l.delta.onHand) > 0)", "every line starts from 0"),
         ok('j.lines.some(l => l.itemCode === "COLA-330-CAN" && l.lpn === "LPN-CHI-000001" && Number(l.delta.onHand) === 480)', "480 cola on pallet LPN-CHI-000001"),
         ok('j.lines.some(l => l.statusCode === "DAMAGED" && Number(l.delta.onHand) === 12)', "12 damaged cola in QA")]),
    req("Opening transaction of GLOBEX", "GET", "/api/v1/transactions/TX-OPENING-GLOBEX", "tGlobex", None,
        [st(200), J, num("j.lines.length", 1), eq("j.lines[0].itemCode", "BOLT-M8X40-ZN"), num("j.lines[0].delta.onHand", 1000)]),
    req("Ledger transactions are listed newest first", "GET", "/api/v1/transactions?q=TX-OPENING", "tAssoc", None,
        [st(200), J, ok('j.content.some(t => t.transactionNumber === "TX-OPENING-ACME")', "TX-OPENING-ACME listed"),
         ok('!j.content.some(t => t.transactionNumber === "TX-OPENING-GLOBEX")', "no GLOBEX rows for ACME")]),
    req("Where is it: shelf A02-01-A holds cloth, paint and power banks", "GET",
        "/api/v1/locations/WH-CHI-PICK-A-A02-01-A/contents?facility=DC-CHI", "tAssoc", None,
        [st(200), J, eq("j.locationCode", "WH-CHI-PICK-A-A02-01-A"),
         ok('["CLOTH-MICROFIBER-3PK","POWERBANK-10K"].every(i => j.balances.some(b => b.itemCode === i))', "cloth and power banks there")]),
    req("Power bank serial PB-1002", "GET", "/api/v1/serials/PB-1002", "tAssoc", None,
        [st(200), J, num("j.length", 1, "one serial PB-1002"), eq("j[0].itemCode", "POWERBANK-10K"), eq("j[0].ownerCode", "ACME-US"),
         eq("j[0].balance.locationCode", "WH-CHI-PICK-A-A02-01-A")]),
    req("Availability (ATP) of cola in DC-CHI by status", "GET",
        "/api/v1/availability?facility=DC-CHI&owner=ACME-US&item=COLA-330-CAN", "tOrders", None,
        [st(200), J, ok("Number(j.allocatable) <= Number(j.onHand)", "allocatable never above on hand"),
         ok('j.byStatus.some(b => b.statusCode === "DAMAGED" && Number(b.onHand) >= 12)', "DAMAGED stock shown apart"),
         ok("Number(j.onHand) >= 12", "on hand includes the damaged cola")]),
    req("Availability without an owner: every owner's stock, by owner", "GET", "/api/v1/availability?facility=DC-CHI&item=COLA-330-CAN", "tOrders", None,
        [st(200), J, eq("j.ownerCode", None), ok("j.byOwner.some(o => o.ownerCode === 'ACME-US')", "ACME-US is one of them"),
         ok("Math.abs(j.byOwner.reduce((a, o) => a + Number(o.allocatable), 0) - Number(j.allocatable)) < 0.001", "the owners add up to the total"),
         ok("Math.abs(j.byStatus.reduce((a, x) => a + Number(x.onHand), 0) - Number(j.onHand)) < 0.001", "the statuses add up to the total")]),
    req("Where an item is in stock, facility by facility", "GET", "/api/v1/availability/by-facility?owner=ACME-US&item=COLA-330-CAN", "tOrders", None,
        [st(200), J, ok('j.facilities.some(f => f.facilityCode === "DC-CHI" && Number(f.onHand) >= Number(f.allocatable))', "DC-CHI is in the list"),
         ok('j.facilities.every((f, i, a) => i === 0 || Number(a[i - 1].allocatable) >= Number(f.allocatable))', "the most first")]),
    req("An item nobody has: an empty list", "GET", "/api/v1/availability/by-facility?item=NO-SUCH-ITEM", "tOrders", None, [st(200), J, num("j.facilities.length", 0)]),
    neg("stock by facility of an unknown owner", "GET", "/api/v1/availability/by-facility?owner=NO-SUCH&item=COLA-330-CAN", "tOrders", 422, "UNKNOWN_OWNER"),
    neg("availability of an unknown owner is still an error", "GET", "/api/v1/availability?facility=DC-CHI&owner=NO-SUCH&item=COLA-330-CAN", "tOrders", 422, "UNKNOWN_OWNER"),
    req("Lot L-COLA-2611 (setup record)", "GET", "/api/v1/lots?q=L-COLA-2611", "tAssoc", None,
        [st(200), J, num("j.content.length", 1), setv("colaLotId", "j.content[0].id")]),
    req("Lot trace: where L-COLA-2611 is and every transaction", "GET", "/api/v1/lots/{{colaLotId}}/trace", "tAssoc", None,
        [st(200), J, eq("j.lotCode", "L-COLA-2611"), ok('j.transactions.some(t => t.transactionNumber === "TX-OPENING-ACME")', "opening receipt in the trace")]),
    req("Pallet LPN-CHI-000001 (setup record)", "GET", "/api/v1/handling-units?q=LPN-CHI-000001", "tAssoc", None,
        [st(200), J, num("j.content.length", 1), setv("seedPalletId", "j.content[0].id"), eq("j.content[0].sscc", "000123450000000017")]),
    req("What is on pallet LPN-CHI-000001", "GET", "/api/v1/handling-units/{{seedPalletId}}/contents", "tAssoc", None,
        [st(200), J, eq("j.lpn", "LPN-CHI-000001"), ok('j.balances.some(b => b.itemCode === "COLA-330-CAN")', "cola on it")]),
    req("Dashboard", "GET", "/api/v1/dashboard", "tViewer", None,
        [st(200), J, ok('["balancesWithStock","onHand","allocated","held","openMovements","openAllocations","activeHolds","pendingAdjustments","activeCounts","openRecalls"].every(k => k in j)', "every dashboard figure")]),
    neg("unknown transaction", "GET", "/api/v1/transactions/TX-NOPE", "tAssoc", 404, "RESOURCE_NOT_FOUND"),
]

# ----------------------------------------------------------------------------------------------- 3 setup
STATUS = "PM" + R
setup = [
    req("Stock statuses of ACME (template copy)", "GET", "/api/v1/stock-statuses?status=ACTIVE&size=50", "tViewer", None,
        [st(200), J, ok('["AVAILABLE","QC_HOLD","DAMAGED","QUARANTINE","EXPIRED","RETURNED"].every(c => j.content.some(s => s.statusCode === c))', "six statuses from the template"),
         ok('j.content.find(s => s.statusCode === "AVAILABLE").allocatable === true', "AVAILABLE is allocatable")]),
    neg("sellable but not allocatable", "POST", "/api/v1/stock-statuses", "tSteward", 422, "SELLABLE_NOT_ALLOCATABLE",
        {"statusCode": "X" + STATUS, "description": "Nonsense", "allocatable": False, "sellable": True}, idem="pm-s0-" + R),
    req("Steward creates status " + STATUS + " (DRAFT)", "POST", "/api/v1/stock-statuses", "tSteward",
        {"statusCode": STATUS, "description": "Postman inspection " + R, "allocatable": False, "sellable": False},
        [st(201), J, eq("j.status", "DRAFT"), setv("statusEtag", 'pm.response.headers.get("ETag")')], idem="pm-s1-" + R),
    neg("the steward cannot approve", "POST", "/api/v1/stock-statuses/" + STATUS + "/approve", "tSteward", 403, "APPROVER_ROLE_REQUIRED",
        {"comment": "mine"}, ifmatch="{{statusEtag}}"),
    neg("approve without If-Match", "POST", "/api/v1/stock-statuses/" + STATUS + "/approve", "tApprover", 428, "IF_MATCH_REQUIRED", {"comment": "ok"}),
    req("Approver approves it (ACTIVE)", "POST", "/api/v1/stock-statuses/" + STATUS + "/approve", "tApprover", {"comment": "Postman"},
        [st(200), J, eq("j.status", "ACTIVE"), setv("statusEtag", 'pm.response.headers.get("ETag")')], ifmatch="{{statusEtag}}"),
    neg("allocatable is locked while ACTIVE", "PUT", "/api/v1/stock-statuses/" + STATUS, "tSteward", 422, "FIELD_LOCKED_WHEN_ACTIVE",
        {"statusCode": STATUS, "description": "Postman inspection " + R, "allocatable": True, "sellable": False}, ifmatch="{{statusEtag}}"),
    req("Read AVAILABLE (its ETag)", "GET", "/api/v1/stock-statuses/AVAILABLE", "tCtl", None,
        [st(200), setv("availEtag", 'pm.response.headers.get("ETag")')]),
    neg("AVAILABLE cannot be deactivated (even before IN_USE)", "POST", "/api/v1/stock-statuses/AVAILABLE/deactivate", "tCtl", 422, "DEFAULT_STATUS",
        {"comment": "no"}, ifmatch="{{availEtag}}"),
    # owners
    neg("one owner per legal entity", "POST", "/api/v1/inventory-owners", "tSteward", 409, "DUPLICATE_LEGAL_ENTITY",
        {"ownerCode": "PM-" + R, "legalEntityCode": "ACME-US", "ownerStatus": "OPEN"}, idem="pm-o1-" + R),
    neg("owner code taken", "POST", "/api/v1/inventory-owners", "tSteward", 409, "CODE_ALREADY_EXISTS",
        {"ownerCode": "ACME-US", "legalEntityCode": "ACME-US", "ownerStatus": "OPEN"}, idem="pm-o2-" + R),
    neg("legal entity unknown to enterprise-service", "POST", "/api/v1/inventory-owners", "tSteward", 422, "INVALID_REFERENCE",
        {"ownerCode": "PM-" + R, "legalEntityCode": "NOPE-" + R, "ownerStatus": "OPEN"}, idem="pm-o3-" + R),
    req("Owner ACME-DE is still a DRAFT", "GET", "/api/v1/inventory-owners/ACME-DE", "tViewer", None, [st(200), J, eq("j.status", "DRAFT")]),
    # lots and handling units (warehouse people, ACTIVE at once)
    req("Associate registers lot A of 2 l milk", "POST", "/api/v1/lots", "tAssoc",
        {"ownerCode": "ACME-US", "itemCode": "MILK-WHOLE-2L", "lotCode": "PMA-" + R, "manufacturedOn": "{{mfg}}", "expiresOn": "{{expA}}", "originCountry": "US"},
        [st(201), J, eq("j.status", "ACTIVE"), setv("lotAId", "j.id")], idem="pm-l1-" + R),
    neg("lot already exists", "POST", "/api/v1/lots", "tAssoc", 409, "LOT_ALREADY_EXISTS",
        {"ownerCode": "ACME-US", "itemCode": "MILK-WHOLE-2L", "lotCode": "PMA-" + R, "expiresOn": "{{expA}}"}, idem="pm-l2-" + R),
    neg("cloth is not lot controlled", "POST", "/api/v1/lots", "tAssoc", 422, "ITEM_NOT_LOT_CONTROLLED",
        {"ownerCode": "ACME-US", "itemCode": "CLOTH-MICROFIBER-3PK", "lotCode": "PMX-" + R}, idem="pm-l3-" + R),
    neg("expires before it was made", "POST", "/api/v1/lots", "tAssoc", 422, "EXPIRES_BEFORE_MANUFACTURED",
        {"ownerCode": "ACME-US", "itemCode": "MILK-WHOLE-2L", "lotCode": "PMY-" + R, "manufacturedOn": "{{expA}}", "expiresOn": "{{mfg}}"}, idem="pm-l4-" + R),
    neg("viewer cannot register a lot", "POST", "/api/v1/lots", "tViewer", 403, "ACCESS_DENIED",
        {"ownerCode": "ACME-US", "itemCode": "MILK-WHOLE-2L", "lotCode": "PMZ-" + R}, idem="pm-l5-" + R),
    req("Associate registers pallet PM-" + R + " at P-002", "POST", "/api/v1/handling-units", "tAssoc",
        {"facilityCode": NJ, "ownerCode": "ACME-US", "lpn": "PM-" + R, "huType": "PALLET", "locationCode": P2},
        [st(201), J, eq("j.status", "ACTIVE"), eq("j.huStatus", "OPEN"), setv("palletId", "j.id"),
         setv("palletEtag", 'pm.response.headers.get("ETag")')], idem="pm-h1-" + R),
    neg("LPN taken", "POST", "/api/v1/handling-units", "tAssoc", 409, "LPN_ALREADY_EXISTS",
        {"facilityCode": NJ, "ownerCode": "ACME-US", "lpn": "PM-" + R, "huType": "PALLET", "locationCode": P2}, idem="pm-h2-" + R),
    neg("unknown unit type", "POST", "/api/v1/handling-units", "tAssoc", 422, "INVALID_HU_TYPE",
        {"facilityCode": NJ, "ownerCode": "ACME-US", "lpn": "PMT-" + R, "huType": "BARREL", "locationCode": P2}, idem="pm-h3-" + R),
    neg("a unit cannot stand on a blocked location", "POST", "/api/v1/handling-units", "tAssoc", 422, "LOCATION_NOT_USABLE",
        {"facilityCode": "DC-CHI", "ownerCode": "ACME-US", "lpn": "PMB-" + R, "huType": "TOTE", "locationCode": "WH-CHI-PICK-A-A02-02-A"}, idem="pm-h4-" + R),
    neg("a unit moves by command, not by edit", "PUT", "/api/v1/handling-units/{{palletId}}", "tAssoc", 422, "USE_MOVE",
        {"facilityCode": NJ, "ownerCode": "ACME-US", "lpn": "PM-" + R, "huType": "PALLET", "locationCode": P1}, ifmatch="{{palletEtag}}"),
]

# ----------------------------------------------------------------------------------------------- 4 receiving
RECA = receipt("MILK-WHOLE-2L", 30, P1, lot="PMA-" + R, exp="{{expA}}")
receiving = [
    req("Receive 30 x 2 l milk, lot A, at P-001", "POST", "/api/v1/receipts", "tAssoc", RECA,
        [st(201), J, eq("j.type", "RECEIVE"), num("j.lines.length", 1), num("j.lines[0].before.onHand", 0), num("j.lines[0].after.onHand", 30),
         eq("j.lines[0].lotCode", "PMA-" + R), eq("j.lines[0].statusCode", "AVAILABLE"),
         eq('pm.response.headers.get("Idempotent-Replayed")', "false", "first time"),
         ok('pm.response.headers.get("Location").endsWith("/api/v1/transactions/" + j.transactionNumber)', "Location of the transaction"),
         setv("rcvA", "j.transactionNumber"), setv("balA", "j.lines[0].balanceId")], idem="pm-r1-" + R),
    req("Same receipt again: replayed, nothing posted twice", "POST", "/api/v1/receipts", "tAssoc", RECA,
        [st(201), J, eq('pm.response.headers.get("Idempotent-Replayed")', "true", "Idempotent-Replayed: true"),
         'pm.test("same transaction", () => pm.expect(j.transactionNumber).to.eql(pm.collectionVariables.get("rcvA")));'],
        idem="pm-r1-" + R),
    req("Balance A has 30, not 60", "GET", "/api/v1/stock-balances/{{balA}}", "tAssoc", None,
        [st(200), J, num("j.onHand", 30), num("j.available", 30),
         'pm.test("expiresOn from the lot", () => pm.expect(j.expiresOn).to.eql(pm.collectionVariables.get("expA")));']),
    neg("same key, different receipt", "POST", "/api/v1/receipts", "tAssoc", 422, "IDEMPOTENCY_KEY_REUSED",
        receipt("MILK-WHOLE-2L", 31, P1, lot="PMA-" + R, exp="{{expA}}"), idem="pm-r1-" + R),
    req("Receive 20 x 2 l milk, lot B (expires a day earlier), at P-001", "POST", "/api/v1/receipts", "tAssoc",
        receipt("MILK-WHOLE-2L", 20, P1, lot="PMB-" + R, exp="{{expB}}"),
        [st(201), J, num("j.lines[0].after.onHand", 20), setv("balB", "j.lines[0].balanceId")], idem="pm-r2-" + R),
    req("Lot B was created by the receipt", "GET", "/api/v1/lots?q=PMB-" + R, "tAssoc", None,
        [st(200), J, num("j.content.length", 1), eq("j.content[0].status", "ACTIVE")]),
    neg("milk without a lot", "POST", "/api/v1/receipts", "tAssoc", 422, "LOT_REQUIRED",
        receipt("MILK-WHOLE-2L", 1, P1), idem="pm-r3-" + R),
    neg("milk that keeps 3 more days", "POST", "/api/v1/receipts", "tAssoc", 422, "SHELF_LIFE_TOO_SHORT",
        receipt("MILK-WHOLE-2L", 1, P1, lot="PMS-" + R, exp="{{expShort}}"), idem="pm-r4-" + R),
    neg("lot A with another expiry date", "POST", "/api/v1/receipts", "tAssoc", 422, "LOT_DATES_DIFFER",
        receipt("MILK-WHOLE-2L", 1, P1, lot="PMA-" + R, exp="{{expB}}"), idem="pm-r5-" + R),
    neg("not in the base unit", "POST", "/api/v1/receipts", "tAssoc", 422, "UOM_NOT_BASE",
        receipt("CLOTH-MICROFIBER-3PK", 1, P2, uom="CS"), idem="pm-r6-" + R),
    neg("unknown item", "POST", "/api/v1/receipts", "tAssoc", 422, "UNKNOWN_ITEM",
        receipt("NOPE-" + R, 1, P2), idem="pm-r7-" + R),
    neg("owner ACME-DE is not active", "POST", "/api/v1/receipts", "tAssoc", 422, "OWNER_NOT_ACTIVE",
        receipt("CLOTH-MICROFIBER-3PK", 1, P2, owner="ACME-DE"), idem="pm-r8-" + R),
    neg("unknown stock status", "POST", "/api/v1/receipts", "tAssoc", 422, "UNKNOWN_STOCK_STATUS",
        receipt("CLOTH-MICROFIBER-3PK", 1, P2, status="NOPE"), idem="pm-r9-" + R),
    neg("blocked location (warehouse-config)", "POST", "/api/v1/receipts", "tAssoc", 422, "LOCATION_NOT_USABLE",
        receipt("CLOTH-MICROFIBER-3PK", 1, "WH-CHI-PICK-A-A02-02-A", facility="DC-CHI"), idem="pm-r10-" + R),
    neg("a Chicago location in DC-NJ", "POST", "/api/v1/receipts", "tAssoc", 422, "LOCATION_NOT_IN_FACILITY",
        receipt("CLOTH-MICROFIBER-3PK", 1, "WH-CHI-PICK-A-A01-02-A"), idem="pm-r11-" + R),
    neg("carton-flow lane takes one item", "POST", "/api/v1/receipts", "tAssoc", 422, "LOCATION_SINGLE_ITEM",
        receipt("CLOTH-MICROFIBER-3PK", 1, "WH-CHI-PICK-A-A01-01-A", facility="DC-CHI"), idem="pm-r12-" + R),
    neg("2 power banks, 1 serial", "POST", "/api/v1/receipts", "tAssoc", 422, "SERIAL_COUNT_MISMATCH",
        receipt("POWERBANK-10K", 2, P2, serials=["PM-SN-" + R]), idem="pm-r13-" + R),
    neg("serial PB-1001 is already in stock", "POST", "/api/v1/receipts", "tAssoc", 409, "SERIAL_IN_STOCK",
        receipt("POWERBANK-10K", 1, P2, serials=["PB-1001"]), idem="pm-r14-" + R),
    neg("pallet PM-" + R + " stands at P-002, not P-001", "POST", "/api/v1/receipts", "tAssoc", 422, "HANDLING_UNIT_ELSEWHERE",
        receipt("CLOTH-MICROFIBER-3PK", 1, P1, lpn="PM-" + R), idem="pm-r15-" + R),
    req("Receive 10 cloths onto pallet PM-" + R + " at P-002", "POST", "/api/v1/receipts", "tAssoc",
        receipt("CLOTH-MICROFIBER-3PK", 10, P2, lpn="PM-" + R),
        [st(201), J, eq("j.lines[0].lpn", "PM-" + R), setv("balPal", "j.lines[0].balanceId")], idem="pm-r16-" + R),
    req("The pallet is OPEN now", "GET", "/api/v1/handling-units/{{palletId}}", "tAssoc", None, [st(200), J, eq("j.huStatus", "OPEN")]),
    req("Receive 20 cloths on a new tote PMT-" + R + " at P-002 (the unit is created)", "POST", "/api/v1/receipts", "tAssoc",
        receipt("CLOTH-MICROFIBER-3PK", 20, P2, lpn="PMT-" + R, hu="TOTE"),
        [st(201), J, setv("balC", "j.lines[0].balanceId"), setv("rcvC", "j.transactionNumber")], idem="pm-r17-" + R),
    req("Receive 7 cloths at P-001 on tote PMW-" + R + " (to be reversed)", "POST", "/api/v1/receipts", "tAssoc",
        receipt("CLOTH-MICROFIBER-3PK", 7, P1, lpn="PMW-" + R, hu="TOTE"),
        [st(201), J, setv("rcvWrong", "j.transactionNumber"), setv("balWrong", "j.lines[0].balanceId")], idem="pm-r18-" + R),
]

# ----------------------------------------------------------------------------------------------- 5 movements
movements = [
    req("Ask to move 6 cloths P-002 -> P-001 (OPEN)", "POST", "/api/v1/movements", "tAssoc",
        {"balanceId": "{{balC}}", "toLocationCode": P1, "quantity": 6},
        [st(201), J, eq("j.status", "OPEN"), num("j.requested", 6), setv("mov1", "j.movementNumber")], idem="pm-m1-" + R),
    req("Confirm 2 (PARTIALLY_CONFIRMED, one MOVE)", "POST", "/api/v1/movements/{{mov1}}/confirm", "tAssoc", {"quantity": 2},
        [st(200), J, eq("j.status", "PARTIALLY_CONFIRMED"), num("j.confirmed", 2), num("j.open", 4)], idem="pm-m2-" + R),
    neg("confirm more than is open", "POST", "/api/v1/movements/{{mov1}}/confirm", "tAssoc", 422, "OVER_CONFIRMATION",
        {"quantity": 5}, idem="pm-m3-" + R),
    req("Confirm the rest (COMPLETED)", "POST", "/api/v1/movements/{{mov1}}/confirm", "tAssoc", None,
        [st(200), J, eq("j.status", "COMPLETED"), num("j.confirmed", 6)], idem="pm-m4-" + R),
    req("Cloths on the tote: 20 - 6 = 14", "GET", "/api/v1/stock-balances/{{balC}}", "tAssoc", None, [st(200), J, num("j.onHand", 14)]),
    req("Move 1 now (MOVE with two lines)", "POST", "/api/v1/movements", "tAssoc",
        {"balanceId": "{{balC}}", "toLocationCode": P1, "quantity": 1, "confirm": True},
        [st(201), J, eq("j.status", "COMPLETED")], idem="pm-m5-" + R),
    req("Ask to move 1 and cancel it", "POST", "/api/v1/movements", "tAssoc", {"balanceId": "{{balC}}", "toLocationCode": P1, "quantity": 1},
        [st(201), J, setv("mov2", "j.movementNumber")], idem="pm-m6-" + R),
    req("Cancel it", "POST", "/api/v1/movements/{{mov2}}/cancel", "tAssoc", {"comment": "Wrong shelf"},
        [st(200), J, eq("j.status", "CANCELLED")]),
    neg("move more than is there", "POST", "/api/v1/movements", "tAssoc", 422, "INSUFFICIENT_AVAILABLE",
        {"balanceId": "{{balC}}", "toLocationCode": P1, "quantity": 999, "confirm": True}, idem="pm-m7-" + R),
    neg("move to where it already is", "POST", "/api/v1/movements", "tAssoc", 422, "SAME_PLACE",
        {"balanceId": "{{balC}}", "toLocationCode": P2, "toLpn": "PMT-" + R, "quantity": 1, "confirm": True}, idem="pm-m8-" + R),
    req("Movements list", "GET", "/api/v1/movements?q={{mov1}}", "tViewer", None, [st(200), J, num("j.content.length", 1)]),
    # pallet
    req("Hold 1 cloth on the pallet (quality)", "POST", "/api/v1/holds", "tQa",
        {"balanceId": "{{balPal}}", "holdType": "QUALITY", "reasonCode": "INSPECT", "quantity": 1},
        [st(201), J, eq("j.status", "ACTIVE"), setv("holdPal", "j.holdNumber")], idem="pm-p1-" + R),
    neg("a pallet with held stock stays put", "POST", "/api/v1/handling-units/{{palletId}}/move", "tAssoc", 422, "HU_HAS_RESERVED_STOCK",
        {"toLocationCode": P1}, idem="pm-p2-" + R),
    req("Supervisor releases that hold", "POST", "/api/v1/holds/{{holdPal}}/release", "tSup", {"reasonCode": "OK"},
        [st(200), J, eq("j.status", "RELEASED")], idem="pm-p3-" + R),
    req("Move the whole pallet to P-001 (HU_MOVE)", "POST", "/api/v1/handling-units/{{palletId}}/move", "tAssoc", {"toLocationCode": P1},
        [st(200), J, eq("j.locationCode", P1), ok('j.balances.every(b => b.locationCode === "' + P1 + '")', "its stock moved with it"),
         num("j.balances[0].onHand", 10)], idem="pm-p4-" + R),
    req("The HU_MOVE transaction", "GET", "/api/v1/transactions?type=HU_MOVE&size=1", "tAssoc", None,
        [st(200), J, eq("j.content[0].type", "HU_MOVE")]),
]

# ----------------------------------------------------------------------------------------------- 6 allocations
ALLOC = {"facilityCode": NJ, "ownerCode": "ACME-US", "itemCode": "MILK-WHOLE-2L", "quantity": 40, "demandType": "SALES_ORDER",
         "demandRef": "SO-PM-" + R, "demandLineRef": "10", "allocationKey": "SO-PM-" + R + "-10", "allowPartial": False}
allocs = [
    req("Allocate 40 x 2 l milk for SO line 10 (FEFO: lot B first)", "POST", "/api/v1/allocations", "tOrders", ALLOC,
        [st(201), J, eq("j.status", "ALLOCATED"), num("j.reserved", 40), num("j.short", 0), num("j.lines.length", 2),
         eq("j.lines[0].balance.lotCode", "PMB-" + R, "first line: lot B (expires first)"), num("j.lines[0].reserved", 20),
         eq("j.lines[1].balance.lotCode", "PMA-" + R, "then lot A"), num("j.lines[1].reserved", 20),
         eq('pm.response.headers.get("Idempotent-Replayed")', "false")]),
    req("Same allocation again: the existing one comes back", "POST", "/api/v1/allocations", "tOrders", ALLOC,
        [st(201), J, eq('pm.response.headers.get("Idempotent-Replayed")', "true"), num("j.reserved", 40)]),
    neg("same allocation key, other quantity", "POST", "/api/v1/allocations", "tOrders", 409, "ALLOCATION_KEY_IN_USE",
        dict(ALLOC, quantity=41)),
    neg("more than is free, partial not allowed", "POST", "/api/v1/allocations", "tOrders", 422, "INSUFFICIENT_AVAILABLE",
        dict(ALLOC, quantity=100, allocationKey="SO-PM-" + R + "-20", demandLineRef="20")),
    req("Partial allowed: 10 reserved, 90 short", "POST", "/api/v1/allocations", "tOrders",
        dict(ALLOC, quantity=100, allocationKey="SO-PM-" + R + "-30", demandLineRef="30", allowPartial=True),
        [st(201), J, eq("j.status", "PARTIALLY_ALLOCATED"), num("j.reserved", 10), num("j.short", 90)]),
    neg("quality cannot allocate", "POST", "/api/v1/allocations", "tQa", 403, "ALLOCATE_ROLE_REQUIRED",
        dict(ALLOC, allocationKey="SO-PM-" + R + "-40")),
    neg("unknown demand type", "POST", "/api/v1/allocations", "tOrders", 422, "INVALID_DEMAND_TYPE",
        dict(ALLOC, demandType="WISH", allocationKey="SO-PM-" + R + "-50")),
    req("Lot B: 20 on hand, 20 allocated, 0 available", "GET", "/api/v1/stock-balances/{{balB}}", "tOrders", None,
        [st(200), J, num("j.allocated", 20), num("j.available", 0)]),
    req("Associate issues 25 of line 10 (picked and shipped)", "POST", "/api/v1/allocations/SO-PM-" + R + "-10/issue", "tAssoc", {"quantity": 25},
        [st(200), J, eq("j.status", "PARTIALLY_CONSUMED"), num("j.issued", 25), num("j.open", 15)], idem="pm-a1-" + R),
    req("ISSUE took lot B first: 0 left there", "GET", "/api/v1/stock-balances/{{balB}}", "tOrders", None,
        [st(200), J, num("j.onHand", 0), num("j.allocated", 0)]),
    neg("issue more than is reserved", "POST", "/api/v1/allocations/SO-PM-" + R + "-10/issue", "tAssoc", 422, "OVER_ISSUE",
        {"quantity": 16}, idem="pm-a2-" + R),
    neg("release on a balance that has nothing left reserved (lot B was issued)", "POST", "/api/v1/allocations/SO-PM-" + R + "-10/release",
        "tOrders", 422, "NOTHING_RESERVED", {"quantity": 1, "balanceId": "{{balB}}", "reasonCode": "SHORT_PICK"}, idem="pm-a2b-" + R),
    req("Release 5 on lot A only (a short pick at that location): the rest stays reserved", "POST",
        "/api/v1/allocations/SO-PM-" + R + "-10/release", "tOrders", {"quantity": 5, "balanceId": "{{balA}}", "reasonCode": "SHORT_PICK"},
        [st(200), J, eq("j.status", "PARTIALLY_CONSUMED"), num("j.released", 5), num("j.open", 10)], idem="pm-a2c-" + R),
    req("Order manager releases the rest of line 10", "POST", "/api/v1/allocations/SO-PM-" + R + "-10/release", "tOrders",
        {"reasonCode": "ORDER_CHANGED"}, [st(200), J, eq("j.status", "RELEASED"), num("j.released", 15), num("j.open", 0)], idem="pm-a3-" + R),
    req("Release line 30", "POST", "/api/v1/allocations/SO-PM-" + R + "-30/release", "tOrders", None,
        [st(200), J, eq("j.status", "RELEASED")], idem="pm-a4-" + R),
    neg("a released allocation is closed", "POST", "/api/v1/allocations/SO-PM-" + R + "-30/issue", "tAssoc", 409, "ALLOCATION_CLOSED",
        None, idem="pm-a5-" + R),
    req("Lot A: 30 - 5 issued = 25, all free again", "GET", "/api/v1/stock-balances/{{balA}}", "tOrders", None,
        [st(200), J, num("j.onHand", 25), num("j.allocated", 0), num("j.available", 25)]),
    neg("ISSUE cannot be reversed", "POST", "/api/v1/transactions/{{issueTx}}/reverse", "tCtl", 422, "NOT_REVERSIBLE",
        {"reasonCode": "WRONG"}, idem="pm-a6-" + R),
]
# find the issue transaction number before the NOT_REVERSIBLE check
allocs.insert(len(allocs) - 1, req("Ledger of lot A shows the ISSUE", "GET", "/api/v1/stock-balances/{{balA}}/ledger", "tCtl", None,
                                   [st(200), J, "const issue = j.content.find(l => l.type === 'ISSUE');",
                                    ok("!!issue", "an ISSUE line"), setv("issueTx", "issue && issue.transactionNumber")]))

# ----------------------------------------------------------------------------------------------- 7 holds and status
quality = [
    req("Quality places a QUALITY hold on 3 loose cloths", "POST", "/api/v1/holds", "tQa",
        {"balanceId": "{{balC}}", "holdType": "QUALITY", "reasonCode": "INSPECT", "quantity": 3},
        [st(201), J, eq("j.status", "ACTIVE"), num("j.quantity", 3), eq("j.needsSecondPerson", True), setv("hold1", "j.holdNumber")],
        idem="pm-q1-" + R),
    req("Held, not moved: 13 on hand, 3 held, 10 available", "GET", "/api/v1/stock-balances/{{balC}}", "tQa", None,
        [st(200), J, num("j.onHand", 13), num("j.held", 3), num("j.available", 10)]),
    neg("the inspector cannot release their own quality hold", "POST", "/api/v1/holds/{{hold1}}/release", "tQa", 403, "FOUR_EYES_REQUIRED",
        {"reasonCode": "OK"}, idem="pm-q2-" + R),
    req("Supervisor releases 1 (PARTIALLY_RELEASED)", "POST", "/api/v1/holds/{{hold1}}/release", "tSup", {"quantity": 1, "reasonCode": "OK"},
        [st(200), J, eq("j.status", "PARTIALLY_RELEASED"), num("j.remaining", 2)], idem="pm-q3-" + R),
    req("Supervisor releases the rest", "POST", "/api/v1/holds/{{hold1}}/release", "tSup", {"reasonCode": "OK"},
        [st(200), J, eq("j.status", "RELEASED")], idem="pm-q4-" + R),
    neg("RECALL holds come from a recall", "POST", "/api/v1/holds", "tQa", 422, "USE_RECALL",
        {"balanceId": "{{balC}}", "holdType": "RECALL", "reasonCode": "X"}, idem="pm-q5-" + R),
    neg("hold more than is free", "POST", "/api/v1/holds", "tQa", 422, "INSUFFICIENT_AVAILABLE",
        {"balanceId": "{{balC}}", "holdType": "QUALITY", "reasonCode": "X", "quantity": 99}, idem="pm-q6-" + R),
    neg("the associate cannot hold", "POST", "/api/v1/holds", "tAssoc", 403, "HOLD_ROLE_REQUIRED",
        {"balanceId": "{{balC}}", "holdType": "QUALITY", "reasonCode": "X", "quantity": 1}, idem="pm-q7-" + R),
    req("Re-grade 2 cloths to DAMAGED (STATUS_CHANGE)", "POST", "/api/v1/status-changes", "tQa",
        {"balanceId": "{{balC}}", "toStatusCode": "DAMAGED", "quantity": 2, "reasonCode": "CRUSHED"},
        [st(201), J, eq("j.type", "STATUS_CHANGE"), num("j.lines.length", 2),
         ok('j.lines.some(l => l.statusCode === "DAMAGED" && Number(l.delta.onHand) === 2)', "+2 DAMAGED"),
         ok('j.lines.some(l => l.statusCode === "AVAILABLE" && Number(l.delta.onHand) === -2)', "-2 AVAILABLE"),
         setv("regrade", "j.transactionNumber")], idem="pm-q8-" + R),
    req("Re-grade 1 to the run's status " + STATUS, "POST", "/api/v1/status-changes", "tQa",
        {"balanceId": "{{balC}}", "toStatusCode": STATUS, "quantity": 1, "reasonCode": "INSPECT"},
        [st(201), J, eq("j.type", "STATUS_CHANGE")], idem="pm-q9-" + R),
    neg("same status", "POST", "/api/v1/status-changes", "tQa", 422, "SAME_STATUS",
        {"balanceId": "{{balC}}", "toStatusCode": "AVAILABLE", "quantity": 1, "reasonCode": "X"}, idem="pm-q10-" + R),
    req("Read status " + STATUS, "GET", "/api/v1/stock-statuses/" + STATUS, "tCtl", None, [st(200), setv("statusEtag", 'pm.response.headers.get("ETag")')]),
    neg("a status with stock in it cannot be deactivated", "POST", "/api/v1/stock-statuses/" + STATUS + "/deactivate", "tCtl", 409, "IN_USE",
        {"comment": "no"}, ifmatch="{{statusEtag}}"),
    req("Availability by status in DC-NJ", "GET", "/api/v1/availability?facility=DC-NJ&owner=ACME-US&item=CLOTH-MICROFIBER-3PK", "tOrders", None,
        [st(200), J, ok('j.byStatus.some(b => b.statusCode === "DAMAGED" && Number(b.onHand) >= 2)', "damaged cloths shown"),
         ok("Number(j.allocatable) < Number(j.onHand)", "damaged and inspected stock is not allocatable")]),
]

# ----------------------------------------------------------------------------------------------- 8 adjustments
adjust = [
    neg("the associate cannot ask for an adjustment", "POST", "/api/v1/adjustments", "tAssoc", 403, "SUPERVISE_ROLE_REQUIRED",
        {"balanceId": "{{balC}}", "quantityDelta": -1, "reasonCode": "LOST"}, idem="pm-j0-" + R),
    neg("zero adjustment", "POST", "/api/v1/adjustments", "tSup", 422, "ZERO_ADJUSTMENT",
        {"balanceId": "{{balC}}", "quantityDelta": 0, "reasonCode": "LOST"}, idem="pm-j1-" + R),
    req("Supervisor asks to write off 1 cloth (PENDING_APPROVAL)", "POST", "/api/v1/adjustments", "tSup",
        {"balanceId": "{{balC}}", "quantityDelta": -1, "reasonCode": "LOST"},
        [st(201), J, eq("j.status", "PENDING_APPROVAL"), setv("adj1", "j.adjustmentNumber")], idem="pm-j2-" + R),
    neg("a second one on the same balance waits", "POST", "/api/v1/adjustments", "tSup", 409, "ADJUSTMENT_PENDING",
        {"balanceId": "{{balC}}", "quantityDelta": -1, "reasonCode": "LOST"}, idem="pm-j3-" + R),
    neg("the supervisor cannot approve", "POST", "/api/v1/adjustments/{{adj1}}/approve", "tSup", 403, "APPROVE_ADJUSTMENT_ROLE_REQUIRED", {"comment": "ok"}),
    req("Manager approves: ADJUST posted", "POST", "/api/v1/adjustments/{{adj1}}/approve", "tMgr", {"comment": "Counted twice"},
        [st(200), J, eq("j.status", "APPROVED")]),
    req("Cloths: 13 - 2 - 1 re-graded - 1 lost = 9", "GET", "/api/v1/stock-balances/{{balC}}", "tSup", None, [st(200), J, num("j.onHand", 9)]),
    req("Tenant-admin asks for +5", "POST", "/api/v1/adjustments", "tAdmin", {"balanceId": "{{balC}}", "quantityDelta": 5, "reasonCode": "FOUND"},
        [st(201), J, setv("adj2", "j.adjustmentNumber")], idem="pm-j4-" + R),
    neg("and cannot approve it themselves", "POST", "/api/v1/adjustments/{{adj2}}/approve", "tAdmin", 403, "FOUR_EYES_REQUIRED", {"comment": "mine"}),
    neg("rejecting needs a comment", "POST", "/api/v1/adjustments/{{adj2}}/reject", "tMgr", 422, "COMMENT_REQUIRED", {}),
    req("Manager rejects it", "POST", "/api/v1/adjustments/{{adj2}}/reject", "tMgr", {"comment": "Not found on the shelf"},
        [st(200), J, eq("j.status", "REJECTED")]),
    req("Adjustments waiting for approval do not include it", "GET", "/api/v1/adjustments?status=PENDING_APPROVAL&size=100", "tMgr", None,
        [st(200), J, ok('!j.content.some(a => a.adjustmentNumber === pm.collectionVariables.get("adj2"))', "rejected one gone")]),
]

# ----------------------------------------------------------------------------------------------- 9 reversals, snapshot, reconciliation
control = [
    neg("the supervisor cannot reverse", "POST", "/api/v1/transactions/{{rcvWrong}}/reverse", "tSup", 403, "CONTROL_ROLE_REQUIRED",
        {"reasonCode": "WRONG_ITEM"}, idem="pm-c0-" + R),
    req("Controller reverses the wrong receipt (REVERSAL)", "POST", "/api/v1/transactions/{{rcvWrong}}/reverse", "tCtl", {"reasonCode": "WRONG_ITEM"},
        [st(201), J, eq("j.type", "REVERSAL"), num("j.lines[0].delta.onHand", -7), num("j.lines[0].after.onHand", 0),
         'pm.test("reversalOf", () => pm.expect(pm.response.json().reversalOf).to.eql(pm.collectionVariables.get("rcvWrong")));',
         setv("reversal", "j.transactionNumber")], idem="pm-c1-" + R),
    req("The original says who reversed it", "GET", "/api/v1/transactions/{{rcvWrong}}", "tCtl", None,
        [st(200), 'pm.test("reversedBy", () => pm.expect(pm.response.json().reversedBy).to.eql(pm.collectionVariables.get("reversal")));']),
    neg("twice", "POST", "/api/v1/transactions/{{rcvWrong}}/reverse", "tCtl", 409, "ALREADY_REVERSED", {"reasonCode": "AGAIN"}, idem="pm-c2-" + R),
    neg("a reversal is not reversed", "POST", "/api/v1/transactions/{{reversal}}/reverse", "tCtl", 422, "NOT_REVERSIBLE", {"reasonCode": "X"}, idem="pm-c3-" + R),
    req("Snapshot of DC-NJ", "POST", "/api/v1/snapshots", "tCtl", {"facilityCode": NJ},
        [st(201), J, eq("j.status", "COMPLETED"), ok('j.balances.some(l => l.itemCode === "MILK-WHOLE-2L")', "the milk is in it"), ok("j.lines === j.balances.length", "one line per balance"),
         setv("snapId", "j.id")], idem="pm-c4-" + R),
    req("Read it back", "GET", "/api/v1/snapshots/{{snapId}}", "tViewer", None, [st(200), J, eq("j.facilityCode", NJ)]),
    neg("the associate cannot snapshot", "POST", "/api/v1/snapshots", "tAssoc", 403, "CONTROL_ROLE_REQUIRED", {"facilityCode": NJ}, idem="pm-c5-" + R),
    neg("reconciliation: the same item twice", "POST", "/api/v1/reconciliations", "tCtl", 422, "DUPLICATE_LINE",
        {"facilityCode": NJ, "sourceSystem": "ERP", "lines": [{"ownerCode": "ACME-US", "itemCode": "MILK-WHOLE-2L", "quantity": 1},
                                                             {"ownerCode": "ACME-US", "itemCode": "MILK-WHOLE-2L", "quantity": 2}]}, idem="pm-c6-" + R),
    req("Reconcile with ERP: milk matches, cloths do not", "POST", "/api/v1/reconciliations", "tCtl",
        {"facilityCode": NJ, "sourceSystem": "ERP", "lines": [{"ownerCode": "ACME-US", "itemCode": "MILK-WHOLE-2L", "quantity": 25},
                                                             {"ownerCode": "ACME-US", "itemCode": "CLOTH-MICROFIBER-3PK", "quantity": 1}]},
        [st(201), J, eq("j.status", "MISMATCHED"), ok("j.mismatched >= 1", "at least the cloths differ"),
         ok('j.lines.some(l => l.itemCode === "MILK-WHOLE-2L" && l.status === "MATCHED")', "milk 25 = 25")], idem="pm-c7-" + R),
]

# ----------------------------------------------------------------------------------------------- 10 recall
recall = [
    req("Quality opens a recall of lot A", "POST", "/api/v1/recalls", "tQa",
        {"ownerCode": "ACME-US", "itemCode": "MILK-WHOLE-2L", "lotCode": "PMA-" + R, "reasonCode": "SUPPLIER_NOTICE"},
        [st(201), J, eq("j.status", "OPEN"), num("j.held", 25), setv("recall", "j.recallNumber")], idem="pm-x1-" + R),
    neg("one open recall per stock", "POST", "/api/v1/recalls", "tQa", 409, "RECALL_OPEN",
        {"ownerCode": "ACME-US", "itemCode": "MILK-WHOLE-2L", "lotCode": "PMA-" + R, "reasonCode": "AGAIN"}, idem="pm-x2-" + R),
    neg("receiving more of a recalled lot as AVAILABLE", "POST", "/api/v1/receipts", "tAssoc", 422, "RECALLED_STOCK",
        receipt("MILK-WHOLE-2L", 1, P1, lot="PMA-" + R, exp="{{expA}}"), idem="pm-x3-" + R),
    neg("recalled stock cannot be allocated", "POST", "/api/v1/allocations", "tOrders", 422, "INSUFFICIENT_AVAILABLE",
        dict(ALLOC, quantity=1, allocationKey="SO-PM-" + R + "-60", demandLineRef="60", lotCode="PMA-" + R)),
    neg("the opener cannot close it", "POST", "/api/v1/recalls/{{recall}}/close", "tQa", 403, "FOUR_EYES_REQUIRED",
        {"disposition": "SCRAP", "comment": "mine"}),
    neg("unknown disposition", "POST", "/api/v1/recalls/{{recall}}/close", "tCtl", 422, "INVALID_DISPOSITION", {"disposition": "BURN"}),
    req("Controller closes it with SCRAP: the held milk is written off", "POST", "/api/v1/recalls/{{recall}}/close", "tCtl",
        {"disposition": "SCRAP", "comment": "Destroyed"}, [st(200), J, eq("j.status", "CLOSED")]),
    req("Lot A is gone", "GET", "/api/v1/stock-balances/{{balA}}", "tCtl", None, [st(200), J, num("j.onHand", 0), num("j.held", 0)]),
]

# ----------------------------------------------------------------------------------------------- 11 count and clean up
def sweep(label, list_path, token, pick, var, act_name, act_method, act_path, act_token, act_body, after, counter):
    """GET a list, pick the next leftover (JS expression over j.content), act on it, loop (at most 30 times)."""
    return [
        req(label, "GET", list_path, token, None,
            [st(200), J, f"const loops = Number(pm.collectionVariables.get('{counter}') || 0) + 1; pm.collectionVariables.set('{counter}', loops);",
             f"const next = {pick};", f"pm.collectionVariables.set('{var}', next || '');",
             f"if (!next || loops > 30) {{ pm.collectionVariables.set('{counter}', 0); pm.execution.setNextRequest('{after}'); }}"]),
        req(act_name, act_method, act_path, act_token, act_body,
            [f"pm.test('HTTP 200', () => pm.expect(pm.response.code).to.eql(200));", f"pm.execution.setNextRequest('{label}');"],
            idem="pm-sweep-{{$guid}}"),
    ]


SW1 = "Leftovers of interrupted runs: open DC-NJ allocations (loops)"
SW2 = "Leftovers of interrupted runs: active DC-NJ holds (loops)"
SW3 = "Leftovers of interrupted runs: pending DC-NJ adjustments (loops)"
PLAN = "Supervisor plans a BLIND count of P-001 and P-002"
count = sweep(SW1, "/api/v1/allocations?facility=DC-NJ&size=100", "tOrders",
              "(j.content.find(a => ['ALLOCATED','PARTIALLY_ALLOCATED','PARTIALLY_CONSUMED'].includes(a.status)) || {}).allocationKey",
              "leftAlloc", "Release it", "POST", "/api/v1/allocations/{{leftAlloc}}/release", "tOrders", {"reasonCode": "CLEAN_UP"}, SW2, "swA") \
    + sweep(SW2, "/api/v1/holds?size=100", "tSup",
            "(j.content.find(h => ['ACTIVE','PARTIALLY_RELEASED'].includes(h.status) && h.balance && h.balance.facilityCode === 'DC-NJ' && h.holdType !== 'RECALL') || {}).holdNumber",
            "leftHold", "Release that hold", "POST", "/api/v1/holds/{{leftHold}}/release", "tSup", {"reasonCode": "CLEAN_UP"}, SW3, "swH") \
    + sweep(SW3, "/api/v1/adjustments?status=PENDING_APPROVAL&size=100", "tMgr",
            "(j.content.find(a => a.balance && a.balance.facilityCode === 'DC-NJ') || {}).adjustmentNumber",
            "leftAdj", "Reject it", "POST", "/api/v1/adjustments/{{leftAdj}}/reject", "tMgr", {"comment": "Left over by an interrupted test run"},
            "NEG the associate cannot plan counts", "swJ")
count += [
    neg("the associate cannot plan counts", "POST", "/api/v1/count-plans", "tAssoc", 403, "SUPERVISE_ROLE_REQUIRED",
        {"facilityCode": NJ, "countType": "BLIND", "locationCodes": [P1, P2]}, idem="pm-k0-" + R),
    req("Supervisor plans a BLIND count of P-001 and P-002", "POST", "/api/v1/count-plans", "tSup",
        {"facilityCode": NJ, "countType": "BLIND", "locationCodes": [P1, P2]},
        [st(201), J, eq("j.status", "PLANNED"), num("j.tasks", 2), setv("plan", "j.planNumber")], idem="pm-k1-" + R),
    req("Release it to the floor", "POST", "/api/v1/count-plans/{{plan}}/release", "tSup", None, [st(200), J, eq("j.status", "RELEASED")]),
    req("The associate sees no system quantities", "GET", "/api/v1/count-plans/{{plan}}", "tAssoc", None,
        [st(200), J, eq("j.systemQuantitiesHidden", True), setv("task1", f'j.taskList.find(t => t.locationCode === "{P1}").taskId'),
         setv("task2", f'j.taskList.find(t => t.locationCode === "{P2}").taskId')]),
    neg("closing with uncounted locations", "POST", "/api/v1/count-plans/{{plan}}/close", "tSup", 422, "TASKS_OPEN", None),
    neg("counting milk without its lot", "POST", "/api/v1/count-tasks/{{task1}}/observations", "tAssoc", 422, "LOT_REQUIRED",
        {"ownerCode": "ACME-US", "itemCode": "MILK-WHOLE-2L", "quantity": 0}, idem="pm-k2-" + R),
    req("P-001: lot A is empty (0)", "POST", "/api/v1/count-tasks/{{task1}}/observations", "tAssoc",
        {"ownerCode": "ACME-US", "itemCode": "MILK-WHOLE-2L", "lotCode": "PMA-" + R, "quantity": 0},
        [st(201), J, 'pm.test("the plan comes back", () => pm.expect(j.planNumber).to.eql(pm.collectionVariables.get("plan")));'], idem="pm-k3-" + R),
    req("P-002: 3 loose cloths counted, the system has none", "POST", "/api/v1/count-tasks/{{task2}}/observations", "tAssoc",
        {"ownerCode": "ACME-US", "itemCode": "CLOTH-MICROFIBER-3PK", "quantity": 3}, [st(201)], idem="pm-k4a-" + R),
    req("The list of differences hides a blind count's system quantity from the associate", "GET", "/api/v1/count-variances?facility=DC-NJ&status=OPEN&size=100", "tAssoc", None,
        [st(200), J, 'const mine = j.content.find(v => v.planNumber === pm.collectionVariables.get("plan"));',
         ok("!!mine && mine.counted === 3 && !('systemQty' in mine) && !('variance' in mine)", "counted yes, system quantity and difference no"),
         setv("varId", "mine.varianceId")]),
    req("The supervisor sees the difference and may still send it back", "GET", "/api/v1/count-variances/{{varId}}", "tSup", None,
        [st(200), J, ok("j.systemQty === 0 && j.variance === 3 && j.round === 1", "3 counted, the system has none"), eq("j.canAccept", True), eq("j.canRecount", True),
         eq("j.correctedSinceCount", False), ok("Array.isArray(j.lastMovements) && Array.isArray(j.sameItemInThisCount) && Array.isArray(j.otherRounds)", "the facts to judge it")]),
    req("The associate gets that one without quantities", "GET", "/api/v1/count-variances/{{varId}}", "tAssoc", None,
        [st(200), J, eq("j.systemQuantitiesHidden", True), ok("!('stockNow' in j) && !('variance' in j) && !('lastMovements' in j)", "no hint of the system quantity")]),
    neg("a difference that does not exist", "GET", "/api/v1/count-variances/999999999", "tSup", 404, "RESOURCE_NOT_FOUND"),
    req("The supervisor doubts it and sends the location back", "POST", "/api/v1/count-variances/{{varId}}/reject", "tSup", {"comment": "Count it again"}, [st(200)]),
    req("It is decided now, so nobody can decide it twice", "GET", "/api/v1/count-variances/{{varId}}", "tSup", None,
        [st(200), J, eq("j.status", "REJECTED"), eq("j.canAccept", False), eq("j.canRecount", False)]),
    req("P-002, counted again: no loose cloths (0)", "POST", "/api/v1/count-tasks/{{task2}}/observations", "tAssoc",
        {"ownerCode": "ACME-US", "itemCode": "CLOTH-MICROFIBER-3PK", "quantity": 0}, [st(201)], idem="pm-k4-" + R),
    req("Close: stock nobody reported becomes a zero count", "POST", "/api/v1/count-plans/{{plan}}/close", "tSup", None,
        [st(200), J, eq("j.status", "CLOSED"), ok("j.openVariances >= 2", "variances to decide")]),
    req("The differences of this count", "GET", "/api/v1/count-variances?facility=DC-NJ&status=OPEN&size=100", "tSup", None,
        [st(200), J, 'const mine = j.content.filter(v => v.planNumber === pm.collectionVariables.get("plan"));',
         ok("mine.length >= 2 && mine.every(v => v.variance < 0 && v.counted === 0)", "stock nobody reported is missing"), setv("varId", "mine[0].varianceId")]),
    req("After the close it can be accepted, but not counted again in this count", "GET", "/api/v1/count-variances/{{varId}}", "tSup", None,
        [st(200), J, eq("j.planStatus", "CLOSED"), eq("j.canAccept", True), eq("j.canRecount", False)]),
    req("Supervisor accepts every open variance (one per request, loops)", "GET", "/api/v1/count-plans/{{plan}}", "tSup", None,
        [st(200), "const loops = Number(pm.collectionVariables.get('varLoops') || 0) + 1; pm.collectionVariables.set('varLoops', loops);",
         "const j = pm.response.code === 200 ? pm.response.json() : { taskList: [] };",
         "const open = (j.taskList || []).flatMap(t => t.observations).filter(o => o.varianceStatus === 'OPEN');",
         "pm.collectionVariables.set('nextVariance', open.length ? open[0].varianceId : '');",
         "if (!open.length || loops > 30) { pm.collectionVariables.set('varLoops', 0); pm.execution.setNextRequest('All DC-NJ adjustments of this run are approved (loops)'); }"]),
    req("Accept the next variance (asks for an adjustment)", "POST", "/api/v1/count-variances/{{nextVariance}}/accept", "tSup",
        {"comment": "Postman clean-up"},
        [st(200), "pm.execution.setNextRequest('Supervisor accepts every open variance (one per request, loops)');"]),
    req("All DC-NJ adjustments of this run are approved (loops)", "GET", "/api/v1/adjustments?status=PENDING_APPROVAL&size=100", "tMgr", None,
        [st(200), J, "const loops = Number(pm.collectionVariables.get('adjLoops') || 0) + 1; pm.collectionVariables.set('adjLoops', loops);",
         "const next = j.content.find(a => a.balance && a.balance.facilityCode === 'DC-NJ');",
         "pm.collectionVariables.set('nextAdj', next ? next.adjustmentNumber : '');",
         "if (!next || loops > 30) { pm.collectionVariables.set('adjLoops', 0); pm.execution.setNextRequest('DC-NJ is empty again'); }"]),
    req("Manager approves the next one", "POST", "/api/v1/adjustments/{{nextAdj}}/approve", "tMgr", {"comment": "Count accepted"},
        [st(200), J, eq("j.status", "APPROVED"), "pm.execution.setNextRequest('All DC-NJ adjustments of this run are approved (loops)');"]),
    req("DC-NJ is empty again", "GET", "/api/v1/stock-balances?facility=DC-NJ&size=50", "tSup", None,
        [st(200), J, num("j.totalElements", 0, "no stock left in DC-NJ (the next run starts clean)")]),
    req("The pallet is EMPTY again", "GET", "/api/v1/handling-units/{{palletId}}", "tAssoc", None, [st(200), J, eq("j.huStatus", "EMPTY")]),
]

# ----------------------------------------------------------------------------------------------- 12 template
TPL = "TPL" + R
template = [
    neg("platform support cannot edit the template", "POST", "/api/v1/stock-statuses", "tPSupport", 403, "ACCESS_DENIED",
        {"statusCode": TPL, "description": "x", "allocatable": False, "sellable": False}, idem="pm-t0-" + R),
    req("Platform steward drafts template status " + TPL, "POST", "/api/v1/stock-statuses", "tPStew",
        {"statusCode": TPL, "description": "Template status " + R, "allocatable": False, "sellable": False},
        [st(201), J, eq("j.status", "DRAFT"), setv("tplEtag", 'pm.response.headers.get("ETag")')], idem="pm-t1-" + R),
    req("Platform approver approves it", "POST", "/api/v1/stock-statuses/" + TPL + "/approve", "tPAppr", {"comment": "ok"},
        [st(200), J, eq("j.status", "ACTIVE")], ifmatch="{{tplEtag}}"),
    neg("a tenant cannot apply the template", "POST", "/api/v1/tenants/" + GLOBEX + "/apply-template", "tAdmin", 403, "PLATFORM_ADMIN_REQUIRED", None),
    req("Platform admin applies the template to GLOBEX", "POST", "/api/v1/tenants/" + GLOBEX + "/apply-template", "tPAdmin", None,
        [st(200), J, ok("j.stock_status >= 1", "the new status copied")]),
    req("GLOBEX has it now", "GET", "/api/v1/stock-statuses/" + TPL, "tGlobex", None, [st(200), J, eq("j.statusCode", TPL)]),
    req("Tenants with stock counts (platform admin)", "GET", "/api/v1/tenants", "tPAdmin", None,
        [st(200), J, "const list = Array.isArray(j) ? j : j.content;",
         ok('list.some(t => t.tenantCode === "ACME" && t.activeCounts["stock-balances"] > 0)', "ACME holds stock")]),
]

# ----------------------------------------------------------------------------------------------- 13 audit
WANTED = ["InventoryReceived", "InventoryMoved", "HandlingUnitMoved", "StockAllocated", "InventoryIssued", "AllocationReleased",
          "InventoryHeld", "HoldReleased", "StockStatusChanged", "AdjustmentRequested", "AdjustmentApproved", "AdjustmentRejected",
          "InventoryAdjusted", "TransactionReversed", "InventorySnapshotTaken", "InventoryReconciled", "RecallOpened", "RecallClosed",
          "CountPlanCreated", "CountPlanClosed", "CountVarianceAccepted", "MovementRequested", "MovementCancelled"]
audit = [
    req("Stock changes are audit evidence (polls audit-service)", "GET",
        "/api/v1/audit-events?sourceService=inventory-service&category=BUSINESS&size=200", "tAuditReader", None,
        [st(200), "const types = (pm.response.json().content || []).map(i => i.eventType);",
         "const wanted = " + json.dumps(WANTED) + ";",
         "const missing = wanted.filter(w => !types.includes(w));",
         "const polls = Number(pm.collectionVariables.get('auditPolls') || 0);",
         "if (missing.length && polls < 15) { pm.collectionVariables.set('auditPolls', polls + 1); const until = Date.now() + 1000; while (Date.now() < until) {} pm.execution.setNextRequest(pm.info.requestName); return; }",
         "pm.collectionVariables.set('auditPolls', 0);",
         "pm.test('in the audit trail: ' + wanted.join(', '), () => pm.expect(missing).to.eql([]));"], base="{{auditUrl}}"),
    req("Template application is configuration evidence", "GET",
        "/api/v1/audit-events?sourceService=inventory-service&category=CONFIGURATION&size=200", "tAuditReader", None,
        [st(200), "const types = (pm.response.json().content || []).map(i => i.eventType);",
         "const polls = Number(pm.collectionVariables.get('auditPolls') || 0);",
         "if (!types.includes('InventoryTemplateApplied') && polls < 15) { pm.collectionVariables.set('auditPolls', polls + 1); const until = Date.now() + 1000; while (Date.now() < until) {} pm.execution.setNextRequest(pm.info.requestName); return; }",
         "pm.collectionVariables.set('auditPolls', 0);",
         "pm.test('InventoryTemplateApplied recorded', () => pm.expect(types).to.include('InventoryTemplateApplied'));"], base="{{auditUrl}}"),
]

clean_up = [
    req("Read {0} (its ETag)".format(STATUS), "GET", "/api/v1/stock-statuses/" + STATUS, "tCtl", None, [st(200), setv("retireEtag", 'pm.response.headers.get("ETag")')]),
    req("Clean up: retire " + STATUS + ", nobody should find it in a list to choose from", "POST", "/api/v1/stock-statuses/" + STATUS + "/deactivate", "tCtl",
        {"comment": "Retired: made by an automated test"}, [st(200), J, ok('j.status !== "ACTIVE"', "no longer active")], ifmatch="{{retireEtag}}"),
]

folders = [("0 Tokens", tokens), ("1 Tenant scope & roles", scope), ("2 Read models (seeded stock)", seeded),
           ("3 Setup: statuses, owners, lots, pallets", setup), ("4 Receiving (DC-NJ)", receiving), ("5 Movements and pallets", movements),
           ("6 Allocation, issue, release", allocs), ("7 Holds and status changes", quality), ("8 Adjustments (four eyes)", adjust),
           ("9 Reversal, snapshot, reconciliation", control), ("10 Recall", recall), ("11 Count, and clean up DC-NJ", count),
           ("12 Platform template", template), ("13 Audit evidence", audit), ("14 Clean up", clean_up)]

coll = {"info": {"name": "inventory-service",
                 "description": "Rollingstone SCM inventory: tenant scope and roles; the seeded stock (opening transactions, where is it, serials, ATP, lot trace, pallets); "
                                "setup under four eyes; then a run in DC-NJ that receives (idempotent, lot, shelf-life, unit, serial and location rules), moves "
                                "(confirmations, a whole pallet), allocates FEFO and issues, holds and re-grades, adjusts under four eyes, reverses, snapshots and "
                                "reconciles, recalls and scraps, and finally counts DC-NJ to zero so the next run starts clean; template propagation; audit evidence. "
                                "Run with tools/api-testing/run-inventory-service.sh (secrets from infrastructure/.env).",
                 "schema": "https://schema.getpostman.com/json/collection/v2.1.0/collection.json"},
        "item": [{"name": n, "item": items} for n, items in folders],
        "variable": [{"key": "runId", "value": ""}]}

env = {"name": "inventory-service local", "values": [
    {"key": "baseUrl", "value": "http://localhost:7111", "enabled": True},
    {"key": "auditUrl", "value": "http://localhost:7102", "enabled": True},
    {"key": "tokenUrl", "value": "http://localhost:8080/realms/rollingstone-scm/protocol/openid-connect/token", "enabled": True}]
    + [{"key": t[3], "value": "", "type": "secret", "enabled": True} for t in TOKENS]
    + [{"key": "auditSecurityAdminSecret", "value": "", "type": "secret", "enabled": True}]}

os.makedirs(OUT, exist_ok=True)
with open(os.path.join(OUT, "inventory-service.postman_collection.json"), "w") as f:
    json.dump(coll, f, indent=1)
    f.write("\n")
with open(os.path.join(OUT, "local.postman_environment.json"), "w") as f:
    json.dump(env, f, indent=2)
    f.write("\n")
print(sum(len(i) for _, i in folders), "requests in", len(folders), "folders")
