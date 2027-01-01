#!/usr/bin/env python3
"""Customer returns from the shipped order to the refund, against the running services (about a minute and a half).

    python3 tools/api-testing/test-returns.py            needs reference, enterprise, item, warehouse, customer, carrier, inventory,
                                                         order-management, warehouse-outbound and shipping

It ships four real orders from DC-CHI and returns them: inside and outside the policy, in parts, refused by inventory and corrected,
moved before grading, scrapped, eight requests at once. It checks the stock in inventory after each step and every refund to the cent.
Nearly everything goes back on sale; 1 can and 2 cloths are scrapped and some go to repair or the vendor. Exit code 1 when something is wrong.
Python standard library only.
"""
import sys, time, uuid
from concurrent.futures import ThreadPoolExecutor
from shipped_orders import INV, OM, put_away, ship_all
from wave_orders import ENV, http, must, token, wait

RUN, t0, failed = time.strftime("%m%d%H%M%S"), time.time(), []
QA, QA2 = "WH-CHI-QA-QA-01", "WH-CHI-RCV-RCV-01"
COLA, CLOTH, BANK = "COLA-330-CAN", "CLOTH-MICROFIBER-3PK", "POWERBANK-10K"


def check(what, ok, more=""):
    print(f" {'ok  ' if ok else 'FAIL'} {time.time() - t0:4.0f} s  {what}" + ("" if ok else f"   {more}"), flush=True)
    if not ok:
        failed.append(what)


def refused(what, answer, status, code):
    s, j = answer
    check(f"refused: {what}", s == status and (code is None or j.get("errorCode") == code), (s, str(j)[:300]))


class T:
    """Tokens live five minutes, longer than this test."""
    pass


for name, client in {"agent": "om-acme-agent", "orders": "om-acme-orders", "orders2": "om-acme-orders2", "finance": "om-acme-finance", "assoc": "om-acme-associate",
                     "admin": "om-acme-admin", "viewer": "om-acme-viewer", "globex": "om-globex-orders"}.items():
    setattr(T, name, token("scm-test-" + client))


def post(path, who, body=None, key=None):
    return http("POST", OM + path, who, {} if body is None else body, key=key or "ret-" + uuid.uuid4().hex)


def ret(rma):
    return must("return", http("GET", f"{OM}/returns/{rma}", T.viewer))


def stock(item, status):
    who, n, page = T.inv, 0, 0
    while True:
        j = must("stock", http("GET", f"{INV}/stock-balances?facility=DC-CHI&owner=ACME-US&item={item}&status={status}&size=100&page={page}", who))
        n += sum(float(b["onHand"]) for b in j["content"])
        page += 1
        if page >= j["totalPages"]:
            return n


def arrivals(r, status=None):
    return [a for x in r["receipts"] for a in x["lines"] if status is None or a["status"] == status]


def grade(rma, arrival, qty, g, what, who=None, **more):
    return post(f"/returns/{rma}/grades", who or T.admin, {"receiptLineId": arrival["receiptLineId"], "quantity": qty, "grade": g, "disposition": what, **more})


def request(order, lines, who=None, key=None, **more):
    return post("/returns", who or T.agent, {"orderNumber": order, "lines": [{"orderLineNumber": n, "quantity": q, "reasonCode": r} for n, q, r in lines], **more}, key)


def receive(rma, lines, who=None):
    return post(f"/returns/{rma}/receipts", who or T.assoc, {"lines": [{"lineNumber": l[0], "quantity": l[1], "locationCode": l[2], **(l[3] if len(l) > 3 else {})} for l in lines]})


T.inv = token("scm-test-inventory-acme-viewer")
A, B, C, D = (f"SO-RET-{RUN}{x}" for x in "ABCD")
picked = ship_all({A: ([(COLA, 10, 0.65), (CLOTH, 4, 12.5), (BANK, 1, 40)], dict(discountTotal=6.5, taxTotal=9, freightTotal=10)),
                   B: ([(CLOTH, 50, 12.5)], dict(taxTotal=50)), C: ([(CLOTH, 12, 10)], {}), D: ([(CLOTH, 5, 10)], {}, "B2B")})
LOT, SN = picked[A][COLA][0][0], picked[A][BANK][0][1]
check("four orders shipped from DC-CHI", True)

