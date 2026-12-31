#!/usr/bin/env python3
"""Generates postman/approval-inbox/ (the collection and the local environment) from this file.

Edit the requests here, not in the JSON: the JSON is overwritten.

    python3 tools/api-testing/builders/build-approval-inbox-collection.py
    cd tools/api-testing && ./run-approval-inbox.sh

The run goes the whole way, with real services:
  1. scripted AI agents (scm-agent-acme-*) propose through mcp-gateway's MCP endpoints: purchase orders, order holds, an
     inventory adjustment;
  2. the proposals reach the inbox over Kafka (scm.mcp-gateway.events.v1): the run polls until each request is there;
  3. API test people (scm-test-hitl-*) approve and reject; the approval that completes a request is carried out in
     purchase-order-, order-management- or inventory-service as that person (token exchange);
  4. the run checks the result in the domain service and in the gateway (its proposal follows the inbox's outcome over
     scm.approval-inbox.events.v1), then cleans up with the domain services' own test identities: the created purchase
     orders are cancelled, the hold is released and the adjustment request is rejected (stock never changes).
It also checks the refusals (roles, stages, one decision per person, the action hash, tenants, platform staff), policy
versions, and that audit-service received the inbox's AI and CONFIGURATION events. Python standard library only.
"""
import json, os, re, sys

ROOT = sys.argv[1] if len(sys.argv) > 1 else os.path.abspath(os.path.join(os.path.dirname(__file__), "..", "..", ".."))
OUT = os.path.join(ROOT, "postman", "approval-inbox")
ACME = "7c9e6679-7425-40de-944b-e07fc1f90ae7"
GLOBEX = "3f2b8e1a-5d4c-4b9a-8e7f-1a2b3c4d5e6f"
INBOX = "scm-approval-inbox"


def body_of(b):
    if b is None:
        return None
    raw = b if isinstance(b, str) else json.dumps(b, indent=2)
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


def poll(name, method, path, token, until, tests=(), base="{{baseUrl}}", tenant=None, tries=40):
    """Repeat (1 s apart, at most `tries` times) until the JS condition `until` holds on j (the JSON answer), then test."""
    return req(name, method, path, token, None,
               ["let j = {}; try { j = pm.response.json(); } catch (e) {}",
                "const polls = Number(pm.collectionVariables.get('polls') || 0);",
                f"if (!({until}) && polls < {tries}) {{ pm.collectionVariables.set('polls', polls + 1); const t = Date.now() + 1000; "
                "while (Date.now() < t) {} pm.execution.setNextRequest(pm.info.requestName); return; }",
                "pm.collectionVariables.set('polls', 0);",
                f"pm.test({json.dumps('reached: ' + until)}, () => pm.expect({until}).to.be.true);"] + list(tests), base=base, tenant=tenant)


# ----------------------------------------------------------------------------------------------- MCP (proposals at the gateway)
MCP_HEADERS = {"Accept": "application/json, text/event-stream", "X-Agent-Run-Id": "{{runUuid}}", "X-Correlation-Id": "nm-inbox-{{runId}}"}
_ids = [0]
R = "const r = pm.response.json().result;"


def call(name, server, token, tool, args, tests=()):
    _ids[0] += 1
    return req(name, "POST", "/mcp/" + server, token, {"jsonrpc": "2.0", "id": _ids[0], "method": "tools/call", "params": {"name": tool, "arguments": args}},
               [st(200), R, 'pm.test("tool answered (isError false)", () => pm.expect(r.isError, (r.content||[]).map(c => c.text).join(" ")).to.eql(false));',
                "const s = r.structuredContent || {};"] + list(tests), base="{{gwUrl}}", headers=MCP_HEADERS)


def propose(name, server, token, tool, args, key):
    """An agent's proposal; keeps proposalId as <key>P and the gateway's action hash as <key>Hash."""
    return call(name, server, token, tool, args,
                [eq("s.status", "PENDING_APPROVAL"), setv(key + "P", "s.proposalId"), setv(key + "Hash", "s.actionHash")])


def arrives(name, key, policy, stages):
    """Poll the inbox until the proposal is a request; keeps its approvalId as <key>A."""
    return poll(name, "GET", "/api/v1/proposals/{{" + key + "P}}", "hViewer", "pm.response.code === 200 && j.status === 'PENDING'",
                [eq("j.policy.code", policy), eq("j.currentStage.of", stages), eq("j.currentStage.sequenceNo", 1),
                 eq("j.actionHash", "{{" + key + "Hash}}", "the inbox's hash is the gateway's"),
                 ok("j.payload.intendedCall.method === 'POST'", "the intended call is kept"), ok("j.summary.length > 10", "summary"), setv(key + "A", "j.approvalId")])


def decide(name, key, token, decision="approve", justification=None, tests=(), hash_var=None):
    b = {"actionHash": "{{" + (hash_var or key + "Hash") + "}}"}
    if justification:
        b["justification"] = justification
    return req(name, "POST", "/api/v1/requests/{{" + key + "A}}/" + decision, token, b, [st(200), J] + list(tests))


def gw_status(name, key, status):
    return poll(name, "GET", "/api/v1/proposals/{{" + key + "P}}", "gViewer", f"pm.response.code === 200 && j.status === '{status}'",
                base="{{gwUrl}}")


