#!/usr/bin/env python3
"""Generates postman/mcp-gateway/ (the collection and the local environment) from this file.

Edit the requests here, not in the JSON: the JSON is overwritten.

    python3 tools/api-testing/builders/build-mcp-gateway-collection.py
    cd tools/api-testing && ./run-mcp-gateway.sh

Two kinds of requests:
  MCP      JSON-RPC 2.0 over Streamable HTTP to /mcp/inventory, /mcp/orders, /mcp/procurement, /mcp/warehouse, with AI agents' tokens
           (client credentials of scm-agent-*). A tool call that the gateway refuses is an MCP result with isError true
           (HTTP 200); only a missing/invalid token (401) or a token without the ai-agent role (403) is an HTTP error.
  REST     /api/v1 with people's tokens (governor, operator, viewer, platform staff): registry, grants, policies, tool
           calls, proposals, metrics.
The run reads real ACME data through the gateway (purchase orders, sales orders, stock), so the gateway exchanges each
agent token at Keycloak for one of inventory-, order-management- or purchase-order-service. It proposes an order hold,
an inventory adjustment and a purchase order; nothing changes in those services (checked: stock on hand unchanged).
Every run makes new proposals, grants one tool and revokes it, switches one tool off and on and changes one policy and
restores it. Python standard library only.
"""
import json, os, re, sys

ROOT = sys.argv[1] if len(sys.argv) > 1 else os.path.abspath(os.path.join(os.path.dirname(__file__), "..", "..", ".."))
OUT = os.path.join(ROOT, "postman", "mcp-gateway")
ACME = "7c9e6679-7425-40de-944b-e07fc1f90ae7"
GLOBEX = "3f2b8e1a-5d4c-4b9a-8e7f-1a2b3c4d5e6f"
GW = "scm-mcp-gateway"


def body_of(b):
    if b is None:
        return None
    raw = b if isinstance(b, str) else json.dumps(b, indent=2)
    raw = re.sub(r'"__NUM_(\w+)__"', r"{{\1}}", raw)          # numbers that come from variables
    return {"mode": "raw", "raw": raw, "options": {"raw": {"language": "json"}}}


def req(name, method, path, token=None, body=None, tests=(), tenant=None, pre=None, base="{{baseUrl}}", headers=None, desc=None):
    h = []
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


def ok(expr, label):
    expr = re.sub(r'"([^"]*\{\{[^"]*)"', lambda m: 'pm.variables.replaceIn("' + m.group(1) + '")', expr)
    return f'pm.test({json.dumps(label)}, () => pm.expect({expr}).to.be.true);'


def eq(expr, value, label=None):
    v = json.dumps(value)
    if isinstance(value, str) and "{{" in value:
        v = "pm.variables.replaceIn(" + json.dumps(value) + ")"
    return f'pm.test({json.dumps(label or (expr + " = " + str(value)))}, () => pm.expect({expr}).to.eql({v}));'


def setv(var, expr):
    return f'pm.collectionVariables.set("{var}", {expr});'


J = "const j = pm.response.json();"
PROBLEM = 'pm.test("RFC 9457 problem+json", () => pm.expect(pm.response.headers.get("Content-Type")).to.include("application/problem+json"));'


def neg(name, method, path, token, code, error, body=None, **kw):
    return req("NEG " + name, method, path, token, body, [st(code), err(error), PROBLEM], **kw)


# ----------------------------------------------------------------------------------------------- MCP helpers
MCP_HEADERS = {"Accept": "application/json, text/event-stream", "X-Agent-Run-Id": "{{runUuid}}", "X-Correlation-Id": "nm-{{runId}}"}
_ids = [0]


def mcp(name, server, token, method, params=None, tests=(), pre=None, desc=None):
    _ids[0] += 1
    body = {"jsonrpc": "2.0", "id": _ids[0], "method": method}
    if params is not None:
        body["params"] = params
    return req(name, "POST", "/mcp/" + server, token, body, tests, pre=pre, headers=MCP_HEADERS, desc=desc)


R = "const r = pm.response.json().result;"


def call_ok(name, server, token, tool, args, tests=(), pre=None, desc=None):
    """A tool call that succeeds: HTTP 200, a result with isError false and structured content s."""
    return mcp(name, server, token, "tools/call", {"name": tool, "arguments": args},
               [st(200), R, 'pm.test("tool answered (isError false)", () => pm.expect(r.isError, (r.content||[]).map(c => c.text).join(" ")).to.eql(false));',
                "const s = r.structuredContent || {};"] + list(tests), pre=pre, desc=desc)


def call_err(name, server, token, tool, args, contains, tests=(), pre=None):
    """A tool call the gateway refuses or that fails: HTTP 200 with isError true and the reason in the text."""
    return mcp("NEG " + name, server, token, "tools/call", {"name": tool, "arguments": args},
               [st(200), R, 'pm.test("isError true", () => pm.expect(r.isError).to.eql(true));',
                "const text = (r.content || []).map(c => c.text).join(' ');",
                f'pm.test({json.dumps("says: " + contains)}, () => pm.expect(text).to.include(pm.variables.replaceIn({json.dumps(contains)})));']
               + list(tests), pre=pre)