# ------------------------------------------------------------------ 1 inside the policy
j = must("returnable", http("GET", f"{OM}/orders/{A}/returnable", T.viewer))
check("everything shipped can come back, under policy STANDARD and the customer's own terms", [l["returnable"] for l in j["lines"]] == [10, 4, 1] and j["policy"]["code"] == "STANDARD"
      and j["policy"]["customerPolicyCode"] == "STANDARD_30", j)
refused("more than shipped", request(A, [(1, 11, "DAMAGED")]), 422, "MORE_THAN_RETURNABLE")
refused("a line the order does not have", request(A, [(9, 1, "DAMAGED")]), 422, "UNKNOWN_ORDER_LINE")
refused("a reason nobody knows", request(A, [(1, 1, "BORED")]), 422, "UNKNOWN_RETURN_REASON")
refused("the same line twice", request(A, [(1, 1, "DAMAGED"), (1, 1, "DAMAGED")]), 422, "DUPLICATE_LINE")
refused("a quantity of zero", request(A, [(1, 0, "DAMAGED")]), 400, "VALIDATION_FAILED")
refused("a viewer asks for a return", request(A, [(1, 1, "DAMAGED")], T.viewer), 403, None)
refused("a warehouse associate asks for a return", request(A, [(1, 1, "DAMAGED")], T.assoc), 403, "RETURN_REQUEST_ROLE_REQUIRED")
refused("another tenant returns this order", request(A, [(1, 1, "DAMAGED")], T.globex), 404, None)
refused("an unknown facility", request(A, [(1, 1, "DAMAGED")], facilityCode="DC-NOPE"), 422, "INVALID_REFERENCE")
key = "ret-a-" + RUN
want = [(1, 4, "DAMAGED"), (2, 2, "NO_LONGER_NEEDED"), (3, 1, "DEFECTIVE")]
s, r = request(A, want, key=key, carrierCode="UPS", trackingNumber="1Z" + RUN)
check("customer service asks for the return: the policy authorizes it", s == 201 and r["status"] == "AUTHORIZED" and r["decisions"][0]["by"] == "policy STANDARD", (s, str(r)[:300]))
RA = r["rmaNumber"]
s, again = request(A, want, key=key, carrierCode="UPS", trackingNumber="1Z" + RUN)
check("the same request again is the same return", s == 200 and again["rmaNumber"] == RA)
refused("the same key for another request", request(A, want[:1], key=key), 422, "IDEMPOTENCY_KEY_REUSED")
check("found by its tracking number", [x["rmaNumber"] for x in must("list", http("GET", f"{OM}/returns?q=1z{RUN}", T.viewer))["content"]] == [RA])
refused("approve what is authorized", post(f"/returns/{RA}/approve", T.orders), 409, "RETURN_NOT_REQUESTED")
check("the dock is shown the lot that left", must("lots", http("GET", f"{OM}/returns/{RA}/shipped-lots", T.viewer)) == {"1": [LOT]})
refused("another tenant reads its lots", http("GET", f"{OM}/returns/{RA}/shipped-lots", T.globex), 404, None)
refused("another tenant reads the return", http("GET", f"{OM}/returns/{RA}", T.globex), 404, None)
refused("customer service receives goods", receive(RA, [(2, 1, QA)], T.agent), 403, "RETURN_RECEIVE_ROLE_REQUIRED")
refused("a lot item without its lot", receive(RA, [(1, 4, QA)]), 422, "LOT_REQUIRED")
refused("a serial item without its serial number", receive(RA, [(3, 1, QA)]), 422, "SERIALS_REQUIRED")
refused("a serial number that did not leave on this order", receive(RA, [(3, 1, QA, {"serialNumbers": ["PB-NOPE"]})]), 422, "SERIAL_NOT_SHIPPED")
refused("a lot for an item without lots", receive(RA, [(2, 2, QA, {"lotCode": "X"})]), 422, "ITEM_NOT_LOT_CONTROLLED")
refused("more than authorized arrives", receive(RA, [(2, 3, QA)]), 422, "MORE_THAN_AUTHORIZED")
before = {(i, st): stock(i, st) for i in (COLA, CLOTH, BANK) for st in ("RETURNED", "AVAILABLE")}
s, r = receive(RA, [(1, 4, QA, {"lotCode": LOT}), (2, 2, QA), (3, 1, QA, {"serialNumbers": SN})])
check("the dock receives all three lines; inventory has them", s == 201 and r["status"] == "RECEIVED" and len(arrivals(r, "IN_STOCK")) == 3, (s, [c["lastError"] for c in r.get("inventoryCommands", [])]))
check("they stand in status RETURNED, nothing became sellable", all(stock(i, "RETURNED") - before[i, "RETURNED"] == q and stock(i, "AVAILABLE") == before[i, "AVAILABLE"] for i, q in ((COLA, 4), (CLOTH, 2), (BANK, 1))))
a = {x["itemCode"]: x for x in arrivals(r)}
refused("cancel what arrived", post(f"/returns/{RA}/cancel", T.agent, {"comment": "x"}), 409, "RETURN_NOT_CANCELLABLE")
refused("an associate grades", grade(RA, a[COLA], 1, "A", "RESTOCK", T.assoc), 403, "RETURN_GRADE_ROLE_REQUIRED")
refused("damaged goods go back on sale", grade(RA, a[COLA], 1, "C", "RESTOCK"), 422, "GRADE_NOT_SELLABLE")
refused("scrap without saying how", grade(RA, a[COLA], 1, "D", "SCRAP"), 422, "DISPOSAL_METHOD_REQUIRED")
refused("more graded than arrived", grade(RA, a[COLA], 5, "A", "RESTOCK"), 422, "MORE_THAN_RECEIVED")
must("grade", grade(RA, a[COLA], 3, "A", "RESTOCK"))
s, r = grade(RA, a[COLA], 1, "D", "SCRAP", disposalMethod="RECYCLE", evidence="DOC-" + RUN, comment="crushed")
check("3 cans restocked, 1 scrapped", s == 201 and [d["status"] for d in arrivals(r)[0]["dispositions"]] == ["DONE", "DONE"], str(r)[:300])
refused("graded twice", grade(RA, a[COLA], 1, "A", "RESTOCK"), 409, "ARRIVAL_NOT_IN_STOCK")
check("no refund before everything is graded", r["refunds"] == [])
must("grade", grade(RA, a[CLOTH], 2, "B", "RESTOCK"))
s, r = grade(RA, a[BANK], 1, "A", "RESTOCK")
check("inventory: all but the scrapped can is for sale again", [stock(i, "AVAILABLE") - before[i, "AVAILABLE"] for i in (COLA, CLOTH, BANK)] == [3, 2, 1]
      and all(stock(i, "RETURNED") == before[i, "RETURNED"] for i in (COLA, CLOTH, BANK)))