# ----------------------------------------------------------------------------------------------- tokens
TOKENS = [  # (label, var, client id, secret var, role, tenant, audience)
    ("ACME buyer", "hBuyer", "scm-test-hitl-acme-buyer", "hitlAcmeBuyerSecret", "procurement-buyer", ACME, INBOX),
    ("ACME second buyer", "hBuyer2", "scm-test-hitl-acme-buyer2", "hitlAcmeBuyer2Secret", "procurement-buyer", ACME, INBOX),
    ("ACME procurement manager", "hProc", "scm-test-hitl-acme-procurement", "hitlAcmeProcurementSecret", "procurement-manager", ACME, INBOX),
    ("ACME inventory controller", "hCtrl", "scm-test-hitl-acme-controller", "hitlAcmeControllerSecret", "inventory-controller", ACME, INBOX),
    ("ACME warehouse manager", "hMgr", "scm-test-hitl-acme-manager", "hitlAcmeManagerSecret", "warehouse-manager", ACME, INBOX),
    ("ACME order manager", "hOrders", "scm-test-hitl-acme-orders", "hitlAcmeOrdersSecret", "order-manager", ACME, INBOX),
    ("ACME AI governance admin", "hGov", "scm-test-hitl-acme-governor", "hitlAcmeGovernorSecret", "ai-governance-admin", ACME, INBOX),
    ("ACME viewer", "hViewer", "scm-test-hitl-acme-viewer", "hitlAcmeViewerSecret", "tenant-viewer", ACME, INBOX),
    ("ACME warehouse associate (no inbox role)", "hAssoc", "scm-test-hitl-acme-warehouse-associate", "hitlAcmeAssociateSecret",
     "warehouse-associate", ACME, INBOX),
    ("GLOBEX buyer", "hGlobex", "scm-test-hitl-globex-buyer", "hitlGlobexBuyerSecret", "procurement-buyer", GLOBEX, INBOX),
    ("platform support", "hPSupport", "scm-test-hitl-platform-support", "hitlPlatformSupportSecret", "platform-support", None, INBOX),
    ("platform admin", "hPAdmin", "scm-test-hitl-platform-admin", "hitlPlatformAdminSecret", "platform-admin", None, INBOX),
    ("agent ACME buyer (gateway)", "aBuyer", "scm-agent-acme-buyer", "agentBuyerSecret", "ai-agent", ACME, "scm-mcp-gateway"),
    ("agent ACME order desk (gateway)", "aDesk", "scm-agent-acme-order-desk", "agentDeskSecret", "ai-agent", ACME, "scm-mcp-gateway"),
    ("agent ACME inventory controller (gateway)", "aInv", "scm-agent-acme-inventory-controller", "agentInvSecret", "ai-agent", ACME, "scm-mcp-gateway"),
    ("gateway viewer", "gViewer", "scm-test-mcp-acme-viewer", "gwViewerSecret", "tenant-viewer", ACME, "scm-mcp-gateway"),
    ("gateway AI agent operator", "gOp", "scm-test-mcp-acme-operator", "gwOperatorSecret", "ai-agent-operator", ACME, "scm-mcp-gateway"),
    ("purchase-order cleanup (procurement manager)", "cPo", "scm-test-po-acme-manager", "poManagerSecret", "procurement-manager", ACME,
     "scm-purchase-order-service"),
    ("order-management cleanup (order manager)", "cOm", "scm-test-om-acme-orders", "omOrdersSecret", "order-manager", ACME,
     "scm-order-management-service"),
    ("inventory cleanup (warehouse manager)", "cInv", "scm-test-inventory-acme-manager", "invManagerSecret", "warehouse-manager", ACME,
     "scm-inventory-service"),
    ("audit reader (security-admin)", "tAudit", "scm-test-security-admin", "auditSecurityAdminSecret", None, None, None),
]

RUN_PRE = [
    "const run = Date.now().toString(36).toUpperCase();",
    'pm.collectionVariables.set("runId", run);',
    'pm.collectionVariables.set("runUuid", pm.variables.replaceIn("{{$guid}}"));',
]


def token(label, var, cid, secret, role, tenant, audience, first=False):
    tests = [st(200), "const t = pm.response.json().access_token;", setv(var, "t")]
    if audience:
        tests += ["const claims = JSON.parse(Buffer.from(t.split('.')[1], 'base64').toString());",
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
                                       "tools/api-testing/run-approval-inbox.sh."},
            "event": ([{"listen": "prerequest", "script": {"type": "text/javascript", "exec": RUN_PRE}}] if first else [])
                     + [{"listen": "test", "script": {"type": "text/javascript", "exec": tests}}]}


tokens = [token(*t, first=(i == 0)) for i, t in enumerate(TOKENS)]
RUN = "{{runId}}"

