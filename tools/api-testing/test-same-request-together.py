#!/usr/bin/env python3
"""The same request eight times in the same moment (a double click, a retry, a network that sends twice): one record, not two.

    python3 tools/api-testing/test-same-request-together.py          (about half a minute)

 1. a sales order and a purchase order, without a number of their own, five rounds each: always one order
 2. a gateway revision: one draft
 3. eight people create a brand with the same code at once: one brand, seven are told that the code is taken
 4. one AI proposal and one tool grant, each sent eight times at once to mcp-gateway: one proposal, one grant
 5. eight people link eight items to the same outside number at once: one link, seven are told that it is taken
All services keep request keys with the same code; waves have their own test, test-waves-together.py.
What it makes, it cancels, rejects or removes. Python standard library only. Exit code 1 when something is wrong.
"""
import re, sys, time
from concurrent.futures import ThreadPoolExecutor
from wave_orders import http, must, token

MCP = "http://localhost:7117"
ACME = "7c9e6679-7425-40de-944b-e07fc1f90ae7"
OM, PO, ITEM, GW = "http://localhost:7114/api/v1", "http://localhost:7112/api/v1", "http://localhost:7105/api/v1", f"http://localhost:7100/gateway/api/v1/tenants/{ACME}"
RUN, started, failed = time.strftime("%m%d%H%M%S"), time.time(), []
SHIP_TO = {"name": "Midwest Grocers DC", "line1": "2400 Channahon Rd", "city": "Joliet", "subdivision": "US-IL", "postalCode": "60436", "countryCode": "US"}
SALES = {"channelCode": "WEB", "customerAccountNumber": "MW-100045", "legalEntityCode": "ACME-US", "currencyCode": "USD", "shipTo": SHIP_TO,
         "deliveryGroups": [{"groupNumber": 1, "shipFromFacilityCode": "DC-CHI"}], "lines": [{"lineNumber": 1, "itemCode": "COLA-330-CAN", "quantity": 1, "uomCode": "EA", "unitPrice": 0.60}]}
PURCHASE = {"orderTypeCode": "STANDARD", "organizationCode": "ACME-NA-PROC", "legalEntityCode": "ACME-US", "supplierCode": "SUP-CANCO", "supplierSiteCode": "DET-PLANT", "currencyCode": "USD",
            "incotermCode": "FOB", "orderDate": time.strftime("%Y-%m-%d"),
            "lines": [{"itemCode": "COLA-330-CAN", "supplierSku": "CC-330-24", "quantity": 600, "uomCode": "CS24", "facilityCode": "DC-CHI",
                       "deliveryDate": time.strftime("%Y-%m-%d", time.gmtime(time.time() + 20 * 86400))}]}


def check(ok, text):
    print(f" {'ok  ' if ok else 'FAIL'} {time.time() - started:4.0f} s  {text}", flush=True)
    if not ok:
        failed.append(text)


def together(calls):
    with ThreadPoolExecutor(len(calls)) as pool:
        return [f.result() for f in [pool.submit(c) for c in calls]]


def same(what, url, who, body, name, undo, rounds=5):
    """rounds x eight identical requests; `undo` puts each record away again."""
    made, wrong = set(), []
    for n in range(rounds):
        key = f"together-{what[:5].replace(' ', '')}-{RUN}-{n}"
        answers = together([lambda: http("POST", url, who, body, key=key)] * 8)
        records = {j[name] for s, j in answers if s in (200, 201)}
        made |= records
        if len(records) != 1 or any(s not in (200, 201, 409) or (s == 409 and j.get("errorCode") != "REQUEST_IN_PROGRESS") for s, j in answers):
            wrong.append([(s, j.get(name) or j.get("errorCode") or j) for s, j in answers])
    check(not wrong, f"{what}: {rounds} times eight identical requests, {len(made)} records" + (f" {wrong[0]}" if wrong else ""))
    for r in made:
        must("put away " + str(r), undo(r))


def links():
    who = token("scm-test-item-acme-steward")
    items = [i["code"] for i in must("items", http("GET", ITEM + "/items?size=8", who))["content"]]
    number = "TOGETHER-" + RUN
    answers = together([lambda i=i: http("POST", ITEM + "/external-identifiers", who, {"entityType": "ITEM", "entityKey": i, "sourceSystem": "TESTSYS", "externalId": number}) for i in items])
    won = [s for s, _ in answers if s == 201]
    check(len(items) == 8 and len(won) == 1 and all(s in (201, 409) for s, _ in answers),
          f"eight items linked to one outside number at once: {len(won)} link, the others {sorted({j.get('errorCode') for s, j in answers if s != 201}, key=str)}")
    must("unlink", http("DELETE", f"{ITEM}/external-identifiers?entityType=ITEM&sourceSystem=TESTSYS&externalId={number}", who), 204)


