#!/usr/bin/env python3
"""Truck loads from the plan to the paid invoice, with everything that must be refused on the way (about a minute).

    python3 tools/api-testing/test-transport.py

Needs order-management, warehouse-outbound, inventory, carrier-master, enterprise and shipping. Makes eight small orders at DC-CHI, which really ship.
 1. what cannot go on one load; two planners who take the same shipments at the same moment: one wins
 2. prices from the contract, offer, declined, withdrawn, accepted; the parcel steps refuse a shipment on a load
 3. loading by scan, departure, and what the warehouse and order management know of it
 4. a delay, a delivery in two stops with damaged and refused packages, the days for returns
 5. the carrier's invoice: above the price, the same one twice, disputed, corrected, approved
 6. a shipment left behind, a load cancelled; both shipments go out as parcels or on another load
 7. who may do what; another tenant sees nothing
Python standard library only. Exit code 1 when something is wrong.
"""
import datetime, sys, time
from concurrent.futures import ThreadPoolExecutor
from shipped_orders import COLUMBUS, OM, SHIP, TO, WO, box_of, dock
from wave_orders import http, must, token, wait

RUN, t0, failed = time.strftime("%m%d%H%M%S"), time.time(), []
COLUMBUS2 = {**COLUMBUS, "name": "Buckeye Stores East", "line1": "900 E Broad St", "postalCode": "43205"}
TODAY = datetime.date.today()


def check(what, ok, more=""):
    print(f" {'ok  ' if ok else 'FAIL'} {time.time() - t0:4.0f} s  {what}" + ("" if ok else f"   {str(more)[:500]}"), flush=True)
    if not ok:
        failed.append(what)


def refused(what, answer, status, code):
    check(f"{what}: {status} {code}", answer[0] == status and answer[1].get("errorCode") == code, answer)


T = {}


def who(name):
    if name not in T or time.time() - T[name][1] > 200:
        T[name] = token("scm-test-ship-" + name), time.time()
    return T[name][0]


def call(name, method, path, body=None, key=None):
    return http(method, SHIP + path, who(name), body, key=key)


MAN, SUP, DOCK, ADMIN, VIEW = "acme-manager", "acme-supervisor", "acme-associate", "acme-admin", "acme-viewer"


def plan(name, *ships, day=None, **more):
    return call(name, "POST", "/loads", {"shipmentNumbers": list(ships), "pickupDate": str(day or TODAY), **more})


def booked(load, ref):
    must("offer", call(MAN, "POST", f"/loads/{load}/tenders", {"carrierCode": "GLF", "serviceCode": "LTL-STD"}))
    return must("accept", call(MAN, "POST", f"/loads/{load}/tenders/{len(get(load)['tenders'])}/answer", {"accepted": True, "carrierReference": ref}))


def get(load):
    return must("load", call(VIEW, "GET", "/loads/" + load))


def status(number):
    return must("order", http("GET", f"{OM}/orders/{number}", token("scm-test-om-acme-viewer")))["status"]


N = [f"SO-TRK-{RUN}{c}" for c in "ABCDEFGH"]
A, B, C, D, E, F, G, H = N
cans = [("COLA-330-CAN", 1, 0.65)]
with ThreadPoolExecutor(4) as pool:
    todo = {A: (450, COLUMBUS), B: (300, COLUMBUS), C: (150, COLUMBUS2), D: (200, COLUMBUS), E: (200, COLUMBUS), F: (None, COLUMBUS), G: (20, TO),
            H: (20, {**COLUMBUS, "city": "Anchorage", "postalCode": "99501", "subdivision": "US-AK"})}
    jobs = {n: pool.submit(dock, n, cans, *v) for n, v in todo.items()}
    S = {n: j.result() for n, j in jobs.items()}
check("eight orders picked and at the dock", len(S) == 8)
w = must("waiting", call(VIEW, "GET", "/transport/waiting?size=100"))["content"]
check("they wait for transport, with weight and city", any(x["shipmentNumber"] == S[A] and float(x["weightKg"]) == 450 and x["shipTo"]["city"] == "Columbus" for x in w), w[:2])