# ----------------------------------------------------------------------------------------------- tokens
TOKENS = [  # (label, var, client id, secret var, role, tenant)
    ("agent ACME inventory controller", "aInv", "scm-agent-acme-inventory-controller", "agentInvSecret", "ai-agent", ACME),
    ("agent ACME buyer", "aBuyer", "scm-agent-acme-buyer", "agentBuyerSecret", "ai-agent", ACME),
    ("agent ACME order desk", "aDesk", "scm-agent-acme-order-desk", "agentDeskSecret", "ai-agent", ACME),
    ("agent ACME wave planner", "aWave", "scm-agent-acme-wave-planner", "agentWaveSecret", "ai-agent", ACME),
    ("agent ACME without grants", "aNoGrant", "scm-agent-acme-ungranted", "agentUngrantedSecret", "ai-agent", ACME),
    ("ACME client without the ai-agent role", "aNoRole", "scm-agent-acme-no-role", "agentNoRoleSecret", "tenant-viewer", ACME),
    ("agent GLOBEX buyer", "aGlobex", "scm-agent-globex-buyer", "agentGlobexSecret", "ai-agent", GLOBEX),
    ("ACME AI governance admin", "tGov", "scm-test-mcp-acme-governor", "acmeGovernorSecret", "ai-governance-admin", ACME),
    ("ACME AI agent operator", "tOp", "scm-test-mcp-acme-operator", "acmeOperatorSecret", "ai-agent-operator", ACME),
    ("ACME tenant-admin", "tAdmin", "scm-test-mcp-acme-admin", "acmeAdminSecret", "tenant-admin", ACME),
    ("ACME viewer", "tViewer", "scm-test-mcp-acme-viewer", "acmeViewerSecret", "tenant-viewer", ACME),
    ("ACME order manager (no gateway role)", "tOrders", "scm-test-mcp-acme-orders", "acmeOrdersSecret", "order-manager", ACME),
    ("GLOBEX AI governance admin", "tGlobexGov", "scm-test-mcp-globex-governor", "globexGovernorSecret", "ai-governance-admin", GLOBEX),
    ("platform support", "tPSupport", "scm-test-mcp-platform-support", "platformSupportSecret", "platform-support", None),
    ("platform admin", "tPAdmin", "scm-test-mcp-platform-admin", "platformAdminSecret", "platform-admin", None),
]

RUN_PRE = [
    "const run = Date.now().toString(36).toUpperCase();",
    'pm.collectionVariables.set("runId", run);',
    'pm.collectionVariables.set("runUuid", pm.variables.replaceIn("{{$guid}}"));',
]