# ----------------------------------------------------------------------------------------------- 1 access
access = [
    neg("no token", "GET", "/api/v1/requests", None, 401, "UNAUTHENTICATED"),
    req("NEG garbage token: 401", "GET", "/api/v1/requests", None, None, [st(401), err("INVALID_TOKEN")],
        headers={"Authorization": "Bearer not-a-jwt"}),
    neg("warehouse associate has no inbox role", "GET", "/api/v1/requests", "hAssoc", 403, "FORBIDDEN"),
    neg("platform support must name the tenant", "GET", "/api/v1/requests", "hPSupport", 400, "TENANT_REQUIRED"),
    neg("ACME token naming GLOBEX", "GET", "/api/v1/requests", "hViewer", 403, "TENANT_MISMATCH", tenant=GLOBEX),
    neg("bad status filter", "GET", "/api/v1/requests?status=MAYBE", "hViewer", 400, "INVALID_PARAMETER"),
    neg("bad page size", "GET", "/api/v1/requests?size=1000", "hViewer", 400, "INVALID_PARAMETER"),
    neg("unknown request", "GET", "/api/v1/requests/00000000-0000-0000-0000-000000000001", "hViewer", 404, "REQUEST_NOT_FOUND"),
    req("me: the buyer decides stage 1 of both purchase order policies", "GET", "/api/v1/me", "hBuyer", None,
        [st(200), J, eq("j.tenantCode", "ACME"), ok("j.canDecide.includes('PO-STANDARD/1') && j.canDecide.includes('PO-LARGE/1')", "PO stages"),
         ok("!j.canDecide.some(c => c.startsWith('HOLD'))", "no order holds"), eq("j.canChangePolicies", False)]),
    req("me: platform support", "GET", "/api/v1/me", "hPSupport", None, [st(200), J, eq("j.platformStaff", True), eq("j.tenantId", None)]),
    req("Policies of ACME (viewer)", "GET", "/api/v1/policies", "hViewer", None,
        [st(200), J, "const codes = j.map(p => p.code);",
         ok("['PO-STANDARD','PO-LARGE','ADJ-STANDARD','ADJ-LARGE','VAR-STANDARD','VAR-LARGE','COUNT-STANDARD','HOLD-STANDARD','BACKORDER-STANDARD','WAVE-STANDARD'].every(c => codes.includes(c))", "the ten default policies"),
         "const large = j.find(p => p.code === 'PO-LARGE');",
         eq("large.stages.length", 2), eq("large.stages[1].roles", ["procurement-manager"]), eq("large.minMagnitude", 1000)]),
]

# ----------------------------------------------------------------------------------------------- 2 live data, read by the agents
data = [
    call("order desk: RELEASED orders", "orders", "aDesk", "list_sales_orders", {"status": "RELEASED", "size": 20},
         [ok("s.content.length > 0", "an open (RELEASED) order exists"), setv("soOpen", "s.content[0].orderNumber")]),
    call("order desk: the order has no active FRAUD or CUSTOMER hold", "orders", "aDesk", "get_sales_order", {"order_number": "{{soOpen}}"},
         ["const active = (s.holds || []).filter(h => h.status === 'ACTIVE').map(h => h.holdType);",
          ok("!active.includes('FRAUD') && !active.includes('CUSTOMER')", "free for FRAUD and CUSTOMER holds")]),
    call("inventory controller: a balance with stock", "inventory", "aInv", "list_stock_balances", {"facility": "DC-CHI", "item": "COLA-330-CAN", "size": 50},
         ["const b = s.content.find(b => Number(b.available) >= 2);", ok("!!b", "a balance with at least 2 available"),
          setv("stOwner", "b.ownerCode"), setv("stLocation", "b.locationCode"), setv("stLot", "b.lotCode || ''"), setv("stUom", "b.uom"),
          setv("stStatus", "b.statusCode"), setv("stLpn", "b.lpn || ''"), setv("stOnHand", "Number(b.onHand)")]),
]

PO = {"supplier": "SUP-CANCO", "facility": "DC-CHI", "need_by_date": "2099-02-15", "lines": [{"item": "COLA-330-CAN", "quantity": 120, "uom": "CS24"}],
      "rationale": "Projected stock at DC-CHI falls below the reorder point within two weeks"}


def po(qty, key, price=None):
    line = {"item": "COLA-330-CAN", "quantity": qty, "uom": "CS24"} | ({"unit_price": price} if price else {})
    return dict(PO, lines=[line], request_key=f"inbox-{key}-{RUN}")


