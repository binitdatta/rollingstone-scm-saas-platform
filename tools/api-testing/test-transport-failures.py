#!/usr/bin/env python3
"""Truck loads when something is down (about a minute and a half).

    python3 tools/api-testing/test-transport-failures.py

It STOPS AND STARTS carrier-master-service, enterprise-service and order-management-service with tools/scm-services.sh: run it on a development machine only.
 1. carrier-master down: no load is planned and no price is guessed (503); what is booked can still be loaded
 2. enterprise down: carrier-master cannot say where the truck starts: no price, and the load stays as it was
 3. order-management down while the truck leaves and is delivered: it learns both by itself, once, when it is back
Python standard library only. Exit code 1 when something is wrong.
"""
import datetime, os, subprocess, sys, time
from concurrent.futures import ThreadPoolExecutor
from shipped_orders import COLUMBUS, OM, SHIP, box_of, dock
from wave_orders import ROOT, http, must, token, wait

RUN, t0, failed = time.strftime("%m%d%H%M%S"), time.time(), []
TODAY = str(datetime.date.today())


def check(what, ok, more=""):
    print(f" {'ok  ' if ok else 'FAIL'} {time.time() - t0:4.0f} s  {what}" + ("" if ok else f"   {str(more)[:500]}"), flush=True)
    if not ok:
        failed.append(what)


def services(verb, *names):
    subprocess.run([os.path.join(ROOT, "tools", "scm-services.sh"), verb, *names], check=True, stdout=subprocess.DEVNULL, env={**os.environ, "SCM_JAVA_OPTS": "-Xmx384m"})


def call(who, method, path, body=None):
    return http(method, SHIP + path, token("scm-test-ship-acme-" + who), body)


def plan(*ships):
    return call("manager", "POST", "/loads", {"shipmentNumbers": list(ships), "pickupDate": TODAY})


A, B = f"SO-TRF-{RUN}A", f"SO-TRF-{RUN}B"
with ThreadPoolExecutor(2) as pool:
    first, second = pool.map(lambda n: dock(n, [("COLA-330-CAN", 1, 0.65)], 300, COLUMBUS), (A, B))
load = must("plan", plan(first))["loadNumber"]
GLF = {"carrierCode": "GLF", "serviceCode": "LTL-STD"}
try:
    # ---- 1 and 2, one after the other
    services("stop", "enterprise")
    a = call("manager", "POST", f"/loads/{load}/tenders", GLF)
    check("enterprise down: no offer without a price: 503", a[0] == 503, a)
    check("the load is as it was", must("load", call("viewer", "GET", "/loads/" + load))["status"] == "PLANNED")
    with ThreadPoolExecutor(2) as pool:
        list(pool.map(lambda x: services(*x), (("start", "enterprise"), ("stop", "carrier"))))
    a, b = plan(second), call("viewer", "GET", f"/loads/{load}/quotes")
    check("carrier-master down: no load is planned: 503", a[0] == 503, a)
    check("and no price is shown: 503", b[0] == 503, b)
    s = must("shipment", call("viewer", "GET", "/shipments/" + second))
    check("the shipment still waits", (s["status"], s["mode"]) == ("OPEN", "PARCEL"), s)
finally:
    services("start", "enterprise", "carrier")
must("take both", call("manager", "POST", f"/loads/{load}/cancel", {"comment": "one truck for both"}))
load = must("plan", plan(first, second))["loadNumber"]
v = must("offer", call("manager", "POST", f"/loads/{load}/tenders", GLF))
check("both are back: the same steps work", v["status"] == "TENDERED", v["status"])
must("accept", call("manager", "POST", f"/loads/{load}/tenders/1/answer", {"accepted": True, "carrierReference": "PRO-F" + RUN}))
# ---- 3
time.sleep(3)
services("stop", "order-management", "carrier")
try:
    for n in (A, B):
        must("scan", call("associate", "POST", f"/loads/{load}/packages", {"packageCode": box_of(n)}))
    must("depart", call("supervisor", "POST", f"/loads/{load}/depart", {"trailerNumber": "TR-F", "sealNumber": "SL-F"}))
    v = must("deliver", call("supervisor", "POST", f"/loads/{load}/stops/1/delivery", {"deliveredOn": TODAY, "receivedBy": "N. Ortiz", "shipments": [
        {"shipmentNumber": first, "received": 1}, {"shipmentNumber": second, "received": 0}]}))
    check("carrier-master and order-management down: the truck is loaded, leaves and is delivered", v["status"] == "DELIVERED" and v["problems"][0]["type"] == "MISSING", v["status"])
finally:
    services("start", "order-management", "carrier")


def order(n):
    return must("order", http("GET", f"{OM}/orders/{n}", token("scm-test-om-acme-viewer")))


wait("order-management knows", lambda: all(order(n)["status"] == "SHIPPED" and order(n)["fulfillments"][0]["deliveredOn"] for n in (A, B)), 90)
check("order-management learned the departure and the delivery by itself", True)
f = order(B)["fulfillments"][0]
check("also what is missing", f["receivedBy"] == "N. Ortiz" and "1 missing" in (f["deliveryNote"] or ""), f)
v = must("load", call("viewer", "GET", "/loads/" + load))
must("settle", call("supervisor", "POST", f"/loads/{load}/problems/{v['problems'][0]['id']}/settle", {"comment": "claim sent"}))
v = must("invoice", call("manager", "POST", f"/loads/{load}/invoices", {"invoiceNumber": "F-" + RUN, "amount": v["agreedCost"], "currencyCode": "USD"}))
check("settled, invoiced, closed", v["status"] == "CLOSED", v["status"])
print(f"\n{'ALL OK' if not failed else str(len(failed)) + ' FAILED: ' + '; '.join(failed)}  ({time.time() - t0:.0f} s, load {load})")
sys.exit(1 if failed else 0)