def token(label, var, cid, secret, role, tenant, first=False):
    tests = [st(200), "const t = pm.response.json().access_token;", setv(var, "t"),
             "const claims = JSON.parse(Buffer.from(t.split('.')[1], 'base64').toString());",
             f'pm.test("audience includes {GW}", () => pm.expect([].concat(claims.aud)).to.include("{GW}"));',
             f'pm.test("roles include {role}", () => pm.expect(claims.roles).to.include("{role}"));',
             eq("claims.azp", cid, "azp is the client")]
    tests.append(eq("claims.tenant_id", tenant, "tenant_id claim") if tenant else
                 'pm.test("no tenant_id claim", () => pm.expect(claims.tenant_id).to.be.undefined);')
    if role == "ai-agent":
        tests.append('pm.test("short-lived agent token (<= 5 min)", () => pm.expect(claims.exp - claims.iat).to.be.at.most(300));')
    return {"name": "Token: " + label,
            "request": {"method": "POST", "header": [{"key": "Content-Type", "value": "application/x-www-form-urlencoded"}],
                        "body": {"mode": "urlencoded", "urlencoded": [
                            {"key": "grant_type", "value": "client_credentials"}, {"key": "client_id", "value": cid},
                            {"key": "client_secret", "value": "{{" + secret + "}}"}]},
                        "url": {"raw": "{{tokenUrl}}", "host": ["{{tokenUrl}}"]}, "auth": {"type": "noauth"},
                        "description": f"client_credentials token for `{cid}`. The secret is injected from infrastructure/.env by "
                                       "tools/api-testing/run-mcp-gateway.sh."},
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

RUN = "{{runId}}"

# ----------------------------------------------------------------------------------------------- 1 MCP protocol and identity
protocol = [
    req("NEG MCP without a token: 401 and where to get one", "POST", "/mcp/inventory", None,
        {"jsonrpc": "2.0", "id": 1, "method": "tools/list"},
        [st(401), "const h = pm.response.headers.get('WWW-Authenticate') || '';",
         ok("h.startsWith('Bearer')", "WWW-Authenticate: Bearer"),
         ok("h.includes('resource_metadata=') && h.includes('/.well-known/oauth-protected-resource/mcp/inventory')",
            "points to the protected resource metadata")], headers={"Accept": "application/json, text/event-stream"}),
    req("NEG MCP with a garbage token: 401", "POST", "/mcp/orders", None, {"jsonrpc": "2.0", "id": 1, "method": "tools/list"},
        [st(401)], headers={"Accept": "application/json, text/event-stream", "Authorization": "Bearer not-a-jwt"}),
    req("Protected resource metadata (RFC 9728) of /mcp/procurement", "GET", "/.well-known/oauth-protected-resource/mcp/procurement", None, None,
        [st(200), J, eq("j.resource", "{{baseUrl}}/mcp/procurement", "resource is the endpoint"),
         ok("j.authorization_servers.length === 1 && j.authorization_servers[0].endsWith('/realms/rollingstone-scm')", "Keycloak realm is the authorization server")]),
    mcp("NEG MCP with a client that is not an agent: 403", "inventory", "aNoRole", "tools/list", None,
        [st(403), ok("(pm.response.headers.get('WWW-Authenticate') || '').includes('insufficient_scope')", "insufficient_scope")]),
    mcp("NEG MCP with a person's token (tenant-viewer): 403", "orders", "tViewer", "tools/list", None, [st(403)]),
    mcp("initialize: inventory server", "inventory", "aInv", "initialize",
        {"protocolVersion": "2025-06-18", "capabilities": {}, "clientInfo": {"name": "newman", "version": "1.0"}},
        [st(200), J, eq("j.result.serverInfo.name", "scm-inventory"), ok("!!j.result.capabilities.tools", "offers tools"),
         ok("typeof j.result.instructions === 'string' && j.result.instructions.length > 20", "server instructions for the model")]),
    mcp("tools/list: inventory (11 tools)", "inventory", "aInv", "tools/list", None,
        [st(200), J, "const names = j.result.tools.map(t => t.name).sort();",
         eq("names", sorted(["get_item_availability", "find_stock_by_facility", "list_stock_balances", "list_inventory_holds", "list_inventory_transactions",
                             "propose_inventory_adjustment", "list_count_variances", "get_count_variance", "get_inventory_reconciliation",
                             "propose_variance_decision", "propose_stock_count"])),
         "const adj = j.result.tools.find(t => t.name === 'propose_inventory_adjustment');",
         ok("adj.annotations.readOnlyHint === false", "propose_* is not read-only"),
         ok("adj.inputSchema.required.includes('rationale')", "a proposal needs a rationale"),
         ok("j.result.tools.find(t => t.name === 'list_stock_balances').annotations.readOnlyHint === true", "list_* is read-only")]),
    mcp("tools/list: orders (6 tools)", "orders", "aDesk", "tools/list", None,
        [st(200), J, eq("j.result.tools.length", 6)]),
    mcp("tools/list: procurement (5 tools)", "procurement", "aBuyer", "tools/list", None,
        [st(200), J, eq("j.result.tools.length", 5),
         ok("j.result.tools.find(t => t.name === 'propose_purchase_order').inputSchema.properties.lines.maxItems === 50", "1-50 PO lines")]),
    mcp("tools/list: warehouse (4 tools)", "warehouse", "aWave", "tools/list", None,
        [st(200), J, eq("j.result.tools.length", 4),
         ok("j.result.tools.find(t => t.name === 'propose_wave').inputSchema.properties.orders.maxItems === 50", "1-50 orders in a wave")]),
]

# ----------------------------------------------------------------------------------------------- 2 reads (token exchange)
STOCK = 's.content.find(b => Number(b.available) >= 2)'
reads = [
    call_ok("inventory controller: stock of COLA-330-CAN at DC-CHI", "inventory", "aInv", "list_stock_balances",
            {"facility": "DC-CHI", "item": "COLA-330-CAN", "size": 50},
            [ok("s.totalElements > 0", "inventory-service answered with balances"),
             f"const b = {STOCK};", ok("!!b", "a balance with at least 2 available"),
             setv("stOwner", "b.ownerCode"), setv("stLocation", "b.locationCode"), setv("stLot", "b.lotCode || ''"),
             setv("stUom", "b.uom"), setv("stStatus", "b.statusCode"), setv("stLpn", "b.lpn || ''"), setv("stOnHand", "Number(b.onHand)"),
             setv("stTooMuch", "-(Number(b.available) + 1)")]),
    call_ok("inventory controller: availability", "inventory", "aInv", "get_item_availability",
            {"facility": "DC-CHI", "owner": "{{stOwner}}", "item": "COLA-330-CAN"}, [ok("Object.keys(s).length > 0", "an answer")]),
    call_ok("inventory controller: holds", "inventory", "aInv", "list_inventory_holds", {"size": 5}, [ok("'content' in s", "a page")]),
    call_ok("inventory controller: transactions", "inventory", "aInv", "list_inventory_transactions", {"type": "RECEIVE", "size": 5},
            [ok("'content' in s", "a page")]),
    call_ok("buyer: purchase orders", "procurement", "aBuyer", "list_purchase_orders", {"size": 5},
            [ok("s.totalElements > 0", "purchase-order-service answered"), setv("poNumber", "s.content[0].poNumber")]),
    call_ok("buyer: one purchase order", "procurement", "aBuyer", "get_purchase_order", {"po_number": "{{poNumber}}"},
            [eq("s.poNumber", "{{poNumber}}"), ok("Array.isArray(s.lines) && s.lines.length > 0", "with its lines")]),
    call_ok("buyer: expected receipts at DC-CHI", "procurement", "aBuyer", "list_expected_receipts", {"facility": "DC-CHI", "size": 5},
            [ok("'content' in s", "a page")]),
    call_ok("buyer: purchase orders with an item on a line", "procurement", "aBuyer", "list_purchase_orders", {"item": "COLA-330-CAN", "size": 5},
            [ok("s.totalElements > 0", "found by item code"), ok("s.itemTotals.length > 0", "with the item's totals"),
             ok("s.content.every(o => o.itemDeliveries.length > 0)", "and its deliveries on each order"),
             ok("!('createdBy' in s.content[0])", "a short row")]),
    call_ok("buyer: what is still to arrive of an item", "procurement", "aBuyer", "list_expected_receipts",
            {"facility": "DC-CHI", "item": "COLA-330-CAN", "size": 5},
            [ok("s.content.every(e => e.itemCode === 'COLA-330-CAN')", "only that item"),
             ok("s.totals.length === 1 && s.totals[0].deliveries === s.totalElements", "the total covers every matching delivery")]),
    call_ok("buyer: availability (granted to buyers too)", "inventory", "aBuyer", "get_item_availability",
            {"facility": "DC-CHI", "owner": "{{stOwner}}", "item": "COLA-330-CAN"}),
    call_ok("buyer: availability without knowing the owner", "inventory", "aBuyer", "get_item_availability", {"facility": "DC-CHI", "item": "COLA-330-CAN"},
            [ok("s.byOwner.length > 0", "by owner")]),
    call_ok("order desk: a RELEASED order", "orders", "aDesk", "list_sales_orders", {"status": "RELEASED", "size": 5},
            [ok("s.content.length > 0", "an open (RELEASED) order exists"), setv("soOpen", "s.content[0].orderNumber")]),
    call_ok("order desk: a CLOSED order", "orders", "aDesk", "list_sales_orders", {"status": "CLOSED", "size": 1},
            [ok("s.content.length > 0", "a CLOSED order exists"), setv("soClosed", "s.content[0].orderNumber")]),
    call_ok("order desk: one order", "orders", "aDesk", "get_sales_order", {"order_number": "{{soOpen}}"},
            [eq("s.orderNumber", "{{soOpen}}"), eq("s.status", "RELEASED")]),
    call_ok("order desk: backorders", "orders", "aDesk", "list_backorders", {"size": 5}, [ok("'content' in s", "a page")]),
    call_ok("order desk: fulfillment orders", "orders", "aDesk", "list_fulfillment_orders", {"size": 5}, [ok("'content' in s", "a page")]),
    call_err("order desk: unknown order (the service's 404 reaches the model)", "orders", "aDesk", "get_sales_order",
             {"order_number": "SO-NOPE-" + RUN}, "404"),
    call_err("invalid arguments are refused before the gateway (size 500)", "procurement", "aBuyer", "list_purchase_orders", {"size": 500},
             "size"),
    req("The read is on the record: last call of the buyer", "GET", "/api/v1/tool-calls?agent=scm-agent-acme-buyer&tool=list_purchase_orders&size=1",
        "tViewer", None,
        [st(200), J, "const c = j.content[0];", eq("c.status", "SUCCEEDED"), eq("c.decision", "ALLOW"), eq("c.agentRunId", "{{runUuid}}"),
         eq("c.correlationId", "nm-{{runId}}"), setv("readCall", "c.invocationId")]),
    req("Tool call detail: one attempt, HTTP 200, answer hashed not stored", "GET", "/api/v1/tool-calls/{{readCall}}", "tViewer", None,
        [st(200), J, eq("j.attempts.length", 1), eq("j.attempts[0].outcome", "SUCCESS"), eq("j.attempts[0].httpStatus", 200),
         ok("/^[0-9a-f]{64}$/.test(j.attempts[0].resultHash)", "SHA-256 of the answer"), ok("j.attempts[0].resultBytes > 0", "size kept"),
         eq("j.arguments.size", 5), ok("/^[0-9a-f]{64}$/.test(j.argumentHash)", "SHA-256 of the arguments"), eq("j.authorization.decision", "ALLOW")]),
]

# ----------------------------------------------------------------------------------------------- 3 denials
denials = [
    call_err("agent without a grant", "inventory", "aNoGrant", "list_stock_balances", {"size": 1}, "DENIED [NO_GRANT]"),
    call_err("buyer on an orders tool (not granted)", "orders", "aBuyer", "list_sales_orders", {"size": 1}, "DENIED [NO_GRANT]"),
    call_err("GLOBEX agent on an inventory tool (grants are per tenant)", "inventory", "aGlobex", "list_stock_balances", {"size": 1},
             "DENIED [NO_GRANT]"),
    call_ok("GLOBEX buyer reads GLOBEX purchase orders", "procurement", "aGlobex", "list_purchase_orders", {"size": 5}),
    call_ok("wave planner: orders that wait at DC-CHI", "warehouse", "aWave", "list_waiting_orders", {"facility": "DC-CHI"}, [ok("Object.keys(s).length > 0", "an answer")]),
    call_ok("wave planner: waves", "warehouse", "aWave", "list_waves", {"facility": "DC-CHI", "size": 5}, [ok("Array.isArray(s.content)", "a page of waves")]),
    call_err("wave planner: a wave with an order that does not wait", "warehouse", "aWave", "propose_wave",
             {"facility": "DC-CHI", "orders": ["OB-NOT-THERE"], "rationale": "API test: this order does not exist"}, "Not waiting at DC-CHI"),
    call_err("the wave planner has no business in procurement", "procurement", "aWave", "list_purchase_orders", {"size": 5}, "grant"),
    call_err("unknown tool", "procurement", "aBuyer", "delete_everything", {}, "delete_everything"),
    req("The denial is on the record", "GET", "/api/v1/tool-calls?agent=scm-agent-acme-ungranted&status=DENIED&size=1", "tViewer", None,
        [st(200), J, "const c = j.content[0];", eq("c.reason", "NO_GRANT"), eq("c.decision", "DENY"), setv("deniedCall", "c.invocationId")]),
    req("Denied call detail: no attempt, one exception", "GET", "/api/v1/tool-calls/{{deniedCall}}", "tViewer", None,
        [st(200), J, eq("j.attempts.length", 0), eq("j.exceptions[0].reason", "NO_GRANT"), eq("j.exceptions[0].status", "OPEN")]),
]

# ----------------------------------------------------------------------------------------------- 4 proposals
PLAN_WHY = "API test: the order is short and this is the plan for it."
HOLD = {"order_number": "{{soOpen}}", "reason": "address check " + RUN, "rationale": "Ship-to differs from the customer's last 12 orders",
        "request_key": "hold-" + RUN}
ADJ = {"facility": "DC-CHI", "owner": "{{stOwner}}", "item": "COLA-330-CAN", "location": "{{stLocation}}", "uom": "{{stUom}}",
       "status": "{{stStatus}}", "reason_code": "CYCLE-COUNT", "rationale": "Cycle count found one unit fewer than the system shows"}
ADJ_LOT_PRE = ["const b = JSON.parse(pm.variables.replaceIn(pm.request.body.raw));",   # lot and lpn only when the balance has them: one balance matches
               "if (pm.collectionVariables.get('stLot')) b.params.arguments.lot = pm.collectionVariables.get('stLot');",
               "if (pm.collectionVariables.get('stLpn')) b.params.arguments.lpn = pm.collectionVariables.get('stLpn');",
               "pm.request.body.raw = JSON.stringify(b);"]
PO = {"supplier": "SUP-CANCO", "facility": "DC-CHI", "need_by_date": "2099-01-15",
      "lines": [{"item": "COLA-330-CAN", "quantity": 10, "uom": "CS24"}],
      "rationale": "Projected stock at DC-CHI falls below the reorder point within two weeks", "request_key": "po-" + RUN}
proposals = [
    call_ok("order desk finds which warehouse has an item", "inventory", "aDesk", "find_stock_by_facility", {"item": "COLA-330-CAN", "owner": "ACME-US"},
            [ok("s.facilities.length >= 1 && s.facilities.some(f => f.facilityCode === 'DC-CHI' && f.allocatable > 0)", "DC-CHI has it")]),
    call_err("plan for an order that is CLOSED", "orders", "aDesk", "propose_backorder_plan", {"order_number": "{{soClosed}}", "plan": "RESERVE_AGAIN", "rationale": PLAN_WHY}, "CLOSED"),
    call_err("plan for an order that does not exist", "orders", "aDesk", "propose_backorder_plan", {"order_number": "SO-NOPE", "plan": "RESERVE_AGAIN", "rationale": PLAN_WHY}, "no sales order"),
    call_err("another warehouse without naming it", "orders", "aDesk", "propose_backorder_plan", {"order_number": "SO-NOPE", "plan": "OTHER_WAREHOUSE", "rationale": PLAN_WHY}, "Give facility"),
    call_err("wait until a day in the past", "orders", "aDesk", "propose_backorder_plan", {"order_number": "SO-NOPE", "plan": "WAIT", "expected_on": "2020-01-01", "rationale": PLAN_WHY}, "in the past"),
    call_err("the buyer may not plan orders", "orders", "aBuyer", "propose_backorder_plan", {"order_number": "SO-NOPE", "plan": "RESERVE_AGAIN", "rationale": PLAN_WHY}, "NO_GRANT"),
    call_err("hold on a CLOSED order is refused", "orders", "aDesk", "propose_order_hold",
             dict(HOLD, order_number="{{soClosed}}", request_key="hold-closed-" + RUN), "CLOSED"),
    call_ok("order desk proposes a hold", "orders", "aDesk", "propose_order_hold", HOLD,
            [eq("s.status", "PENDING_APPROVAL"), eq("s.commandType", "order.hold.place"), eq("s.targetService", "order-management-service"),
             ok("s.note.includes('Nothing has changed')", "nothing executed"), ok("/^[0-9a-f]{64}$/.test(s.actionHash)", "action hash"),
             setv("holdId", "s.proposalId"), setv("holdApproval", "s.approvalId")]),
    call_ok("same request_key, same arguments: the same proposal", "orders", "aDesk", "propose_order_hold", HOLD,
            [eq("s.proposalId", "{{holdId}}"), eq("s.replayed", True)]),
    call_err("same request_key, other arguments", "orders", "aDesk", "propose_order_hold", dict(HOLD, reason="something else"),
             "IDEMPOTENCY_KEY_REUSED"),
    call_err("adjustment removing more than is available", "inventory", "aInv", "propose_inventory_adjustment",
             dict(ADJ, quantity_delta="__NUM_stTooMuch__"), "available", pre=ADJ_LOT_PRE),
    call_ok("inventory controller proposes -1", "inventory", "aInv", "propose_inventory_adjustment", dict(ADJ, quantity_delta=-1),
            [eq("s.status", "PENDING_APPROVAL"), eq("s.commandType", "inventory.adjustment.create"), setv("adjId", "s.proposalId")],
            pre=ADJ_LOT_PRE),
    req("The adjustment proposal names the one balance it would change", "GET", "/api/v1/proposals/{{adjId}}", "tViewer", None,
        [st(200), J, ok("Number.isInteger(j.payload.balanceId)", "balanceId"),
         ok("j.payload.intendedCall.body.balanceId === j.payload.balanceId", "the intended call adjusts that balance"), eq("j.payload.intendedCall.body.quantityDelta", -1)]),
    call_err("buyer: need-by date in the past", "procurement", "aBuyer", "propose_purchase_order",
             dict(PO, need_by_date="2001-01-01", request_key="po-past-" + RUN), "past"),
    call_ok("buyer proposes a purchase order", "procurement", "aBuyer", "propose_purchase_order", PO,
            [eq("s.status", "PENDING_APPROVAL"), eq("s.commandType", "purchase-order.create"), setv("poId", "s.proposalId")]),
    call_ok("Nothing changed: stock on hand is the same", "inventory", "aInv", "list_stock_balances",
            {"facility": "DC-CHI", "item": "COLA-330-CAN", "location": "{{stLocation}}", "owner": "{{stOwner}}", "size": 50},
            ["const onHand = s.content.filter(b => (b.lotCode || '') === pm.collectionVariables.get('stLot')).reduce((a, b) => a + Number(b.onHand), 0);",
             ok("onHand === Number(pm.collectionVariables.get('stOnHand'))", "on hand unchanged after the proposal")]),
    req("Proposal detail (viewer)", "GET", "/api/v1/proposals/{{holdId}}", "tViewer", None,
        [st(200), J, eq("j.status", "PENDING_APPROVAL"), eq("j.agentClientId", "scm-agent-acme-order-desk"), eq("j.approvalId", "{{holdApproval}}"),
         eq("j.payload.orderNumber", "{{soOpen}}"), eq("j.payload.orderStatusSeen", "RELEASED"),
         eq("j.payload.intendedCall.method", "POST"), ok("j.rationale.includes('Ship-to')", "the agent's rationale is kept")]),
    req("Pending proposals of this run", "GET", "/api/v1/proposals?status=PENDING_APPROVAL&size=100", "tViewer", None,
        [st(200), J, "const ids = j.content.map(p => p.proposalId);",
         ok('["{{holdId}}", "{{adjId}}", "{{poId}}"].every(i => ids.includes(i))', "all three proposals are waiting")]),
    neg("viewer cannot withdraw", "POST", "/api/v1/proposals/{{holdId}}/withdraw", "tViewer", 403, "FORBIDDEN", {"reason": "no"}),
    neg("withdraw needs a reason", "POST", "/api/v1/proposals/{{holdId}}/withdraw", "tOp", 400, "VALIDATION_FAILED", {}),
    req("operator withdraws the hold proposal", "POST", "/api/v1/proposals/{{holdId}}/withdraw", "tOp",
        {"reason": "duplicate of a manual hold " + RUN},
        [st(200), J, eq("j.status", "WITHDRAWN"), eq("j.decidedBy", "scm-test-mcp-acme-operator")]),
    neg("withdraw twice", "POST", "/api/v1/proposals/{{holdId}}/withdraw", "tOp", 409, "PROPOSAL_ALREADY_DECIDED", {"reason": "again"}),
    req("clean up: withdraw the adjustment proposal", "POST", "/api/v1/proposals/{{adjId}}/withdraw", "tOp",
        {"reason": "mcp-gateway API test clean-up " + RUN}, [st(200), J, eq("j.status", "WITHDRAWN")]),
    req("clean up: withdraw the purchase order proposal", "POST", "/api/v1/proposals/{{poId}}/withdraw", "tOp",
        {"reason": "mcp-gateway API test clean-up " + RUN}, [st(200), J, eq("j.status", "WITHDRAWN")]),
    neg("unknown proposal", "GET", "/api/v1/proposals/00000000-0000-0000-0000-000000000001", "tViewer", 404, "PROPOSAL_NOT_FOUND"),
]

# ----------------------------------------------------------------------------------------------- 5 governance
LS = "/api/v1/servers/orders/tools/list_backorders"
TX = "/api/v1/servers/inventory/tools/list_inventory_transactions"
governance = [
    req("Who am I: governor", "GET", "/api/v1/me", "tGov", None,
        [st(200), J, eq("j.tenantId", ACME), eq("j.canGovern", True), eq("j.canWithdraw", True), eq("j.platformStaff", False)]),
    req("Who am I: viewer", "GET", "/api/v1/me", "tViewer", None, [st(200), J, eq("j.canGovern", False), eq("j.canWithdraw", False)]),
    neg("order manager has no gateway role", "GET", "/api/v1/servers", "tOrders", 403, "FORBIDDEN"),
    neg("no token", "GET", "/api/v1/servers", None, 401, "UNAUTHENTICATED"),
    req("Servers of ACME", "GET", "/api/v1/servers", "tViewer", None,
        [st(200), J, eq("j.map(s => s.serverCode)", ["inventory", "orders", "procurement", "warehouse"]),
         ok("j.every(s => s.toolsActive === ({inventory: 11, orders: 6, procurement: 5, warehouse: 4})[s.serverCode] && s.endpoint.uri.endsWith('/mcp/' + s.serverCode))", "11/6/5/4 tools on, endpoint per server"),
         ok("j.every(s => s.endpoint.audience === 'scm-mcp-gateway')", "agents call every endpoint with audience scm-mcp-gateway"),
         eq("j.find(s => s.serverCode === 'orders').endpoint.credentialRef", "keycloak-token-exchange:scm-order-management-service"),
         ok("j.every(s => s.endpoint.transport === 'STREAMABLE_HTTP')", "Streamable HTTP")]),
    req("Server detail: inventory", "GET", "/api/v1/servers/inventory", "tViewer", None,
        [st(200), J, eq("j.toolList.length", 11), ok("j.versions.length >= 1 && /^[0-9a-f]{64}$/.test(j.versions[0].manifestHash)", "versioned manifest")]),
    neg("unknown server", "GET", "/api/v1/servers/payroll", "tViewer", 404, "SERVER_NOT_FOUND"),
    req("Tool detail: propose_purchase_order", "GET", "/api/v1/servers/procurement/tools/propose_purchase_order", "tViewer", None,
        [st(200), J, eq("j.effect", "PROPOSAL"), eq("j.policy.approvalRequired", True), eq("j.idempotent", False),
         ok("j.inputSchema.properties.lines.type === 'array'", "input schema kept"),
         ok("j.permissions.some(p => p.resource === 'purchase-order' && p.action === 'create')", "needs purchase-order:create")]),
    req("Tool detail before the policy change", "GET", TX, "tViewer", None,
        [st(200), J, setv("txPolicyVersion", "j.policy.rowVersion"), setv("txMaxBytes", "j.policy.maxResultBytes"),
         setv("txTimeout", "j.policy.timeoutSeconds")]),
    neg("viewer cannot change a policy", "PUT", TX + "/policy", "tViewer", 403, "FORBIDDEN", {"timeoutSeconds": 10, "maxResultBytes": 1024}),
    req("NEG policy validation", "PUT", TX + "/policy", "tGov", {"timeoutSeconds": 0, "maxResultBytes": 5, "approvalRequired": False},
        [st(400), err("VALIDATION_FAILED"), J, eq("j.violations.map(v => v.field).sort()", ["approvalRequired", "maxResultBytes", "timeoutSeconds"])]),
    neg("stale policy version", "PUT", TX + "/policy", "tGov", 409, "STALE_VERSION",
        {"timeoutSeconds": 10, "maxResultBytes": 1024, "rowVersion": 99999}),
    req("governor caps list_inventory_transactions at 1 KB", "PUT", TX + "/policy", "tGov",
        {"timeoutSeconds": 10, "maxResultBytes": 1024, "rowVersion": "__NUM_txPolicyVersion__"},
        [st(200), J, eq("j.policy.maxResultBytes", 1024)]),
    call_err("answer over 1 KB is withheld", "inventory", "aInv", "list_inventory_transactions", {"size": 25}, "RESULT_TOO_LARGE"),
    req("governor restores the policy", "PUT", TX + "/policy", "tGov", {"timeoutSeconds": "__NUM_txTimeout__", "maxResultBytes": "__NUM_txMaxBytes__"},
        [st(200), J, 'pm.test("restored", () => pm.expect(j.policy.maxResultBytes).to.eql(Number(pm.collectionVariables.get("txMaxBytes"))));']),
    neg("switching off needs a reason", "POST", LS + "/disable", "tGov", 400, "VALIDATION_FAILED", {}),
    req("governor switches list_backorders off", "POST", LS + "/disable", "tGov", {"reason": "wrong answers under investigation " + RUN},
        [st(200), J, eq("j.enabled", False), eq("j.status", "INACTIVE")]),
    call_err("switched-off tool is denied whatever the grants", "orders", "aDesk", "list_backorders", {"size": 1}, "DENIED [TOOL_DISABLED]"),
    neg("switch off twice", "POST", LS + "/disable", "tGov", 409, "TOOL_ALREADY_DISABLED", {"reason": "again"}),
    req("tenant-admin switches it back on", "POST", LS + "/enable", "tAdmin", {}, [st(200), J, eq("j.enabled", True)]),
    call_ok("on again: the order desk reads backorders", "orders", "aDesk", "list_backorders", {"size": 1}),
    neg("grant: bad agent id", "POST", "/api/v1/grants", "tGov", 400, "VALIDATION_FAILED",
        {"agentClientId": "bob", "server": "inventory", "tool": "list_stock_balances"}),
    neg("grant: unknown tool", "POST", "/api/v1/grants", "tGov", 404, "TOOL_NOT_FOUND",
        {"agentClientId": "scm-agent-acme-ungranted", "server": "inventory", "tool": "nope"}),
    neg("viewer cannot grant", "POST", "/api/v1/grants", "tViewer", 403, "FORBIDDEN",
        {"agentClientId": "scm-agent-acme-ungranted", "server": "inventory", "tool": "list_stock_balances"}),
    req("governor grants list_stock_balances to the ungranted agent", "POST", "/api/v1/grants", "tGov",
        {"agentClientId": "scm-agent-acme-ungranted", "server": "inventory", "tool": "list_stock_balances", "validUntil": "2099-12-31T00:00:00Z"},
        [st(201), J, eq("j.status", "ACTIVE"), eq("j.createdBy", "scm-test-mcp-acme-governor"), setv("grantId", "j.id"),
         ok("pm.response.headers.get('Location').endsWith('/api/v1/grants/' + j.id)", "Location header")]),
    neg("the same grant twice", "POST", "/api/v1/grants", "tGov", 409, "GRANT_EXISTS",
        {"agentClientId": "scm-agent-acme-ungranted", "server": "inventory", "tool": "list_stock_balances"}),
    call_ok("granted: the agent reads stock now", "inventory", "aNoGrant", "list_stock_balances", {"size": 1}),
    req("Grants of the agent", "GET", "/api/v1/grants?agent=scm-agent-acme-ungranted", "tViewer", None,
        [st(200), J, eq("j.totalElements", 1), eq("j.content[0].tool", "list_stock_balances")]),
    req("governor revokes it", "POST", "/api/v1/grants/{{grantId}}/revoke", "tGov", {"reason": "test over " + RUN},
        [st(200), J, eq("j.status", "REVOKED")]),
    neg("revoke twice", "POST", "/api/v1/grants/{{grantId}}/revoke", "tGov", 409, "GRANT_ALREADY_REVOKED", {}),
    call_err("revoked: denied again", "inventory", "aNoGrant", "list_stock_balances", {"size": 1}, "DENIED [NO_GRANT]"),
    req("Revoked grants are kept", "GET", "/api/v1/grants?agent=scm-agent-acme-ungranted&status=REVOKED&size=100", "tViewer", None,
        [st(200), J, ok("j.content.some(g => g.id === Number(pm.collectionVariables.get('grantId')))", "this run's grant, revoked")]),
    req("Agents of ACME", "GET", "/api/v1/agents", "tViewer", None,
        [st(200), J, "const a = j.find(x => x.agentClientId === 'scm-agent-acme-buyer');", ok("a.activeGrants >= 6 && a.calls > 0", "buyer has grants and calls")]),
    req("Metrics (24 h)", "GET", "/api/v1/metrics?hours=24", "tViewer", None,
        [st(200), J, "const m = j.find(x => x.server === 'procurement' && x.tool === 'list_purchase_orders');", ok("m.calls >= 1", "calls counted")]),
    neg("metrics window out of range", "GET", "/api/v1/metrics?hours=0", "tViewer", 400, "INVALID_PARAMETER"),
    neg("bad page size", "GET", "/api/v1/tool-calls?size=1000", "tViewer", 400, "INVALID_PARAMETER"),
    neg("bad status filter", "GET", "/api/v1/proposals?status=MAYBE", "tViewer", 400, "INVALID_PARAMETER"),
]

# ----------------------------------------------------------------------------------------------- 6 tenancy
tenancy = [
    neg("platform support must name the tenant", "GET", "/api/v1/servers", "tPSupport", 400, "TENANT_REQUIRED"),
    req("platform support reads ACME", "GET", "/api/v1/servers", "tPSupport", None, [st(200), J, eq("j.length", 4)], tenant=ACME),
    neg("platform support does not grant", "POST", "/api/v1/grants", "tPSupport", 403, "FORBIDDEN",
        {"agentClientId": "scm-agent-acme-ungranted", "server": "inventory", "tool": "list_stock_balances"}, tenant=ACME),
    req("Tenants (platform support)", "GET", "/api/v1/tenants", "tPSupport", None,
        [st(200), J, "const codes = j.map(t => t.tenantCode);", ok("codes.includes('ACME') && codes.includes('GLOBEX')", "ACME and GLOBEX")]),
    neg("tenants list is for platform staff", "GET", "/api/v1/tenants", "tGov", 403, "FORBIDDEN"),
    neg("ACME token naming GLOBEX", "GET", "/api/v1/servers", "tViewer", 403, "TENANT_MISMATCH", tenant=GLOBEX),
    neg("GLOBEX governor cannot see an ACME proposal", "GET", "/api/v1/proposals/{{adjId}}", "tGlobexGov", 404, "PROPOSAL_NOT_FOUND"),
    req("GLOBEX tool calls hold no ACME agent", "GET", "/api/v1/tool-calls?size=100", "tGlobexGov", None,
        [st(200), J, ok("j.content.every(c => !c.agentClientId.startsWith('scm-agent-acme'))", "only GLOBEX agents")]),
    req("platform admin reads GLOBEX grants", "GET", "/api/v1/grants", "tPAdmin", None,
        [st(200), J, ok("j.content.every(g => g.agentClientId === 'scm-agent-globex-buyer')", "GLOBEX's own agent only")], tenant=GLOBEX),
]

# ----------------------------------------------------------------------------------------------- 7 audit
WANT_AI = ["ToolCallSucceeded", "ToolCallDenied", "ToolCallFailed", "ProposalCreated", "ProposalWithdrawn"]
WANT_ADMIN = ["ToolGrantCreated", "ToolGrantRevoked"]
WANT_CONF = ["ToolDisabled", "ToolEnabled", "ToolPolicyChanged"]


def audit_poll(name, category, wanted, extra=()):
    return req(name, "GET", f"/api/v1/audit-events?sourceService=mcp-gateway&category={category}&size=200", "tAuditReader", None,
               [st(200), "const items = pm.response.json().content || [];", "const types = items.map(i => i.eventType);",
                "const wanted = " + json.dumps(wanted) + ";", "const missing = wanted.filter(w => !types.includes(w));",
                "const polls = Number(pm.collectionVariables.get('auditPolls') || 0);",
                "if (missing.length && polls < 20) { pm.collectionVariables.set('auditPolls', polls + 1); const until = Date.now() + 1000; while (Date.now() < until) {} pm.execution.setNextRequest(pm.info.requestName); return; }",
                "pm.collectionVariables.set('auditPolls', 0);",
                "pm.test('in the audit trail: ' + wanted.join(', '), () => pm.expect(missing, 'missing').to.eql([]));"] + list(extra),
               base="{{auditUrl}}")


audit = [
    audit_poll("AI events of the gateway reached audit-service", "AI", WANT_AI,
               ["const mine = items.find(i => i.eventType === 'ProposalCreated' && i.actorClientId === 'scm-agent-acme-buyer');",
                ok("!!mine && mine.actorType === 'AI_AGENT'", "the proposal names the agent as an AI_AGENT actor"),
                setv("auditEventId", "mine && mine.eventId")]),
    req("An AI event carries the agent and its run", "GET", "/api/v1/audit-events/{{auditEventId}}", "tAuditReader", None,
        [st(200), J, "const ai = j.ai || (j.event && j.event.ai) || {};", eq("ai.agentId", "scm-agent-acme-buyer"),
         ok("!!ai.executionId", "execution (agent run) id"), eq("ai.approvalRequired", True)], base="{{auditUrl}}"),
    audit_poll("Grant changes are ADMINISTRATION events", "ADMINISTRATION", WANT_ADMIN),
    audit_poll("Tool switches and policies are CONFIGURATION events", "CONFIGURATION", WANT_CONF),
]

folders = [("0 Tokens", tokens), ("1 MCP protocol & identity", protocol), ("2 Reads through token exchange", reads), ("3 Denials", denials),
           ("4 Proposals (nothing executes)", proposals), ("5 Governance (REST)", governance), ("6 Tenancy", tenancy),
           ("7 Audit evidence", audit)]

coll = {"info": {"name": "mcp-gateway",
                 "description": "Rollingstone SCM MCP gateway: the MCP protocol with agent identities (401 with resource metadata, 403 "
                                "for non-agents, initialize, tools/list); reads of inventory, sales orders and purchase orders through "
                                "Keycloak token exchange; denials (no grant, other tenant, tool off); proposals that execute nothing "
                                "(idempotent request keys, grounding checks, withdraw); grants, policies and switching tools off over "
                                "REST; tenant isolation; audit evidence. Run with tools/api-testing/run-mcp-gateway.sh (secrets from "
                                "infrastructure/.env).",
                 "schema": "https://schema.getpostman.com/json/collection/v2.1.0/collection.json"},
        "item": [{"name": n, "item": items} for n, items in folders],
        "variable": [{"key": "runId", "value": ""}, {"key": "runUuid", "value": ""}]}

env = {"name": "mcp-gateway local", "values": [
    {"key": "baseUrl", "value": "http://localhost:7117", "enabled": True},
    {"key": "auditUrl", "value": "http://localhost:7102", "enabled": True},
    {"key": "tokenUrl", "value": "http://localhost:8080/realms/rollingstone-scm/protocol/openid-connect/token", "enabled": True}]
    + [{"key": t[3], "value": "", "type": "secret", "enabled": True} for t in TOKENS]
    + [{"key": "auditSecurityAdminSecret", "value": "", "type": "secret", "enabled": True}]}

names = [r["name"] for _, items in folders for r in items]
dupes = sorted({n for n in names if names.count(n) > 1})
if dupes:
    sys.exit("duplicate request names: " + ", ".join(dupes))

os.makedirs(OUT, exist_ok=True)
with open(os.path.join(OUT, "mcp-gateway.postman_collection.json"), "w") as f:
    json.dump(coll, f, indent=1)
    f.write("\n")
with open(os.path.join(OUT, "local.postman_environment.json"), "w") as f:
    json.dump(env, f, indent=2)
    f.write("\n")
print(sum(len(i) for _, i in folders), "requests in", len(folders), "folders")
