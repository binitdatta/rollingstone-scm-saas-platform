#!/usr/bin/env python3
"""Returns when something is down, and goods that must never be sold again (about a minute and a half).

    python3 tools/api-testing/test-returns-failures.py [goods]     goods = only part 4, a few seconds, stops nothing; same services as test-returns.py

It STOPS AND STARTS inventory-service and customer-master-service with tools/scm-services.sh: run it on a development machine only.
 1. customer-master down: no return is made on a guess; afterwards the same request works
 2. inventory down: the arrival is kept and reaches inventory by itself, once; the same for what was decided about the goods
 3. order-management stopped while inventory is down: nothing is lost
 4. expired, recalled and withdrawn goods do not become sellable
Python standard library only. Exit code 1 when something is wrong.
"""
import os, subprocess, sys, time, uuid, json, urllib.error, urllib.request
from shipped_orders import INV, OM, put_away, ship
from wave_orders import ENV, ROOT, http, must, token, wait

RUN, t0, failed = time.strftime("%m%d%H%M%S"), time.time(), []
QA, CLOTH, ACME = "WH-CHI-QA-QA-01", "CLOTH-MICROFIBER-3PK", "7c9e6679-7425-40de-944b-e07fc1f90ae7"


def check(what, ok, more=""):
    print(f" {'ok  ' if ok else 'FAIL'} {time.time() - t0:4.0f} s  {what}" + ("" if ok else f"   {str(more)[:500]}"), flush=True)
    if not ok:
        failed.append(what)


def services(verb, *names):
    subprocess.run([os.path.join(ROOT, "tools", "scm-services.sh"), verb, *names], check=True, stdout=subprocess.DEVNULL, env={**os.environ, "SCM_JAVA_OPTS": "-Xmx448m"})


def post(path, who, body, key=None):
    return http("POST", OM + path, token("scm-test-om-acme-" + who), body, key=key)


def ret():
    return must("return", http("GET", f"{OM}/returns/{RMA}", token("scm-test-om-acme-viewer")))


def returned():
    b = must("stock", http("GET", f"{INV}/stock-balances?facility=DC-CHI&item={CLOTH}&status=RETURNED&size=100", token("scm-test-inventory-acme-viewer")))["content"]
    return sum(x["onHand"] for x in b)


def trusted(path, body, method="POST"):
    secret = "SCM_ORDER_MANAGEMENT_SERVICE_CLIENT_SECRET"
    q = urllib.request.Request(INV + path, json.dumps(body).encode(), {"Authorization": "Bearer " + token("scm-order-management-service", secret), "Content-Type": "application/json",
                                                                    "Idempotency-Key": uuid.uuid4().hex, "X-Tenant-Id": ACME, "X-On-Behalf-Of": "returns test"}, method=method)
    try:
        with urllib.request.urlopen(q) as r:
            return r.status, json.loads(r.read())
    except urllib.error.HTTPError as e:
        return e.code, json.loads(e.read() or b"{}")


if "goods" not in sys.argv[1:]:
    SO, key = f"SO-RET-{RUN}F", "ret-down-" + RUN
    ship(SO, [(CLOTH, 6, 10)])
    before = returned()
    try:
        # ---- 1
        services("stop", "customer")
        ask = {"orderNumber": SO, "lines": [{"orderLineNumber": 1, "quantity": 6, "reasonCode": "DAMAGED"}]}
        s, j = post("/returns", "agent", ask, key)
        check("customer-master down: 503, no return on a guess", s == 503, (s, j))
        services("start", "customer")
        s, j = post("/returns", "agent", ask, key)
        check("customer-master back: the same request makes one return", s == 201 and j["status"] == "AUTHORIZED", (s, j))
        RMA = j["rmaNumber"]
        check("only one exists", must("l", http("GET", f"{OM}/returns?q={SO}", token("scm-test-om-acme-viewer")))["totalElements"] == 1)
        # ---- 2
        services("stop", "inventory")
        s, j = post(f"/returns/{RMA}/receipts", "associate", {"lines": [{"lineNumber": 1, "quantity": 6, "locationCode": QA}]})
        down = s == 201 and j["waitingForInventory"] and not j["failed"]
        check("inventory down: the arrival is kept and waits", down, (s, j))
        # ---- 3
        services("stop", "order-management")
        services("start", "inventory", "order-management")
        wait("inventory has the goods", lambda: not ret()["waitingForInventory"], 90)
        r = ret()
        line = r["receipts"][0]["lines"][0]
        check("both restarted: inventory was told by itself, once", line["status"] == "IN_STOCK" and returned() - before == 6, (r["inventoryCommands"], returned(), before))
        services("stop", "inventory")
        s, j = post(f"/returns/{RMA}/grades", "admin", {"receiptLineId": line["receiptLineId"], "quantity": 6, "grade": "A", "disposition": "RESTOCK"})
        check("graded while inventory is down: kept, waits", s == 201 and j["waitingForInventory"], (s, j))
        services("start", "inventory")
        wait("inventory has booked it", lambda: not ret()["waitingForInventory"], 90)
        r = ret()
        check("booked once inventory is back; the refund waits for its decision", returned() == before and not r["failed"] and r["refundToDecide"], r["inventoryCommands"])
        r = must("pay", post(f"/refunds/{r['refunds'][0]['refundNumber']}/approve", "orders", {}))
        check("closed", r["status"] == "CLOSED" and r["refunded"] == 60, r["status"])
        put_away(CLOTH)
    finally:
        services("start", "customer", "inventory", "order-management")