# ---- 1
refused("a parcel of another city", plan(MAN, S[A], S[G]), 422, "DIFFERENT_DESTINATIONS")
refused("no carrier zone covers the address", plan(MAN, S[H]), 422, "NO_TRANSPORT_ZONE")
refused("a package nobody weighed", plan(MAN, S[F]), 422, "PACKAGE_NOT_WEIGHED")
refused("an unknown shipment", plan(MAN, "SH-NO-SUCH"), 404, "RESOURCE_NOT_FOUND")
refused("a pick-up day in the past", plan(MAN, S[A], day=TODAY - datetime.timedelta(days=3)), 422, "PICKUP_IN_THE_PAST")
check("no shipment named: 400", plan(MAN)[0] == 400)
check("nothing was planned by these", all(x["shipmentNumber"] in [y["shipmentNumber"] for y in must("w", call(VIEW, "GET", "/transport/waiting?size=100"))["content"]] for x in [{"shipmentNumber": S[A]}]))
who(ADMIN)
with ThreadPoolExecutor(2) as pool:
    a, b = pool.submit(plan, MAN, S[A], S[B], S[C]), pool.submit(plan, ADMIN, S[C], S[B], S[A])
    a, b = a.result(), b.result()
check("two planners at the same moment: one load, one refusal", sorted([a[0], b[0]]) == [201, 409] and (b if b[0] == 409 else a)[1].get("errorCode") == "ON_A_LOAD", (a, b))
L = (a if a[0] == 201 else b)[1]
load = L["loadNumber"]
check("one load, two stops, 900 kg", L["status"] == "PLANNED" and len(L["stops"]) == 2 and float(L["weightKg"]) == 900 and L["destinationZone"] == "Z-COLUMBUS", L)
key = "trk-same-" + RUN
x, y = (call(MAN, "POST", "/loads", {"shipmentNumbers": [S[D], S[E]], "pickupDate": str(TODAY)}, key=key) for _ in range(2))
check("the same request again gives the same load", x[0] in (200, 201) and y[0] in (200, 201) and x[1]["loadNumber"] == y[1]["loadNumber"], (x, y))
load2 = x[1]["loadNumber"]

# ---- 2
q = must("quotes", call(VIEW, "GET", f"/loads/{load}/quotes"))
glf = next(o for o in q if o["carrierCode"] == "GLF" and o["serviceCode"] == "LTL-STD")
check("prices: no parcel service among them, LTL costs 279.00", glf["eligible"] and float(glf["total"]) == 279 and all(o["mode"] != "PARCEL" for o in q), q)
bad = next(o for o in q if not o["eligible"])
refused(f"a carrier that cannot ({bad['carrierCode']})", call(MAN, "POST", f"/loads/{load}/tenders", {"carrierCode": bad["carrierCode"], "serviceCode": bad["serviceCode"]}), 422, "CARRIER_NOT_ELIGIBLE")
refused("a carrier that is not on the lane", call(MAN, "POST", f"/loads/{load}/tenders", {"carrierCode": "NOBODY", "serviceCode": "X"}), 422, "CARRIER_NOT_OFFERED")
refused("loading before a carrier is booked", call(DOCK, "POST", f"/loads/{load}/packages", {"packageCode": box_of(A)}), 409, "INVALID_TRANSITION")
offer = lambda: call(MAN, "POST", f"/loads/{load}/tenders", {"carrierCode": "GLF", "serviceCode": "LTL-STD"})
v = must("offer", offer())
check("offered at the contract price", v["status"] == "TENDERED" and float(v["tenders"][0]["price"]) == 279, v["tenders"])
refused("a second offer while one is open", offer(), 409, "INVALID_TRANSITION")
refused("declined without a reason", call(MAN, "POST", f"/loads/{load}/tenders/1/answer", {"accepted": False}), 422, "REASON_REQUIRED")
v = must("declined", call(MAN, "POST", f"/loads/{load}/tenders/1/answer", {"accepted": False, "reason": "no truck free"}))
check("declined: planned again", v["status"] == "PLANNED" and v["tenders"][0]["status"] == "DECLINED" and v["carrierCode"] is None, v)
must("offer", offer())
v = must("withdrawn", call(MAN, "POST", f"/loads/{load}/tenders/2/withdraw", {"comment": "wrong day"}))
check("taken back: planned again", v["status"] == "PLANNED" and v["tenders"][1]["status"] == "WITHDRAWN", v["tenders"])
must("offer", offer())
refused("accepted without the carrier's reference", call(MAN, "POST", f"/loads/{load}/tenders/3/answer", {"accepted": True}), 422, "CARRIER_REFERENCE_REQUIRED")
with ThreadPoolExecutor(2) as pool:
    yes = pool.submit(call, MAN, "POST", f"/loads/{load}/tenders/3/answer", {"accepted": True, "carrierReference": "PRO-" + RUN})
    no = pool.submit(call, ADMIN, "POST", f"/loads/{load}/tenders/3/withdraw", {"comment": "late"})
    yes, no = yes.result(), no.result()