# ----------------------------------------------------------------------------------------------- 3 a purchase order, approved by a buyer
small = [
    propose("agent proposes 10 at its own price (below the contract minimum of 100)", "procurement", "aBuyer", "propose_purchase_order",
            po(10, "small", 9.75), "small"),
    arrives("The proposal arrives in the inbox (Kafka): PO-STANDARD, one stage", "small", "PO-STANDARD", 1),
    req("It is in the buyer's inbox", "GET", "/api/v1/requests?mine=true&size=100", "hBuyer", None,
        [st(200), J, ok("j.content.some(x => x.approvalId === pm.collectionVariables.get('smallA'))", "listed for the buyer")]),
    req("It is not in the order manager's inbox", "GET", "/api/v1/requests?mine=true&size=100", "hOrders", None,
        [st(200), J, ok("!j.content.some(x => x.approvalId === pm.collectionVariables.get('smallA'))", "not listed")]),
    neg("viewer cannot approve", "POST", "/api/v1/requests/{{smallA}}/approve", "hViewer", 403, "NOT_AN_APPROVER", {"actionHash": "{{smallHash}}"}),
    neg("order manager cannot approve a purchase order", "POST", "/api/v1/requests/{{smallA}}/approve", "hOrders", 403, "NOT_AN_APPROVER",
        {"actionHash": "{{smallHash}}"}),
    neg("platform admin reads but does not decide", "POST", "/api/v1/requests/{{smallA}}/approve", "hPAdmin", 403, "FORBIDDEN",
        {"actionHash": "{{smallHash}}"}, tenant=ACME),
    neg("GLOBEX buyer does not see it", "POST", "/api/v1/requests/{{smallA}}/approve", "hGlobex", 404, "REQUEST_NOT_FOUND",
        {"actionHash": "{{smallHash}}"}),
    neg("approval on another action hash", "POST", "/api/v1/requests/{{smallA}}/approve", "hBuyer", 409, "ACTION_CHANGED",
        {"actionHash": "0" * 64}),
    neg("rejection without a justification", "POST", "/api/v1/requests/{{smallA}}/reject", "hBuyer", 400, "VALIDATION_FAILED",
        {"actionHash": "{{smallHash}}", "justification": "no"}),
    req("NEG approve needs JSON: 415", "POST", "/api/v1/requests/{{smallA}}/approve", "hBuyer", None, [st(415), err("UNSUPPORTED_MEDIA_TYPE")]),
    decide("buyer approves: the purchase order is created as the buyer", "small", "hBuyer", justification="Matches the reorder plan " + RUN,
           tests=[eq("j.status", "EXECUTED"), ok("j.outcome.resultRef.startsWith('purchase order ')", "result names the purchase order"),
                  ok("!!j.result.poNumber", "PO number"), eq("j.result.status", "DRAFT"), eq("j.executedBy", "scm-test-hitl-acme-buyer"),
                  ok("!!j.grant.consumedAt", "the grant is used"), ok("j.grant.idempotencyKey.startsWith('approval-')", "idempotency key"),
                  eq("j.stages[0].decisions[0].by", "scm-test-hitl-acme-buyer"), eq("j.stages[0].decisions[0].actionHash", "{{smallHash}}"),
                  ok("j.links.result.endsWith('/ui/orders/' + j.result.poNumber)", "link to the purchase order"), setv("poSmall", "j.result.poNumber")]),
    neg("approve twice", "POST", "/api/v1/requests/{{smallA}}/approve", "hBuyer", 409, "REQUEST_NOT_PENDING", {"actionHash": "{{smallHash}}"}),
    neg("nothing to retry", "POST", "/api/v1/requests/{{smallA}}/retry", "hBuyer", 409, "NOT_RETRYABLE", {}),
    req("purchase-order-service: a DRAFT whose buyer is the approver", "GET", "/api/v1/purchase-orders/{{poSmall}}", "cPo", None,
        [st(200), J, eq("j.status", "DRAFT"), ok("JSON.stringify(j).includes('scm-test-hitl-acme-buyer')", "the approver is on record (buyer)"),
         ok("j.lines.length === 1 && Number(j.lines[0].orderedQty) === 10 && Number(j.lines[0].unitPrice) === 9.75", "the proposed line at the agent's price")], base="{{poUrl}}"),
    gw_status("The gateway's proposal becomes EXECUTED", "small", "EXECUTED"),
    req("cleanup: cancel the DRAFT purchase order", "POST", "/api/v1/purchase-orders/{{poSmall}}/cancel", "cPo",
        {"comment": "approval-inbox API test cleanup " + RUN}, [st(200), J, eq("j.status", "CANCELLED")], base="{{poUrl}}"),
]

# ----------------------------------------------------------------------------------------------- 4 large purchase orders: two stages
large = [
    propose("agent proposes 1500 (large)", "procurement", "aBuyer", "propose_purchase_order", po(1500, "large1"), "big1"),
    arrives("Large order arrives: PO-LARGE, two stages", "big1", "PO-LARGE", 2),
    decide("procurement manager approves stage 1", "big1", "hProc", tests=[eq("j.status", "PENDING"), eq("j.currentStage.sequenceNo", 2),
                                                                         eq("j.stages[0].status", "APPROVED"), eq("j.stages[1].status", "OPEN")]),
    neg("the same person cannot decide stage 2", "POST", "/api/v1/requests/{{big1A}}/approve", "hProc", 409, "ALREADY_DECIDED",
        {"actionHash": "{{big1Hash}}"}),
    neg("a buyer cannot decide stage 2", "POST", "/api/v1/requests/{{big1A}}/approve", "hBuyer", 403, "NOT_AN_APPROVER", {"actionHash": "{{big1Hash}}"}),
    req("operator withdraws the proposal at the gateway", "POST", "/api/v1/proposals/{{big1P}}/withdraw", "gOp",
        {"reason": "approval-inbox API test: withdrawn half way " + RUN}, [st(200), J, eq("j.status", "WITHDRAWN")], base="{{gwUrl}}"),
    poll("The inbox cancels the request (Kafka)", "GET", "/api/v1/requests/{{big1A}}", "hViewer", "j.status === 'CANCELLED'",
         [ok("j.history.some(h => h.status === 'CANCELLED')", "in the history"), eq("j.grant", None)]),
    propose("agent proposes 1200 (large)", "procurement", "aBuyer", "propose_purchase_order", po(1200, "large2"), "big2"),
    arrives("Second large order arrives", "big2", "PO-LARGE", 2),
    decide("buyer approves stage 1", "big2", "hBuyer", tests=[eq("j.status", "PENDING"), eq("j.currentStage.name", "Procurement manager")]),
    neg("a second buyer cannot decide stage 2", "POST", "/api/v1/requests/{{big2A}}/approve", "hBuyer2", 403, "NOT_AN_APPROVER",
        {"actionHash": "{{big2Hash}}"}),
    decide("procurement manager approves stage 2: created as the manager", "big2", "hProc",
           tests=[eq("j.status", "EXECUTED"), eq("j.executedBy", "scm-test-hitl-acme-procurement"),
                  ok("j.stages.every(s => s.status === 'APPROVED')", "both stages approved"),
                  ok("j.stages[0].decisions[0].by !== j.stages[1].decisions[0].by", "two different people"), setv("poLarge", "j.result.poNumber")]),
    gw_status("The gateway's large proposal becomes EXECUTED", "big2", "EXECUTED"),
    req("cleanup: cancel the large DRAFT", "POST", "/api/v1/purchase-orders/{{poLarge}}/cancel", "cPo",
        {"comment": "approval-inbox API test cleanup " + RUN}, [st(200), J, eq("j.status", "CANCELLED")], base="{{poUrl}}"),
]

