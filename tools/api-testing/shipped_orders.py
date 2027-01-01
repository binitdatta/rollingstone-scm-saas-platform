#!/usr/bin/env python3
"""Makes sales orders that really shipped from DC-CHI, through order-management, warehouse-outbound and shipping. Used by the returns tests.

    python3 tools/api-testing/shipped_orders.py <order number> [item quantity price]...     ship one order (default: COLA-330-CAN 10 0.65)
    python3 tools/api-testing/shipped_orders.py --dock <order number> <kg>                  one can for Columbus, weighed, waits at the dock; prints shipment and box
    python3 tools/api-testing/shipped_orders.py --bring-back <order number>                 return what is left of it, and put it away

Secrets come from infrastructure/.env. Python standard library only.
"""
import sys, time
from concurrent.futures import ThreadPoolExecutor
from wave_orders import OM, WO, http, must, token, wait

SHIP, INV = "http://localhost:7116/api/v1", "http://localhost:7111/api/v1"
TO = {"name": "Midwest Grocers DC", "line1": "2400 Channahon Rd", "city": "Joliet", "subdivision": "US-IL", "postalCode": "60436", "countryCode": "US"}

COLUMBUS = {"name": "Buckeye Stores", "line1": "100 W Goodale St", "city": "Columbus", "subdivision": "US-OH", "postalCode": "43215", "countryCode": "US"}

SERIAL_ITEM = "POWERBANK-10K"
PICK_AT = "WH-CHI-PICK-A-A02-01-A"


def serials_at(balance, who=None):
    """The serial numbers inventory has on a balance now."""
    return must("balance", http("GET", f"{INV}/stock-balances/{balance}", who or token("scm-test-inventory-acme-viewer")))["serialNumbers"]


def enough(item, quantity):
    """Tests scrap and damage a few each time. When fewer than `quantity` are left to sell at DC-CHI, an ordinary receipt brings 200 more."""
    sup = token("scm-test-inventory-acme-supervisor")
    rows = must("stock", http("GET", f"{INV}/stock-balances?facility=DC-CHI&owner=ACME-US&item={item}&status=AVAILABLE&size=100", sup))["content"]
    if sum(b["available"] for b in rows if b["locationCode"] == PICK_AT) < quantity:
        must("more " + item, http("POST", INV + "/receipts", sup, {"facilityCode": "DC-CHI", "ownerCode": "ACME-US", "itemCode": item,
             "locationCode": PICK_AT, "quantity": 200, "reference": "test stock"}))


def to_picking(number, lines, channel="WEB", to=None, **money):
    """An order, placed, reserved, and released to the pickers at DC-CHI. Returns (outbound number, [(work number, pick line)])."""
    om, sup = token("scm-test-om-acme-orders"), token("scm-test-wo-acme-supervisor")
    for l in lines:
        if l[0] == "CLOTH-MICROFIBER-3PK":
            enough(l[0], 150)
    must("order", http("POST", OM + "/orders", om, {
        "orderNumber": number, "channelCode": channel, "customerAccountNumber": "MW-100045", "legalEntityCode": "ACME-US", "currencyCode": "USD", "shipTo": to or TO,
        "deliveryGroups": [{"groupNumber": 1, "shipFromFacilityCode": "DC-CHI"}], **money,
        "lines": [{"lineNumber": i, "itemCode": l[0], "quantity": l[1], "uomCode": l[3] if len(l) > 3 else "EA", "unitPrice": l[2]} for i, l in enumerate(lines, 1)]}))
    must("place", http("POST", f"{OM}/orders/{number}/place", om))
    wait(number + " has its stock", lambda: must("order", http("GET", f"{OM}/orders/{number}", om))["status"] == "ALLOCATED")
    must("release", http("POST", f"{OM}/orders/{number}/release", om, {}))
    ob = wait(number + " at the warehouse", lambda: next((o for o in must("outbound", http("GET", f"{WO}/outbound-orders?q={number}", sup))["content"] if o["orderNumber"] == number), None))["outboundNumber"]
    must("release to picking", http("POST", f"{WO}/outbound-orders/{ob}/release", sup, {}))
    work = [w["workNumber"] for run in must("picks", http("GET", f"{WO}/outbound-orders/{ob}", sup))["pickRuns"] for w in run["work"]]
    return ob, [(w, p) for w in work for p in must("work", http("GET", f"{WO}/pick-work/{w}", sup))["pickLines"]]