def codes():
    who, code = token("scm-test-item-acme-steward"), "TOGETHER-" + RUN
    answers = together([lambda n=n: http("POST", ITEM + "/brands", who, {"code": code, "name": f"Together test {n}"}) for n in range(8)])
    won = [j for s, j in answers if s == 201]
    check(len(won) == 1 and all(s in (201, 409) for s, _ in answers),
          f"eight brands with one code at once: {len(won)} brand, the others {sorted({j.get('errorCode') or str(j)[:200] for s, j in answers if s != 201})}")
    must("archive", http("POST", f"{ITEM}/brands/{code}/archive", token("scm-test-item-acme-admin"), {"comment": "end of a test"}, version=won[0]["version"]))


def proposals():
    agent, operator, made, bad = token("scm-agent-acme-buyer", "SCM_AGENT_ACME_BUYER_SECRET"), token("scm-test-mcp-acme-operator"), set(), []
    for n in range(3):
        call = {"jsonrpc": "2.0", "id": 1, "method": "tools/call", "params": {"name": "propose_purchase_order", "arguments": {
            "supplier": "SUP-CANCO", "facility": "DC-CHI", "need_by_date": "2099-01-15", "lines": [{"item": "COLA-330-CAN", "quantity": 10, "uom": "CS24"}],
            "rationale": "Test of eight equal calls at once", "request_key": f"together-{RUN}-{n}"}}}
        texts = [str(j.get("result", {}).get("content") or j) for s, j in together([lambda: http("POST", MCP + "/mcp/procurement", agent, call)] * 8)]
        found = {x for t in texts for x in re.findall(r"proposal_?[iI]d\W+([0-9a-f-]{36})", t)}
        bad += [t[:300] for t in texts if "proposal" not in t.lower() and "IDEMPOTENCY_IN_PROGRESS" not in t] + ([sorted(found)] if len(found) != 1 else [])
        made |= found
    check(not bad and len(made) == 3, f"AI proposal: 3 times eight identical calls, {len(made)} proposals" + (f" {bad[0]}" if bad else ""))
    for x in made:
        must("withdraw", http("POST", f"{MCP}/api/v1/proposals/{x}/withdraw", operator, {"reason": "end of a test"}))


def grants():
    who, body = token("scm-test-mcp-acme-governor"), {"agentClientId": "scm-agent-acme-ungranted", "server": "inventory", "tool": "list_stock_balances"}
    answers = together([lambda: http("POST", MCP + "/api/v1/grants", who, body)] * 8)
    won = [j for s, j in answers if s == 201]
    check(len(won) == 1 and all(s == 201 or j.get("errorCode") == "GRANT_EXISTS" for s, j in answers), f"tool grant: eight at once, {len(won)} grant" + (
        "" if len(won) == 1 else f" {[(s, j.get('errorCode')) for s, j in answers]}"))
    for g in won:
        must("revoke", http("POST", f"{MCP}/api/v1/grants/{g['id']}/revoke", who, {"reason": "end of a test"}))


om, po, gw, gw2 = token("scm-test-om-acme-orders"), token("scm-test-po-acme-buyer"), token("scm-test-gateway-integration-admin"), token("scm-test-gateway-platform-admin")
jobs = [("sales orders", lambda: same("sales orders", OM + "/orders", om, SALES, "orderNumber",
                                      lambda r: http("POST", f"{OM}/orders/{r}/cancel", om, {"reasonCode": "CUSTOMER_REQUEST", "comment": "end of a test"}))),
        ("purchase orders", lambda: same("purchase orders", PO + "/purchase-orders", po, PURCHASE, "poNumber",
                                         lambda r: http("POST", f"{PO}/purchase-orders/{r}/cancel", po, {"comment": "end of a test"}))),
        ("gateway revision", lambda: same("gateway revision", GW + "/revisions", gw, None, "revisionNo",
                                          lambda r: http("POST", f"{GW}/revisions/{r}/reject", gw2, {"comment": "end of a test"}), rounds=1)),
        ("codes", codes), ("proposals", proposals), ("grants", grants), ("links", links)]
for what, job in jobs:
    try:
        job()
    except Exception as e:
        check(False, f"{what}: {type(e).__name__}: {e}")
print("\nFAILED: " + "; ".join(failed) if failed else "\nall passed")
sys.exit(1 if failed else 0)