# ----------------------------------------------------------------------------------------------- 5 order holds: reject, execute, refused, retry
HOLD = {"order_number": "{{soOpen}}", "reason": "approval inbox test " + RUN, "rationale": "Ship-to differs from the customer's last 12 orders"}
holds = [
    propose("order desk proposes a CUSTOMER hold", "orders", "aDesk", "propose_order_hold", dict(HOLD, hold_type="CUSTOMER"), "h1"),
    arrives("CUSTOMER hold arrives: HOLD-STANDARD", "h1", "HOLD-STANDARD", 1),
    decide("order manager rejects it", "h1", "hOrders", "reject", "The customer confirmed the new ship-to by phone",
           [eq("j.status", "REJECTED"), eq("j.stages[0].decisions[0].decision", "REJECT"), eq("j.grant", None)]),
    gw_status("The gateway's proposal becomes REJECTED", "h1", "REJECTED"),
    propose("order desk proposes a FRAUD hold", "orders", "aDesk", "propose_order_hold", dict(HOLD, hold_type="FRAUD"), "h2"),
    propose("order desk proposes the same FRAUD hold again", "orders", "aDesk", "propose_order_hold", dict(HOLD, hold_type="FRAUD"), "h3"),
    arrives("First FRAUD hold arrives", "h2", "HOLD-STANDARD", 1),
    arrives("Second FRAUD hold arrives", "h3", "HOLD-STANDARD", 1),
    decide("order manager approves the first: the order is on hold", "h2", "hOrders",
           tests=[eq("j.status", "EXECUTED"), eq("j.outcome.resultRef", "FRAUD hold on sales order {{soOpen}}")]),
    call("The order shows an active FRAUD hold", "orders", "aDesk", "get_sales_order", {"order_number": "{{soOpen}}"},
         [ok("(s.holds || []).some(h => h.holdType === 'FRAUD' && h.status === 'ACTIVE')", "active FRAUD hold")]),
    decide("order manager approves the second: order-management refuses (one active hold per type)", "h3", "hOrders",
           tests=[eq("j.status", "EXECUTION_FAILED"), eq("j.outcome.reason", "DOMAIN_REFUSED"), eq("j.outcome.httpStatus", 409),
                  ok("j.exceptions[0].detail.includes('HOLD_ALREADY_ACTIVE')", "the service's reason is kept"), eq("j.grant.consumedAt", None)]),
    neg("viewer cannot retry", "POST", "/api/v1/requests/{{h3A}}/retry", "hViewer", 403, "NOT_AN_APPROVER", {}),
    req("order manager retries: refused again, still EXECUTION_FAILED", "POST", "/api/v1/requests/{{h3A}}/retry", "hOrders", {},
        [st(200), J, eq("j.status", "EXECUTION_FAILED"), eq("j.exceptions.length", 2)]),
    gw_status("The gateway's first FRAUD proposal is EXECUTED", "h2", "EXECUTED"),
    gw_status("The gateway's second FRAUD proposal is FAILED", "h3", "FAILED"),
    req("A comment on the failed request", "POST", "/api/v1/requests/{{h3A}}/comments", "hViewer", {"comment": "Duplicate of the first hold " + RUN},
        [st(201), J, eq("j.author", "scm-test-hitl-acme-viewer")]),
    req("cleanup: release the FRAUD hold", "POST", "/api/v1/orders/{{soOpen}}/holds/FRAUD/release", "cOm",
        {"comment": "approval-inbox API test cleanup " + RUN}, [st(200)], base="{{omUrl}}"),
]

# ----------------------------------------------------------------------------------------------- 6 an inventory adjustment
ADJ = {"facility": "DC-CHI", "owner": "{{stOwner}}", "item": "COLA-330-CAN", "location": "{{stLocation}}", "uom": "{{stUom}}", "status": "{{stStatus}}",
       "reason_code": "CYCLE-COUNT", "quantity_delta": -1, "rationale": "Cycle count found one unit fewer than the system shows",
       "request_key": "inbox-adj-" + RUN}
ADJ_LOT_PRE = ["const b = JSON.parse(pm.variables.replaceIn(pm.request.body.raw));",
               "if (pm.collectionVariables.get('stLot')) b.params.arguments.lot = pm.collectionVariables.get('stLot');",
               "if (pm.collectionVariables.get('stLpn')) b.params.arguments.lpn = pm.collectionVariables.get('stLpn');",
               "pm.request.body.raw = JSON.stringify(b);"]