def pick(work, line, box, who=None, serials=None, quantity=None, key=None):
    """One pick, as the picker's scanner sends it. Returns (HTTP status, answer)."""
    body = {"pickLineId": line["id"], "quantity": line["open"] if quantity is None else quantity, "containerBarcode": box}
    if serials is not None:
        body["serialNumbers"] = serials
    return http("POST", f"{WO}/pick-work/{work}/confirm", who or token("scm-test-wo-acme-associate"), body, key=key)


def box_of(number):
    return "T" + number.replace("-", "")[-18:]


def at_the_dock(number, ob, kg=5):
    """Everything is picked into the box of this order: handed to shipping, and weighed unless kg is None. Returns the shipment number."""
    assoc, box = token("scm-test-wo-acme-associate"), box_of(number)
    wait(number + " picks booked", lambda: must("outbound", http("GET", f"{WO}/outbound-orders/{ob}", assoc))["status"] == "PICKED")
    must("hand off", http("POST", f"{WO}/containers/{box}/handoff", assoc, {}))
    sa = token("scm-test-ship-acme-associate")
    s = wait(number + " has a shipment", lambda: (lambda a: a[1] if a[0] == 200 else None)(http("GET", f"{SHIP}/shipments/by-outbound/{ob}", sa)))["shipmentNumber"]
    if kg is not None:
        must("weight", http("POST", f"{SHIP}/shipments/{s}/packages/{box}/weight", sa, {"weight": kg, "weightUom": "KG"}))
    return s


def leave(number, ob):
    """Picked goods go as a parcel: weighed, labelled, on the manifest, collected by the carrier."""
    om, sa, ss = token("scm-test-om-acme-orders"), token("scm-test-ship-acme-associate"), token("scm-test-ship-acme-supervisor")
    url = f"{SHIP}/shipments/{at_the_dock(number, ob)}"
    must("carrier", http("PUT", url + "/carrier", sa, {"carrierCode": "SBX", "serviceCode": "GROUND"}))
    must("book", http("POST", url + "/book", sa))
    m = must("manifest", http("POST", url + "/manifest", sa))["manifestNumber"]
    a = http("POST", f"{SHIP}/manifests/{m}/close", ss, {"comment": "test"})
    if a[0] not in (200, 409):  # 409: another order of the same test closed the shared manifest
        must("close the manifest", a)
    wait(number + " is shipped", lambda: must("order", http("GET", f"{OM}/orders/{number}", om))["status"] == "SHIPPED")


def ship(number, lines, channel="WEB", **money):
    """lines: (item, quantity, price[, unit]). Returns {item: [(lot, serial numbers)]} of what was picked."""
    ob, work = to_picking(number, lines, channel, **money)
    picked = {}
    for w, p in work:
        units = sorted(serials_at(p["balanceId"]))[:int(p["open"])] if p["serialRequired"] else None
        must("pick", pick(w, p, box_of(number), serials=units))
        picked.setdefault(p["itemCode"], []).append((p.get("lotCode"), units or []))
    leave(number, ob)
    return picked


def dock(number, lines, kg=5, to=None):
    """An order picked, handed to shipping and weighed, going nowhere yet. Returns its shipment number."""
    ob, work = to_picking(number, lines, to=to)
    for w, p in work:
        must("pick", pick(w, p, box_of(number)))
    return at_the_dock(number, ob, kg)


def put_away(item, location="WH-CHI-QA-QA-01", to=PICK_AT):
    """Goods graded fit for sale stand in the returns area until the warehouse moves them to a pick location; only then are they promised to orders."""
    sup = token("scm-test-inventory-acme-supervisor")
    for b in must("stock", http("GET", f"{INV}/stock-balances?facility=DC-CHI&owner=ACME-US&item={item}&status=AVAILABLE&size=100", sup))["content"]:
        if b["locationCode"] == location and b["available"] > 0:
            body = {"balanceId": b["id"], "toLocationCode": to, "quantity": b["available"], "confirm": True}
            if item == SERIAL_ITEM:
                body["serialNumbers"] = serials_at(b["id"], sup)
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
    if sys.argv[1:2] == ["--dock"] and len(sys.argv) == 4:
        print(dock(sys.argv[2], [("COLA-330-CAN", 1, 0.65)], float(sys.argv[3]), COLUMBUS), box_of(sys.argv[2]))
        sys.exit(0)
    if len(sys.argv) < 2 or (len(sys.argv) - 2) % 3:
        sys.exit(__doc__)
    a = sys.argv[2:] or ["COLA-330-CAN", "10", "0.65"]
    t = time.time()
    print(sys.argv[1], "shipped:", ship(sys.argv[1], [(a[i], float(a[i + 1]), float(a[i + 2])) for i in range(0, len(a), 3)]), f"{time.time() - t:.0f} s")