# 96.50 less 6.50 discount = 90: cola 6.06, cloth 46.63, bank 37.31; tax 9: .61 4.66 3.73; freight 10: .67 5.18 4.15; 4 of 10 cans, 2 of 4 cloths
f = r["refunds"][0]
lines = [(l["goods"], l["tax"], l["freight"], l["fee"]) for l in f["lines"]]
check("refund to the cent: share of discount and tax; freight only where we are at fault", lines == [(2.42, 0.24, 0.27, 0), (23.32, 2.33, 0, 0), (37.31, 3.73, 4.15, 0)] and f["calculated"] == 73.77, (lines, f["calculated"]))
pay = f"/refunds/{f['refundNumber']}/approve"
refused("customer service pays a refund", post(pay, T.agent), 403, "REFUND_APPROVE_ROLE_REQUIRED")
refused("more than worked out", post(pay, T.finance, {"amount": 73.78}), 422, "REFUND_TOO_HIGH")
refused("less without a reason", post(pay, T.finance, {"amount": 70}), 422, "COMMENT_REQUIRED")
refused("a fraction of a cent", post(pay, T.finance, {"amount": 70.001, "comment": "x"}), 422, "INVALID_AMOUNT")
s, r = post(pay, T.finance)
check("finance pays: the return closes itself", s == 200 and r["status"] == "CLOSED" and r["refunded"] == 73.77 and r["refunds"][0]["paymentReference"].startswith("SIM-"), str(r)[:300])
refused("paid twice", post(pay, T.orders), 409, "REFUND_DECIDED")
j = must("returnable", http("GET", f"{OM}/orders/{A}/returnable", T.viewer))
check("the order knows what came back", [l["returnable"] for l in j["lines"]] == [6, 2, 0])

# the rest of the order: together never more than the customer paid
r = must("rest", request(A, [(1, 6, "DAMAGED"), (2, 2, "DAMAGED")]))
r = must("arrive", receive(r["rmaNumber"], [(1, 6, QA, {"lotCode": LOT}), (2, 2, QA)]))
for x in arrivals(r):
    r = must("grade", grade(r["rmaNumber"], x, x["toGrade"], "A", "RESTOCK"))
