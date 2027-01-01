#!/usr/bin/env python3
"""Makes sales orders that really shipped from DC-CHI, through order-management, warehouse-outbound and shipping. Used by the returns tests.

    python3 tools/api-testing/shipped_orders.py <order number> [item quantity price]...     ship one order (default: COLA-330-CAN 10 0.65)
    python3 tools/api-testing/shipped_orders.py --bring-back <order number>                 return what is left of it, and put it away

Secrets come from infrastructure/.env. Python standard library only.
"""
import sys, time
from concurrent.futures import ThreadPoolExecutor
from wave_orders import OM, WO, http, must, token, wait

SHIP, INV = "http://localhost:7116/api/v1", "http://localhost:7111/api/v1"
TO = {"name": "Midwest Grocers DC", "line1": "2400 Channahon Rd", "city": "Joliet", "subdivision": "US-IL", "postalCode": "60436", "countryCode": "US"}


SERIAL_ITEM = "POWERBANK-10K"


def name_serials(order, quantity):
    """Picking does not ask for serial numbers yet, so inventory refuses to book out a serialised item until somebody names them there.
    This does what an inventory supervisor does then. Returns the serial numbers that left."""
    sup = token("scm-test-inventory-acme-supervisor")
    a = must("reservation", http("GET", f"{INV}/allocations?item={SERIAL_ITEM}&size=100", sup))["content"]
    key = next(x["allocationKey"] for x in a if x["demandRef"] == order and x["open"] > 0)
    b = must("reservation", http("GET", f"{INV}/allocations/{key}", sup))["lines"][0]["balance"]["id"]
    have = must("balance", http("GET", f"{INV}/stock-balances/{b}", sup))["serialNumbers"]
    serials = sorted(x["serialNumber"] if isinstance(x, dict) else x for x in have)[:int(quantity)]
    must("issue", http("POST", f"{INV}/allocations/{key}/issue", sup, {"quantity": quantity, "balanceId": b, "serialNumbers": serials}))
    return serials


def enough(item, quantity):
    """Tests scrap and damage a few each time. When fewer than `quantity` are left to sell at DC-CHI, an ordinary receipt brings 200 more."""
    sup = token("scm-test-inventory-acme-supervisor")
    rows = must("stock", http("GET", f"{INV}/stock-balances?facility=DC-CHI&owner=ACME-US&item={item}&status=AVAILABLE&size=100", sup))["content"]
    if sum(b["available"] for b in rows if b["locationCode"] == "WH-CHI-PICK-A-A02-01-A") < quantity:
        must("more " + item, http("POST", INV + "/receipts", sup, {"facilityCode": "DC-CHI", "ownerCode": "ACME-US", "itemCode": item,
             "locationCode": "WH-CHI-PICK-A-A02-01-A", "quantity": 200, "reference": "test stock"}))


def ship(number, lines, channel="WEB", **money):
    """lines: (item, quantity, price[, unit]). Returns {line number: [(lot, serial numbers)]} of what was picked."""
    om, sup, assoc = token("scm-test-om-acme-orders"), token("scm-test-wo-acme-supervisor"), token("scm-test-wo-acme-associate")
    for l in lines:
        if l[0] == "CLOTH-MICROFIBER-3PK":
            enough(l[0], 150)
    must("order", http("POST", OM + "/orders", om, {
        "orderNumber": number, "channelCode": channel, "customerAccountNumber": "MW-100045", "legalEntityCode": "ACME-US", "currencyCode": "USD", "shipTo": TO,
        "deliveryGroups": [{"groupNumber": 1, "shipFromFacilityCode": "DC-CHI"}], **money,
        "lines": [{"lineNumber": i, "itemCode": l[0], "quantity": l[1], "uomCode": l[3] if len(l) > 3 else "EA", "unitPrice": l[2]} for i, l in enumerate(lines, 1)]}))
    must("place", http("POST", f"{OM}/orders/{number}/place", om))
    wait(number + " has its stock", lambda: must("order", http("GET", f"{OM}/orders/{number}", om))["status"] == "ALLOCATED")
    f = must("release", http("POST", f"{OM}/orders/{number}/release", om, {}))
    ob = wait(number + " at the warehouse", lambda: next((o for o in must("outbound", http("GET", f"{WO}/outbound-orders?q={number}", sup))["content"] if o["orderNumber"] == number), None))["outboundNumber"]
    must("release to picking", http("POST", f"{WO}/outbound-orders/{ob}/release", sup, {}))
    box, picked = "T" + number.replace("-", "")[-18:], {}
    for run in must("picks", http("GET", f"{WO}/outbound-orders/{ob}", assoc))["pickRuns"]:
        for w in run["work"]:
            url = f"{WO}/pick-work/{w['workNumber']}"
            for p in must("work", http("GET", url, assoc))["pickLines"]:
                body = {"pickLineId": p["id"], "quantity": p["open"], "containerBarcode": box}
                must("pick", http("POST", url + "/confirm", assoc, body))
                picked.setdefault(p["itemCode"], []).append((p.get("lotCode"), name_serials(number, p["open"]) if p["itemCode"] == SERIAL_ITEM else []))
    wait(number + " picks booked", lambda: must("outbound", http("GET", f"{WO}/outbound-orders/{ob}", assoc))["status"] == "PICKED")
    must("hand off", http("POST", f"{WO}/containers/{box}/handoff", assoc, {}))
    sa, ss = token("scm-test-ship-acme-associate"), token("scm-test-ship-acme-supervisor")
    s = wait(number + " has a shipment", lambda: (lambda a: a[1] if a[0] == 200 else None)(http("GET", f"{SHIP}/shipments/by-outbound/{ob}", sa)))["shipmentNumber"]
    url = f"{SHIP}/shipments/{s}"
    must("carrier", http("PUT", url + "/carrier", sa, {"carrierCode": "SBX", "serviceCode": "GROUND"}))
    must("weight", http("POST", f"{url}/packages/{box}/weight", sa, {"weight": 5, "weightUom": "KG"}))
    must("book", http("POST", url + "/book", sa))
    m = must("manifest", http("POST", url + "/manifest", sa))["manifestNumber"]
    a = http("POST", f"{SHIP}/manifests/{m}/close", ss, {"comment": "test"})
    if a[0] not in (200, 409):  # 409: another order of the same test closed the shared manifest
        must("close the manifest", a)
    wait(number + " is shipped", lambda: must("order", http("GET", f"{OM}/orders/{number}", om))["status"] == "SHIPPED")
    return picked