# ---- 4: what returns asks of inventory, straight
inv = token("scm-test-inventory-acme-viewer")
qua = token("scm-test-inventory-acme-quality")


def arrive(item, lot):
    s, j = trusted("/receipts", {"facilityCode": "DC-CHI", "ownerCode": "ACME-US", "itemCode": item, "locationCode": QA, "quantity": 2, "lotCode": lot, "statusCode": "RETURNED",
                                 "reference": "RMA-TEST-" + RUN, "reasonCode": "CUSTOMER_RETURN"})
    return s, j, j["lines"][0]["balanceId"] if s == 201 else None


def regrade(b, status):
    return trusted("/status-changes", {"balanceId": b, "toStatusCode": status, "quantity": 2, "reasonCode": "RETURN_TEST"})


lots = [l for l in must("lots", http("GET", INV + "/lots?q=PMA-&size=50", inv))["content"] if l.get("expiresOn") and l["expiresOn"] < time.strftime("%Y-%m-%d")]
if lots:
    s, j, b = arrive(lots[0]["itemCode"], lots[0]["lotCode"])
    check("an expired lot may come back", s == 201 and b, (s, j))
    s, j = regrade(b, "AVAILABLE")
    check("but not for sale", s in (409, 422) and j["errorCode"] == "LOT_EXPIRED", (s, j))
    s, j = trusted("/returned-stock/scrap", {"balanceId": b, "quantity": 2, "reference": "RMA-TEST-" + RUN})
    check("it can be scrapped", s == 201, (s, j))
s, j, b = arrive("COLA-330-CAN", "L-RET-" + RUN)
r = must("recall", http("POST", INV + "/recalls", qua, {"ownerCode": "ACME-US", "itemCode": "COLA-330-CAN", "lotCode": "L-RET-" + RUN, "reasonCode": "TEST"}))
s, j = regrade(b, "AVAILABLE")
check("a recalled lot does not go back on sale", s in (409, 422), (s, j))
print("      answer:", j.get("errorCode"), "-", j.get("detail"))
s, j, b2 = arrive("COLA-330-CAN", "L-RET-" + RUN)
if s == 201:
    s, j = regrade(b2, "AVAILABLE")
    check("nor do units of it that come back after the recall", s in (409, 422), (s, j))
    print("      answer:", j.get("errorCode"), "-", j.get("detail"))
else:
    check("units of it that come back after the recall are refused with a reason", j.get("errorCode") is not None, (s, j))
    print("      answer:", j.get("errorCode"), "-", j.get("detail"))
r = http("POST", f"{INV}/recalls/{r['recallNumber']}/close", token("scm-test-inventory-acme-controller"), {"disposition": "SCRAP", "comment": "end of a test"})
check("the recall takes the returned units off the books", r[0] == 200, r)
s, j = regrade(b2, "AVAILABLE")
check("units that came back after the recall was opened stay unsellable when it is closed", s in (409, 422) and j.get("errorCode") == "RECALLED_STOCK", (s, j))
s, j = trusted("/returned-stock/scrap", {"balanceId": b2, "quantity": 2, "reference": "RMA-TEST-" + RUN})
check("they are scrapped", s == 201, (s, j))
s, j, b = arrive("I-MXMD6HFR", "L-RET-" + RUN)
check("an item that left the range may still come back", s == 201 and b, (s, j))
if b:
    s, j = trusted("/returned-stock/scrap", {"balanceId": b, "quantity": 2, "reference": "RMA-TEST-" + RUN})
    check("and be scrapped", s == 201, (s, j))

print(f"\n{len(failed)} wrong" if failed else "\nAll right", f"({time.time() - t0:.0f} s)")
sys.exit(1 if failed else 0)