check("accepted and withdrawn at the same moment: one counts", sorted([yes[0], no[0]]) == [200, 409], (yes, no))
if yes[0] != 200:
    booked(load, "PRO-" + RUN)
v = get(load)
share = [float(s["freightShare"]) for st in v["stops"] for s in st["shipments"]]
check("booked: GLF at 279.00, shared by weight", v["status"] == "BOOKED" and float(v["agreedCost"]) == 279 and sorted(share) == [46.5, 93, 139.5], (v["status"], share))
s = must("shipment", call(VIEW, "GET", "/shipments/" + S[A]))
check("its shipment is booked as freight and names the load", (s["status"], s["mode"], s["loadNumber"], s["carrierCode"]) == ("BOOKED", "FREIGHT", load, "GLF"), s)
for what, a in {"book": call(DOCK, "POST", f"/shipments/{S[A]}/book"), "manifest": call(DOCK, "POST", f"/shipments/{S[A]}/manifest"),
                "void": call(SUP, "POST", f"/shipments/{S[A]}/void-booking", {"comment": "x"}), "choose a carrier": call(DOCK, "PUT", f"/shipments/{S[A]}/carrier", {"carrierCode": "SBX", "serviceCode": "GROUND"}),
                "weigh": call(DOCK, "POST", f"/shipments/{S[A]}/packages/{box_of(A)}/weight", {"weight": 1, "weightUom": "KG"})}.items():
    refused(f"parcel step '{what}' on a load's shipment", a, 409, "ON_A_LOAD")

# ---- 3
refused("departure with an empty truck", call(SUP, "POST", f"/loads/{load}/depart", {"trailerNumber": "T1", "sealNumber": "S1"}), 409, "PACKAGES_NOT_LOADED")
refused("a package of another load", call(DOCK, "POST", f"/loads/{load}/packages", {"packageCode": box_of(D)}), 422, "NOT_ON_THIS_LOAD")
for n in (A, B, C):
    v = must("scan", call(DOCK, "POST", f"/loads/{load}/packages", {"packageCode": box_of(n).lower()}))
check("three packages on the truck", v["status"] == "LOADING" and v["loadedCount"] == 3 == v["packageCount"], v["loadedCount"])
refused("the same package twice", call(DOCK, "POST", f"/loads/{load}/packages", {"packageCode": box_of(A)}), 409, "ALREADY_LOADED")
check("an associate does not send a truck off: 403", call(DOCK, "POST", f"/loads/{load}/depart", {"trailerNumber": "T1", "sealNumber": "S1"})[0] == 403)
v = must("depart", call(SUP, "POST", f"/loads/{load}/depart", {"trailerNumber": "TR-5521", "sealNumber": "SL-90017"}))
check("on the road", v["status"] == "IN_TRANSIT" and v["departedAt"], v["status"])
refused("cancelling a load on the road", call(MAN, "POST", f"/loads/{load}/cancel", {"comment": "x"}), 409, "INVALID_TRANSITION")
wait("the three orders are shipped", lambda: all(status(n) == "SHIPPED" for n in (A, B, C)))
check("order management: the three orders are SHIPPED", True)
ob = must("outbound", http("GET", f"{WO}/outbound-orders?q={A}", token("scm-test-wo-acme-supervisor")))["content"][0]
check("the warehouse: its outbound order is SHIPPED", ob["status"] == "SHIPPED", ob)