f = r["refunds"][0]
paid = [sum(x) for x in zip(*[[l["goods"] + l["tax"]] for l in f["lines"]])][0] + 2.42 + .24 + 23.32 + 2.33 + 37.31 + 3.73
check("all refunds of goods and tax add up to what the customer paid", round(paid, 2) == 99.0, paid)
refused("reject a refund without a reason", post(f"/refunds/{f['refundNumber']}/reject", T.orders, {}), 400, "VALIDATION_FAILED")
s, r = post(f"/refunds/{f['refundNumber']}/reject", T.orders, {"comment": "already credited by phone"})
check("a refund can be rejected; the return closes with nothing paid", s == 200 and r["status"] == "CLOSED" and r["refunded"] == 0)

# ------------------------------------------------------------------ 2 outside the policy, in parts
s, r = request(B, [(1, 50, "REFUSED")], T.orders)
RB = r["rmaNumber"]
check("675 USD is above the limit: an order manager has to decide", r["status"] == "REQUESTED" and r["lines"][0]["eligibilityReason"] == "ABOVE_LIMIT", str(r)[:300])
refused("receive before it is approved", receive(RB, [(1, 1, QA)]), 409, "RETURN_NOT_RECEIVABLE")
refused("the requester approves", post(f"/returns/{RB}/approve", T.orders), 403, "FOUR_EYES")
refused("customer service approves", post(f"/returns/{RB}/approve", T.agent), 403, "RETURN_APPROVE_ROLE_REQUIRED")
check("it stands in the work list", RB in [x["rmaNumber"] for x in must("list", http("GET", f"{OM}/returns?work=APPROVE&size=100", T.viewer))["content"]])
r = must("reject", post(f"/returns/{RB}/reject", T.orders2, {"comment": "sold as final"}))
check("another order manager rejects it, and the goods can be returned again", r["status"] == "REJECTED"
      and must("returnable", http("GET", f"{OM}/orders/{B}/returnable", T.viewer))["lines"][0]["returnable"] == 50)
r = must("small", request(B, [(1, 30, "NO_LONGER_NEEDED")]))
RB = r["rmaNumber"]
r2 = must("next", request(B, [(1, 10, "NO_LONGER_NEEDED")]))
check("splitting a return does not get around the limit", r["status"] == "AUTHORIZED" and r2["status"] == "REQUESTED", (r["status"], r2["status"]))
must("cancel", post(f"/returns/{r2['rmaNumber']}/cancel", T.agent, {"comment": "customer keeps them"}))
r = must("part", receive(RB, [(1, 20, QA)]))
check("20 of 30 arrived", r["status"] == "RECEIVING" and r["lines"][0]["expected"] == 10)
r = must("repair", grade(RB, arrivals(r)[0], 20, "C", "REPAIR"))
r = must("pay", post(f"/refunds/{r['refunds'][0]['refundNumber']}/approve", T.finance, {"amount": 200, "comment": "worn"}))
check("the first part is refunded (less, with a reason) while the rest is on its way", r["status"] == "RECEIVING" and r["refunded"] == 200)
refused("the warehouse closes it short", post(f"/returns/{RB}/finish", T.assoc, {"comment": "x"}), 403, "RETURN_APPROVE_ROLE_REQUIRED")
r = must("finish", post(f"/returns/{RB}/finish", T.orders, {"comment": "customer keeps 10"}))
check("nothing more is coming: closed", r["status"] == "CLOSED")
check("the 10 that never came can be returned again", must("returnable", http("GET", f"{OM}/orders/{B}/returnable", T.viewer))["lines"][0]["returnable"] == 30)