adj_propose = propose("inventory agent proposes -1", "inventory", "aInv", "propose_inventory_adjustment", ADJ, "adj")
adj_propose["event"].insert(0, {"listen": "prerequest", "script": {"type": "text/javascript", "exec": ADJ_LOT_PRE}})
adjust = [
    adj_propose,
    arrives("Adjustment arrives: ADJ-STANDARD", "adj", "ADJ-STANDARD", 1),
    neg("order manager cannot approve an adjustment", "POST", "/api/v1/requests/{{adjA}}/approve", "hOrders", 403,
        "NOT_AN_APPROVER", {"actionHash": "{{adjHash}}"}),
    decide("inventory controller approves: an adjustment request in inventory", "adj", "hCtrl",
           tests=[eq("j.status", "EXECUTED"), ok("!!j.result.adjustmentNumber", "adjustment number"), eq("j.result.status", "PENDING_APPROVAL"),
                  setv("adjNumber", "j.result.adjustmentNumber")]),
    req("inventory-service: the request waits for its own approval, requested by the approver", "GET", "/api/v1/adjustments/{{adjNumber}}", "cInv", None,
        [st(200), J, eq("j.status", "PENDING_APPROVAL"), ok("String(j.requestedBy).includes('scm-test-hitl-acme-controller')", "requested by the approver"),
         eq("Number(j.quantityDelta)", -1)], base="{{invUrl}}"),
    req("cleanup: inventory rejects its adjustment request", "POST", "/api/v1/adjustments/{{adjNumber}}/reject", "cInv",
        {"comment": "approval-inbox API test cleanup " + RUN}, [st(200), J, eq("j.status", "REJECTED")], base="{{invUrl}}"),
    call("Stock on hand is unchanged", "inventory", "aInv", "list_stock_balances",
         {"facility": "DC-CHI", "item": "COLA-330-CAN", "location": "{{stLocation}}", "owner": "{{stOwner}}", "size": 50},
         ["const onHand = s.content.filter(b => (b.lotCode || '') === pm.collectionVariables.get('stLot')).reduce((a, b) => a + Number(b.onHand), 0);",
          ok("onHand === Number(pm.collectionVariables.get('stOnHand'))", "on hand unchanged")]),
    gw_status("The gateway's adjustment proposal is EXECUTED", "adj", "EXECUTED"),
]

# ----------------------------------------------------------------------------------------------- 7 policies
HOLD_BODY_PRE = ["const p = JSON.parse(pm.collectionVariables.get('holdPolicy'));",
                 "const b = {name: p.name, riskTier: p.riskTier, minMagnitude: p.minMagnitude, timeoutSeconds: TIMEOUT, rowVersion: p.rowVersion,",
                 "           stages: p.stages.map(s => ({name: s.name, roles: s.roles, quorum: s.quorum}))};",
                 "pm.request.body.raw = JSON.stringify(b);"]


def hold_put(name, token, timeout_expr, tests):
    pre = [line.replace("TIMEOUT", timeout_expr) for line in HOLD_BODY_PRE]
    return req(name, "PUT", "/api/v1/policies/HOLD-STANDARD", token, {}, tests, pre=pre)


policies = [
    req("Read HOLD-STANDARD", "GET", "/api/v1/policies/HOLD-STANDARD", "hGov", None,
        [st(200), J, eq("j.status", "ACTIVE"), ok("j.versions.length >= 1", "versions"), setv("holdPolicy", "JSON.stringify(j)"),
         setv("holdVersion", "j.version")]),
    neg("viewer cannot change a policy", "PUT", "/api/v1/policies/HOLD-STANDARD", "hViewer", 403, "FORBIDDEN",
        {"name": "x", "stages": [{"name": "x", "roles": ["order-manager"]}]}),
    neg("platform support cannot change a policy", "PUT", "/api/v1/policies/HOLD-STANDARD", "hPSupport", 403, "FORBIDDEN",
        {"name": "x", "stages": [{"name": "x", "roles": ["order-manager"]}]}, tenant=ACME),
    req("NEG the last stage must be able to carry the hold out", "PUT", "/api/v1/policies/HOLD-STANDARD", "hGov",
        {"name": "Order hold", "minMagnitude": 0, "stages": [{"name": "Viewers", "roles": ["tenant-viewer"], "quorum": 1}]},
        [st(400), err("VALIDATION_FAILED"), J, eq("j.violations[0].field", "stages[0].roles")]),
    neg("an only base policy keeps minimum 0", "PUT", "/api/v1/policies/HOLD-STANDARD", "hGov", 409, "NO_BASE_POLICY",
        {"name": "Order hold", "minMagnitude": 5, "stages": [{"name": "Desk", "roles": ["order-manager"], "quorum": 1}]}),
    hold_put("governor shortens the timeout to 48 h: a new version", "hGov", "172800",
             [st(200), J, eq("j.timeoutSeconds", 172800), ok("j.version === Number(pm.collectionVariables.get('holdVersion')) + 1", "version + 1"),
              eq("j.versions[1].status", "ARCHIVED")]),
    neg("stale row version", "PUT", "/api/v1/policies/HOLD-STANDARD", "hGov", 409, "STALE_POLICY",
        {"name": "Order hold", "minMagnitude": 0, "rowVersion": 999, "stages": [{"name": "Desk", "roles": ["order-manager"], "quorum": 1}]}),
    req("Re-read HOLD-STANDARD", "GET", "/api/v1/policies/HOLD-STANDARD", "hGov", None, [st(200), J, setv("holdPolicyNow", "JSON.stringify(j)")]),
    req("governor restores the timeout", "PUT", "/api/v1/policies/HOLD-STANDARD", "hGov", {},
        [st(200), J, eq("j.timeoutSeconds", "__ORIGINAL__")],
        pre=["const p = JSON.parse(pm.collectionVariables.get('holdPolicy'));", "const now = JSON.parse(pm.collectionVariables.get('holdPolicyNow'));",
             "pm.request.body.raw = JSON.stringify({name: p.name, riskTier: p.riskTier, minMagnitude: p.minMagnitude, timeoutSeconds: p.timeoutSeconds,",
             "  rowVersion: now.rowVersion, stages: p.stages.map(s => ({name: s.name, roles: s.roles, quorum: s.quorum}))});"]),
    neg("unknown policy", "GET", "/api/v1/policies/NOPE", "hViewer", 404, "POLICY_NOT_FOUND"),
]
# the restore compares with the original timeout, read at run time
policies[-2]["event"][-1]["script"]["exec"][-1] = ('pm.test("timeout restored", () => pm.expect(j.timeoutSeconds).to.eql('
                                                   'JSON.parse(pm.collectionVariables.get("holdPolicy")).timeoutSeconds));')