def put_away(item, location="WH-CHI-QA-QA-01", to="WH-CHI-PICK-A-A02-01-A"):
    """Goods graded fit for sale stand in the returns area until the warehouse moves them to a pick location; only then are they promised to orders."""
    sup = token("scm-test-inventory-acme-supervisor")
    for b in must("stock", http("GET", f"{INV}/stock-balances?facility=DC-CHI&owner=ACME-US&item={item}&status=AVAILABLE&size=100", sup))["content"]:
        if b["locationCode"] == location and b["available"] > 0:
            body = {"balanceId": b["id"], "toLocationCode": to, "quantity": b["available"], "confirm": True}
            if item == SERIAL_ITEM:
                body["serialNumbers"] = [x["serialNumber"] if isinstance(x, dict) else x for x in must("balance", http("GET", f"{INV}/stock-balances/{b['id']}", sup))["serialNumbers"]]
            must("put away " + item, http("POST", INV + "/movements", sup, body))


def bring_back(number):
    """Returns what is left of an order without serial numbers, all fit for sale, and puts everything away."""
    agent, orders, orders2, assoc, admin = (token("scm-test-om-acme-" + x) for x in ("agent", "orders", "orders2", "associate", "admin"))
    rows = must("returnable", http("GET", f"{OM}/orders/{number}/returnable", agent))["lines"]
    left = [l for l in rows if l["returnable"] > 0]
    if left:
        r = must("return", http("POST", OM + "/returns", agent, {"orderNumber": number, "comment": "test goods come back", "lines": [
            {"orderLineNumber": l["orderLineNumber"], "quantity": l["returnable"], "reasonCode": "REFUSED"} for l in left]}))
        url = f"{OM}/returns/{r['rmaNumber']}"
        if r["status"] == "REQUESTED":
            r = must("approve", http("POST", url + "/approve", orders, {}))
        lots = must("lots", http("GET", url + "/shipped-lots", assoc))
        r = must("receive", http("POST", url + "/receipts", assoc, {"lines": [
            {"lineNumber": l["lineNumber"], "quantity": l["authorized"], "locationCode": "WH-CHI-QA-QA-01", "lotCode": lots.get(str(l["lineNumber"]), [None])[0]} for l in r["lines"]]}))
        for l in r["receipts"][0]["lines"]:
            r = must("grade", http("POST", url + "/grades", admin, {"receiptLineId": l["receiptLineId"], "quantity": l["quantity"], "grade": "A", "disposition": "RESTOCK"}))
        must("refund", http("POST", f"{OM}/refunds/{r['refunds'][0]['refundNumber']}/reject", orders2, {"comment": "end of a test"}))
    for item in {l["itemCode"] for l in rows}:
        put_away(item)


def ship_all(orders):
    """orders: {number: (lines, money)}; all at the same time."""
    with ThreadPoolExecutor(len(orders)) as pool:
        jobs = {n: pool.submit(ship, n, *([o[0]] + list(o[2:])), **o[1]) for n, o in orders.items()}
        return {n: j.result() for n, j in jobs.items()}


if __name__ == "__main__":
    if sys.argv[1:2] == ["--bring-back"] and len(sys.argv) == 3:
        bring_back(sys.argv[2])
        print(sys.argv[2], "came back and is put away")
        sys.exit(0)
    if len(sys.argv) < 2 or (len(sys.argv) - 2) % 3:
        sys.exit(__doc__)
    a = sys.argv[2:] or ["COLA-330-CAN", "10", "0.65"]
    t = time.time()
    print(sys.argv[1], "shipped:", ship(sys.argv[1], [(a[i], float(a[i + 1]), float(a[i + 2])) for i in range(0, len(a), 3)]), f"{time.time() - t:.0f} s")