# ------------------------------------------------------------------ 3 inventory refuses, goods move, scrap needs two people
RC = must("request", request(C, [(1, 12, "WRONG_ITEM")]))["rmaNumber"]
r = must("bad place", receive(RC, [(1, 5, "NO-SUCH-PLACE")]))
x = arrivals(r, "FAILED")
check("inventory refuses an unknown location; the reason is shown", len(x) == 1 and r["failed"] and "NO-SUCH-PLACE" in r["inventoryCommands"][0]["lastError"], str(r["inventoryCommands"])[:300])
refused("grade what is not in stock", grade(RC, x[0], 1, "A", "RESTOCK"), 409, "ARRIVAL_NOT_IN_STOCK")
r = must("withdraw", post(f"/returns/{RC}/arrivals/{x[0]['receiptLineId']}/withdraw", T.assoc, {"comment": "typed the wrong line"}))
check("a wrong entry is taken back", r["status"] == "AUTHORIZED" and r["lines"][0]["received"] == 0)
r = must("bad place", receive(RC, [(1, 12, "NO-SUCH-PLACE")], T.admin))
r = must("correct", post(f"/returns/{RC}/arrivals/{arrivals(r, 'FAILED')[0]['receiptLineId']}/correct", T.assoc, {"locationCode": QA}))
x = arrivals(r, "IN_STOCK")
check("or corrected: inventory has the 12 cloths", len(x) == 1 and not r["failed"] and r["status"] == "RECEIVED", str(r["inventoryCommands"])[:400])
refused("who received the goods scraps them", grade(RC, x[0], 2, "D", "SCRAP", disposalMethod="DESTROY"), 403, "FOUR_EYES")
bal = x[0]["inventoryBalanceId"]
inv = token("scm-test-inventory-acme-supervisor")
h = must("hold", http("POST", INV + "/holds", inv, {"balanceId": bal, "quantity": must("b", http("GET", f"{INV}/stock-balances/{bal}", inv))["available"], "holdType": "INVESTIGATION", "reasonCode": "CHECK"}))
r = must("grade", grade(RC, x[0], 4, "A", "RESTOCK"))
check("inventory has them on hold and refuses: shown, not lost", r["failed"] and arrivals(r)[-1]["dispositions"][0]["status"] == "FAILED", str(r["inventoryCommands"])[:300])
did = arrivals(r)[-1]["dispositions"][0]["dispositionId"]
must("lift", http("POST", f"{INV}/holds/{h['holdNumber']}/release", inv, {"reasonCode": "CHECK"}))
r = must("decide again", post(f"/returns/{RC}/dispositions/{did}/change", T.admin, {"disposition": "RETURN_TO_VENDOR"}))
d = arrivals(r)[-1]["dispositions"]
check("decided again: back to the vendor instead", [z["status"] for z in d] == ["REPLACED", "DONE"] and not r["failed"], d)
b = must("b", http("GET", f"{INV}/stock-balances/{bal}", inv))
m = http("POST", INV + "/movements", inv, {"balanceId": bal, "toLocationCode": QA2, "quantity": b["available"], "confirm": True})
moved = must("moved", m)
if moved.get("status") == "OPEN":
    must("confirm", http("POST", f"{INV}/movements/{moved['movementNumber']}/confirm", inv, {"quantity": b["available"]}))
r = must("grade", grade(RC, x[0], 8, "B", "RESTOCK"))
check("goods moved before grading are found", not r["failed"] and arrivals(r)[-1]["dispositions"][-1]["status"] == "DONE", str(r["inventoryCommands"][-1])[:400])
refused("the requester of a return decides about its refund", post(f"/refunds/{r['refunds'][0]['refundNumber']}/approve", T.agent), 403, None)
r = must("pay", post(f"/refunds/{r['refunds'][0]['refundNumber']}/approve", T.orders))
check("paid and closed; history complete", r["status"] == "CLOSED" and r["refunded"] == 120 and [z["to"] for z in r["history"]][-2:] == ["RECEIVED", "CLOSED"], [z["to"] for z in r["history"]])

# ------------------------------------------------------------------ 4 at once; another channel's policy
key = "ret-d-" + RUN
with ThreadPoolExecutor(8) as pool:
    same = [f.result() for f in [pool.submit(request, D, [(1, 1, "REFUSED")], None, key) for _ in range(8)]]
check("one request sent eight times at once: one return", len({j["rmaNumber"] for s, j in same if s in (200, 201)}) == 1 and all(s in (200, 201, 409) for s, _ in same), [s for s, _ in same])
with ThreadPoolExecutor(8) as pool:
    race = [f.result() for f in [pool.submit(request, D, [(1, 3, "REFUSED")]) for _ in range(8)]]
won = [j for s, j in race if s == 201]
check("eight people return 3 of the 4 left at once: one of them may", len(won) == 1 and all(j.get("errorCode") == "MORE_THAN_RETURNABLE" for s, j in race if s != 201), [(s, j.get("errorCode")) for s, j in race])
RD = won[0]["rmaNumber"]
check("the B2B channel has its own policy; the customer's 30 days win over its 14", [won[0]["policy"][k] for k in ("code", "restockingFeePct", "customerPolicyCode", "returnDays")] == ["B2B", 15, "STANDARD_30", 30], won[0]["policy"])
with ThreadPoolExecutor(6) as pool:
    got = [f.result() for f in [pool.submit(receive, RD, [(1, 2, QA)]) for _ in range(6)]]