# ---- 4
refused("a delay without a new day", call(SUP, "POST", f"/loads/{load}/tracking", {"eventType": "DELAYED", "comment": "snow"}), 422, "NEW_DATE_REQUIRED")
late = datetime.date.fromisoformat(v["plannedDelivery"]) + datetime.timedelta(days=2)
v = must("delay", call(SUP, "POST", f"/loads/{load}/tracking", {"eventType": "DELAYED", "place": "Indianapolis", "expectedDelivery": str(late), "comment": "snow"}))
check("two days late, and found among the late ones", v["daysLate"] == 2 and load in [x["loadNumber"] for x in must("late", call(VIEW, "GET", "/loads?work=LATE&size=100"))["content"]], v["daysLate"])
stop = {x["shipmentNumber"]: st["stopNumber"] for st in v["stops"] for x in st["shipments"]}
at = lambda n, ships, **m: call(SUP, "POST", f"/loads/{load}/stops/{stop[S[n]]}/delivery", {"deliveredOn": str(TODAY), "receivedBy": "J. Miller", "shipments": ships, **m})
good = lambda n, **m: {"shipmentNumber": S[n], "received": 1, "damaged": 0, "refused": 0, **m}
refused("a shipment nobody counted", at(A, [good(A)]), 422, "SHIPMENT_NOT_COUNTED")
refused("more packages than were sent", at(A, [good(A, received=2), good(B)]), 422, "COUNT_DOES_NOT_FIT")
refused("a shipment of the other stop", at(A, [good(A), good(B), good(C)]), 422, "NOT_AT_THIS_STOP")
refused("delivered tomorrow or later", at(A, [good(A), good(B)], deliveredOn=str(TODAY + datetime.timedelta(days=3))), 422, "IMPOSSIBLE_DATE")
refused("an invoice before the delivery", call(MAN, "POST", f"/loads/{load}/invoices", {"invoiceNumber": "X", "amount": 279, "currencyCode": "USD"}), 409, "INVALID_TRANSITION")
v = must("delivery", at(A, [good(A, damaged=1), good(B, received=0, refused=1)], comment="box crushed"))
check("the first stop is signed, the truck still on the road", v["status"] == "IN_TRANSIT" and sorted(p["type"] for p in v["problems"]) == ["DAMAGED", "REFUSED"], v["problems"])
refused("the same stop again", at(A, [good(A), good(B)]), 409, "INVALID_TRANSITION")
v = must("delivery", at(C, [good(C)]))
check("the last stop: the load is delivered", v["status"] == "DELIVERED" and v["deliveredOn"] == str(TODAY), v["status"])


def fulfilled(n):
    return must("order", http("GET", f"{OM}/orders/{n}", token("scm-test-om-acme-viewer")))["fulfillments"][0]


f = wait("order management knows the delivery", lambda: (lambda x: x if x["deliveredOn"] else None)(fulfilled(A)))
check("the order shows who signed and what was damaged", f["receivedBy"] == "J. Miller" and "1 damaged" in (f["deliveryNote"] or "") and f["deliveredOn"] == str(TODAY), f)
r = must("returnable", http("GET", f"{OM}/orders/{A}/returnable", token("scm-test-om-acme-agent")))["lines"][0]
until, ships = (datetime.datetime.fromisoformat(r[k].replace("Z", "+00:00")) for k in ("returnUntil", "shippedAt"))
check("the days for returns count from the end of the day of delivery", r["deliveredOn"] == str(TODAY) and (until - ships).total_seconds() % 86400 > 0
      and until.strftime("%H:%M") == "12:00", r)

# ---- 5
inv = lambda who_, no, amount, cur="USD", l=load: call(who_, "POST", f"/loads/{l}/invoices", {"invoiceNumber": no, "amount": amount, "currencyCode": cur})
refused("an invoice in another currency", inv(MAN, "GLF-" + RUN, 279, "EUR"), 422, "WRONG_CURRENCY")
v = must("invoice", inv(MAN, "GLF-" + RUN, 310))
check("31 above the price: somebody has to decide", v["invoices"][0]["status"] == "TO_DECIDE" and float(v["invoices"][0]["difference"]) == 31, v["invoices"])
refused("a second invoice", inv(MAN, "GLF2-" + RUN, 279), 409, "INVOICE_EXISTS")
check("the manager who made the deal may not decide: 403", call(MAN, "POST", f"/loads/{load}/invoices/GLF-{RUN}/approve", {"comment": "fine"})[0] == 403)
refused("a dispute without a reason", call(ADMIN, "POST", f"/loads/{load}/invoices/GLF-{RUN}/dispute"), 422, "COMMENT_REQUIRED")
v = must("dispute", call(ADMIN, "POST", f"/loads/{load}/invoices/GLF-{RUN}/dispute", {"comment": "no surcharge was agreed"}))
check("disputed", v["invoices"][0]["status"] == "DISPUTED")
refused("the disputed number again", inv(MAN, "glf-" + RUN, 279), 409, "INVOICE_USED")
v = must("corrected", inv(MAN, f"GLF-{RUN}-C", 279))
check("the corrected one waits, because the problems are open", v["invoices"][1]["status"] == "TO_DECIDE" and v["status"] == "DELIVERED", v["invoices"])
v = must("approve", call(ADMIN, "POST", f"/loads/{load}/invoices/GLF-{RUN}-C/approve", {"comment": "claim follows"}))
check("approved, but not closed while problems are open", v["status"] == "DELIVERED" and v["invoices"][1]["status"] == "APPROVED", v["status"])
refused("settled without saying how", call(SUP, "POST", f"/loads/{load}/problems/{v['problems'][0]['id']}/settle", {}), 422, "COMMENT_REQUIRED")
for p in v["problems"]:
    v = must("settle", call(SUP, "POST", f"/loads/{load}/problems/{p['id']}/settle", {"comment": "claim sent to GLF"}))