# ----------------------------------------------------------------------------------------------- 8 lists, tenancy, dashboard
views = [
    req("All requests of this run's statuses", "GET", "/api/v1/requests?size=100", "hViewer", None,
        [st(200), J, "const by = Object.fromEntries(j.content.map(x => [x.approvalId, x.status]));",
         ok("by[pm.collectionVariables.get('smallA')] === 'EXECUTED' && by[pm.collectionVariables.get('h1A')] === 'REJECTED' && "
            "by[pm.collectionVariables.get('h3A')] === 'EXECUTION_FAILED' && by[pm.collectionVariables.get('big1A')] === 'CANCELLED'",
            "executed, rejected, failed and cancelled requests")]),
    req("Filter: EXECUTION_FAILED order holds", "GET", "/api/v1/requests?status=EXECUTION_FAILED&commandType=order.hold.place", "hViewer", None,
        [st(200), J, ok("j.content.every(x => x.status === 'EXECUTION_FAILED' && x.commandType === 'order.hold.place')", "filtered"),
         ok("j.content.some(x => x.approvalId === pm.collectionVariables.get('h3A'))", "this run's failed hold")]),
    req("Filter: by agent", "GET", "/api/v1/requests?agent=scm-agent-acme-order-desk&size=100", "hViewer", None,
        [st(200), J, ok("j.content.length > 0 && j.content.every(x => x.agentClientId === 'scm-agent-acme-order-desk')", "only the order desk agent")]),
    req("Request detail: history, stages, links", "GET", "/api/v1/requests/{{big2A}}", "hViewer", None,
        [st(200), J, ok("j.history.map(h => h.status).join(',').startsWith('PENDING,PENDING,APPROVED,EXECUTED')", "history in order"),
         ok("j.links.proposal.includes('/ui/proposals/' + j.proposalId)", "link to the gateway proposal"),
         ok("j.links.toolCall.includes('/ui/tool-calls/')", "link to the tool call"), eq("j.agentClientId", "scm-agent-acme-buyer"),
         ok("j.rationale.includes('reorder point')", "the agent's rationale")]),
    req("platform support reads an ACME request", "GET", "/api/v1/requests/{{smallA}}", "hPSupport", None, [st(200), J, eq("j.status", "EXECUTED")],
        tenant=ACME),
    req("GLOBEX lists none of ACME's requests", "GET", "/api/v1/requests?size=100", "hGlobex", None,
        [st(200), J, ok("!j.content.some(x => x.approvalId === pm.collectionVariables.get('smallA'))", "isolated")]),
    neg("GLOBEX cannot read an ACME request", "GET", "/api/v1/requests/{{smallA}}", "hGlobex", 404, "REQUEST_NOT_FOUND"),
    neg("platform staff have no inbox of their own", "GET", "/api/v1/requests?mine=true", "hPSupport", 400, "INVALID_PARAMETER", tenant=ACME),
    req("Dashboard", "GET", "/api/v1/dashboard", "hOrders", None,
        [st(200), J, ok("j.counts.EXECUTED >= 4 && j.counts.REJECTED >= 1 && j.counts.EXECUTION_FAILED >= 1", "counts"),
         ok("Object.keys(j.targets).length === 4", "health of the four target services"), ok("Array.isArray(j.myQueue.content)", "my queue")]),
    req("Metrics (24 h)", "GET", "/api/v1/metrics?hours=24", "hViewer", None,
        [st(200), J, "const m = Object.fromEntries(j.policies.map(p => [p.policy, p]));",
         ok("m['PO-STANDARD'].executed >= 1 && m['HOLD-STANDARD'].failed >= 1 && m['HOLD-STANDARD'].rejected >= 1", "per policy"),
         ok("j.policies.every(p => p.approved + p.rejected <= p.requests)", "decisions never exceed requests")]),
    neg("metrics window out of range", "GET", "/api/v1/metrics?hours=0", "hViewer", 400, "INVALID_PARAMETER"),
]

# ----------------------------------------------------------------------------------------------- 9 audit
WANT_AI = ["ApprovalRequestCreated", "ApprovalStageCompleted", "ApprovalRequestApproved", "ApprovalActionExecuted", "ApprovalActionFailed",
           "ApprovalRequestRejected", "ApprovalRequestCancelled"]