check("six docks receive 2 of 3 at once: one of them may", [s for s, _ in got].count(201) == 1, [(s, j.get("errorCode")) for s, j in got])
must("rest", receive(RD, [(1, 1, QA)]))
r = ret(RD)
with ThreadPoolExecutor(6) as pool:
    got = [f.result() for f in [pool.submit(grade, RD, arrivals(r)[0], 2, "D", "SCRAP", None, disposalMethod="DONATE") for _ in range(6)]]
check("six people grade the same 2 at once: one of them may", [s for s, _ in got].count(201) == 1, [(s, j.get("errorCode")) for s, j in got])
r = must("grade", grade(RD, arrivals(r)[1], 1, "A", "RESTOCK"))
fee = [(l["goods"], l["fee"]) for f in r["refunds"] for l in f["lines"]]
check("the restocking fee of 15 % is kept", sorted(fee) == [(10, 1.5), (20, 3)], fee)
with ThreadPoolExecutor(6) as pool:
    n = r["refunds"][0]["refundNumber"]
    got = [f.result() for f in [pool.submit(post, f"/refunds/{n}/approve", T.finance) for _ in range(6)]]
check("six people pay one refund at once: paid once", [s for s, _ in got].count(200) == 1, [(s, j.get("errorCode")) for s, j in got])
r = must("pay", post(f"/refunds/{r['refunds'][1]['refundNumber']}/approve", T.finance))
check("closed", r["status"] == "CLOSED" and r["refunded"] == 25.5, (r["status"], r["refunded"]))
must("cancel the other", post(f"/returns/{next(j['rmaNumber'] for s, j in same if s in (200, 201))}/cancel", T.agent, {"comment": "end of a test"}))

for i, where in ((COLA, QA), (CLOTH, QA), (CLOTH, QA2), (BANK, QA)):
    put_away(i, where)
check("everything fit for sale is put away to a pick location", all(b["locationCode"] != QA for i in (CLOTH, BANK) for b in must("stock", http("GET", f"{INV}/stock-balances?facility=DC-CHI&item={i}&status=AVAILABLE", T.inv))["content"]))

# ------------------------------------------------------------------ 5 the trusted path into inventory stays narrow
ACME = "7c9e6679-7425-40de-944b-e07fc1f90ae7"
import json, urllib.error, urllib.request


def trusted(client, secret, path, body):
    q = urllib.request.Request(INV + path, json.dumps(body).encode(), {"Authorization": "Bearer " + token(client, secret), "Content-Type": "application/json",
                                                                    "Idempotency-Key": uuid.uuid4().hex, "X-Tenant-Id": ACME, "X-On-Behalf-Of": "test"})
    try:
        return urllib.request.urlopen(q).status, {}
    except urllib.error.HTTPError as e:
        return e.code, json.loads(e.read() or b"{}")


free = next(b for b in must("stock", http("GET", f"{INV}/stock-balances?facility=DC-CHI&item={CLOTH}&status=AVAILABLE", T.inv))["content"] if b["available"] >= 1)["id"]
om = ("scm-order-management-service", next(k for k in ENV if k.startswith("SCM_ORDER_MANAGEMENT_") and "SERVICE" in k and k.endswith("SECRET")))
inb = ("scm-inbound-service", next(k for k in ENV if k.startswith("SCM_INBOUND_") and "SERVICE" in k and k.endswith("SECRET")))
refused("order-management regrades stock that was not returned", trusted(*om, "/status-changes", {"balanceId": free, "toStatusCode": "DAMAGED", "quantity": 1, "reasonCode": "X"}), 403, "INTEGRATION_NOT_ALLOWED")
refused("order-management scraps stock that was not returned", trusted(*om, "/returned-stock/scrap", {"balanceId": free, "quantity": 1}), 403, "INTEGRATION_NOT_ALLOWED")
refused("another trusted service scraps returned goods", trusted(*inb, "/returned-stock/scrap", {"balanceId": bal, "quantity": 1}), 403, "INTEGRATION_NOT_ALLOWED")
refused("a person scraps past the return", http("POST", INV + "/returned-stock/scrap", inv, {"balanceId": bal, "quantity": 1}), 403, "RETURNS_ONLY")

print(f"\n{len(failed)} wrong" if failed else "\nAll right", f"({time.time() - t0:.0f} s)")
sys.exit(1 if failed else 0)