check("the last problem settled: closed", v["status"] == "CLOSED", v["status"])

# ---- 6
booked(load2, "PRO2-" + RUN)
must("scan", call(DOCK, "POST", f"/loads/{load2}/packages", {"packageCode": box_of(E)}))
refused("left behind without a reason", call(MAN, "POST", f"/loads/{load2}/shipments/{S[E]}/remove"), 422, "COMMENT_REQUIRED")
v = must("leave behind", call(MAN, "POST", f"/loads/{load2}/shipments/{S[E]}/remove", {"comment": "no room"}))
check("one shipment stays behind and is off the truck", v["shipmentCount"] == 1 and v["loadedCount"] == 0 and float(v["weightKg"]) == 200 and v["removedShipments"] == [S[E]], v["removedShipments"])
refused("the last shipment", call(MAN, "POST", f"/loads/{load2}/shipments/{S[D]}/remove", {"comment": "x"}), 409, "LAST_SHIPMENT")
e = must("shipment", call(VIEW, "GET", "/shipments/" + S[E]))
check("it is open and a parcel again", (e["status"], e["mode"], e["loadNumber"]) == ("OPEN", "PARCEL", None), e)
v = must("cancel", call(MAN, "POST", f"/loads/{load2}/cancel", {"comment": "customer waits"}))
d = must("shipment", call(VIEW, "GET", "/shipments/" + S[D]))
check("the load is cancelled, its shipment waits again", v["status"] == "CANCELLED" and (d["status"], d["mode"]) == ("OPEN", "PARCEL"), d)
v = must("plan", plan(MAN, S[D], S[E]))
load3 = v["loadNumber"]
booked(load3, "PRO3-" + RUN)
for n in (D, E):
    must("scan", call(DOCK, "POST", f"/loads/{load3}/packages", {"packageCode": box_of(n)}))
must("depart", call(SUP, "POST", f"/loads/{load3}/depart", {"trailerNumber": "TR-1", "sealNumber": "SL-1"}))
v = must("delivery", call(SUP, "POST", f"/loads/{load3}/stops/1/delivery", {"deliveredOn": str(TODAY), "receivedBy": "A. Cole", "shipments": [good(D), good(E)]}))
over = round(float(v["agreedCost"]) * 1.02, 2)
v = must("invoice", inv(MAN, f"GLF3-{RUN}", over, l=load3))
check("on another load: delivered in order, invoice 2 % above, approved by itself, closed", v["status"] == "CLOSED" and v["invoices"][0]["status"] == "APPROVED", v["invoices"])

# ---- 7
check("another tenant does not see the load: 404", call("globex-manager", "GET", "/loads/" + load)[0] == 404)
check("another tenant cannot plan the shipment: 404", plan("globex-manager", S[F])[0] == 404)
check("a viewer does not plan: 403", plan(VIEW, S[F])[0] == 403)
check("an associate does not plan: 403", plan(DOCK, S[F])[0] == 403)
h = [x["reason"] for x in get(load)["history"]]
check("the history tells everything", h[0] == "PLANNED" and h[-1] == "CLOSED" and h.count("TENDERED") in (3, 4) and "DEPARTED" in h, h)
b = must("dashboard", call(VIEW, "GET", "/transport/dashboard"))
check("the dashboard counts", b["loads"]["CLOSED"] >= 2, b)
# what is left goes out as parcels, so that nothing waits after the test
for n in (F, G, H):
    url = f"/shipments/{S[n]}"
    must("carrier", call(DOCK, "PUT", url + "/carrier", {"carrierCode": "SBX", "serviceCode": "GROUND"}))
    must("weight", call(DOCK, "POST", f"{url}/packages/{box_of(n)}/weight", {"weight": 5, "weightUom": "KG"}))
    must("book", call(DOCK, "POST", url + "/book"))
    m = must("manifest", call(DOCK, "POST", url + "/manifest"))["manifestNumber"]
must("close", call(SUP, "POST", f"/manifests/{m}/close", {"comment": "test"}))
wait("the parcels are shipped", lambda: all(status(n) == "SHIPPED" for n in (F, G, H)))
check("the other three went out as parcels", True)
print(f"\n{'ALL OK' if not failed else str(len(failed)) + ' FAILED: ' + '; '.join(failed)}  ({time.time() - t0:.0f} s, run {RUN}, loads {load} {load2} {load3})")
sys.exit(1 if failed else 0)