def audit_poll(name, category, wanted, extra=()):
    return req(name, "GET", f"/api/v1/audit-events?sourceService=approval-inbox&category={category}&size=200", "tAudit", None,
               [st(200), "const items = pm.response.json().content || [];", "const types = items.map(i => i.eventType);",
                "const wanted = " + json.dumps(wanted) + ";", "const missing = wanted.filter(w => !types.includes(w));",
                "const polls = Number(pm.collectionVariables.get('polls') || 0);",
                "if (missing.length && polls < 30) { pm.collectionVariables.set('polls', polls + 1); const until = Date.now() + 1000; while (Date.now() < until) {} pm.execution.setNextRequest(pm.info.requestName); return; }",
                "pm.collectionVariables.set('polls', 0);",
                "pm.test('in the audit trail: ' + wanted.join(', '), () => pm.expect(missing, 'missing').to.eql([]));"] + list(extra),
               base="{{auditUrl}}")


audit = [
    audit_poll("AI events of the inbox reached audit-service", "AI", WANT_AI,
               ["const ex = items.find(i => i.eventType === 'ApprovalActionExecuted');", setv("auditEventId", "ex && ex.eventId")]),
    req("An executed approval names the agent, its run and the approval", "GET", "/api/v1/audit-events/{{auditEventId}}", "tAudit", None,
        [st(200), J, "const ai = j.ai || (j.event && j.event.ai) || {};", ok("String(ai.agentId).startsWith('scm-agent-')", "the agent"),
         ok("!!ai.executionId", "the agent run"), eq("ai.approvalRequired", True), eq("ai.approvalStatus", "APPROVED"), ok("!!ai.approvalId", "the approval")],
        base="{{auditUrl}}"),
    audit_poll("Policy changes are CONFIGURATION events", "CONFIGURATION", ["ApprovalPolicyChanged"]),
]

# ----------------------------------------------------------------------------------------------- 10 nothing is left open
cleanup = [
    req("order manager retries once the first hold is gone: carried out, nothing is left open", "POST", "/api/v1/requests/{{h3A}}/retry", "hOrders", {},
        [st(200), J, eq("j.status", "EXECUTED")]),
    gw_status("The gateway's second FRAUD proposal becomes EXECUTED", "h3", "EXECUTED"),
    req("cleanup: release the second FRAUD hold", "POST", "/api/v1/orders/{{soOpen}}/holds/FRAUD/release", "cOm",
        {"comment": "approval-inbox API test cleanup " + RUN}, [st(200)], base="{{omUrl}}"),
]

folders = [("0 Tokens", tokens), ("1 Access", access), ("2 Live data (agents read)", data), ("3 Purchase order: one stage", small),
           ("4 Large purchase orders: two stages", large), ("5 Order holds: reject, execute, refused, retry", holds),
           ("6 Inventory adjustment", adjust), ("7 Policies", policies), ("8 Lists, tenancy, dashboard", views), ("9 Audit evidence", audit),
           ("10 Clean up", cleanup)]

coll = {"info": {"name": "approval-inbox",
                 "description": "Rollingstone SCM approval inbox, end to end with real services: agents propose at mcp-gateway, the "
                                "proposals arrive over Kafka, API test people approve and reject stage by stage, the approved actions are "
                                "carried out in purchase-order-, order-management- and inventory-service as the approver (Keycloak token "
                                "exchange), the gateway follows the outcome, and the run cleans up after itself. Plus refusals, policy "
                                "versions, tenancy and audit evidence. Run with tools/api-testing/run-approval-inbox.sh (secrets from "
                                "infrastructure/.env).",
                 "schema": "https://schema.getpostman.com/json/collection/v2.1.0/collection.json"},
        "item": [{"name": n, "item": items} for n, items in folders],
        "variable": [{"key": "runId", "value": ""}, {"key": "runUuid", "value": ""}, {"key": "polls", "value": "0"}]}

env = {"name": "approval-inbox local", "values": [
    {"key": "baseUrl", "value": "http://localhost:7118", "enabled": True},
    {"key": "gwUrl", "value": "http://localhost:7117", "enabled": True},
    {"key": "poUrl", "value": "http://localhost:7112", "enabled": True},
    {"key": "omUrl", "value": "http://localhost:7114", "enabled": True},
    {"key": "invUrl", "value": "http://localhost:7111", "enabled": True},
    {"key": "auditUrl", "value": "http://localhost:7102", "enabled": True},
    {"key": "tokenUrl", "value": "http://localhost:8080/realms/rollingstone-scm/protocol/openid-connect/token", "enabled": True}]
    + [{"key": t[3], "value": "", "type": "secret", "enabled": True} for t in TOKENS]}

names = [r["name"] for _, items in folders for r in items]
dupes = sorted({n for n in names if names.count(n) > 1})
if dupes:
    sys.exit("duplicate request names: " + ", ".join(dupes))

os.makedirs(OUT, exist_ok=True)
with open(os.path.join(OUT, "approval-inbox.postman_collection.json"), "w") as f:
    json.dump(coll, f, indent=1)
    f.write("\n")
with open(os.path.join(OUT, "local.postman_environment.json"), "w") as f:
    json.dump(env, f, indent=2)
    f.write("\n")
print(sum(len(i) for _, i in folders), "requests in", len(folders), "folders")
