#!/usr/bin/env python3
"""Serial numbers from the pick to the return, against the running services (about a minute).

    python3 tools/api-testing/test-serial-numbers.py     needs reference, enterprise, item, warehouse, customer, carrier, inventory,
                                                         order-management, warehouse-outbound, shipping and MySQL

Seven new power banks come in and five leave on four orders from DC-CHI. Wrong scans are refused, two pickers take the same unit at once,
inventory falls silent (its process is paused for some seconds: run it on a development machine only), and an order that was released
before serial numbers were asked for is put right by a supervisor. Then units come back: only those that left on that order, each once.
Exit code 1 when something is wrong. Python standard library only.
"""
import os, signal, subprocess, sys, time, uuid
from concurrent.futures import ThreadPoolExecutor
from shipped_orders import INV, OM, PICK_AT, WO, box_of, leave, pick, put_away, serials_at, to_picking
from wave_orders import ENV, ROOT, http, must, token, wait

RUN, t0, failed = time.strftime("%m%d%H%M%S"), time.time(), []
BANK, CLOTH, QA = "POWERBANK-10K", "CLOTH-MICROFIBER-3PK", "WH-CHI-QA-QA-01"


def check(what, ok, more=""):
    print(f" {'ok  ' if ok else 'FAIL'} {time.time() - t0:4.0f} s  {what}" + ("" if ok else f"   {more}"), flush=True)
    if not ok:
        failed.append(what)


def refused(what, answer, status, code):
    s, j = answer
    check(f"refused: {what}", s == status and j.get("errorCode") == code, (s, str(j)[:300]))


def sql(text):
    return subprocess.run(["mysql", "-h127.0.0.1", "-u" + ENV["SCM_LOCAL_DB_USER"].strip("'\""), "-N", "-e", text], check=True, capture_output=True, text=True,
                          env={**os.environ, "MYSQL_PWD": ENV["SCM_LOCAL_DB_PASSWORD"].strip("'\"")}).stdout.strip()


def work(number):
    return must("work", http("GET", f"{WO}/pick-work/{number}", assoc))


def order(number):
    return must("order", http("GET", f"{OM}/orders/{number}", om))


def bank_line(number):
    return next(l for l in order(number)["lines"] if l["itemCode"] == BANK)


def split(picks):
    """(power bank pick, cloth pick), each (work number, pick line)."""
    return next(x for x in picks if x[1]["itemCode"] == BANK), next(x for x in picks if x[1]["itemCode"] == CLOTH)


assoc, assoc2, sup, om, inv = (token("scm-test-" + x) for x in ("wo-acme-associate", "wo-acme-associate2", "wo-acme-supervisor", "om-acme-orders", "inventory-acme-supervisor"))
NEW = [f"PB-{RUN}-{i}" for i in range(1, 8)]
must("new power banks", http("POST", INV + "/receipts", inv, {"facilityCode": "DC-CHI", "ownerCode": "ACME-US", "itemCode": BANK, "locationCode": PICK_AT,
     "quantity": 7, "serialNumbers": NEW, "reference": "serial number test"}))
A, B, C, D, E = (f"SO-SER-{RUN}{x}" for x in "ABCDE")

# ------------------------------------------------------------------ 1 the picker
ob, ps = to_picking(A, [(BANK, 2, 40), (CLOTH, 1, 12.5)])
(wb, bank), (wc, cloth) = split(ps)
box, bal = box_of(A), bank["balanceId"]
on_shelf = serials_at(bal)
check("the pick says which goods have serial numbers", bank["serialRequired"] and not cloth["serialRequired"] and set(NEW) <= set(on_shelf), (bank, on_shelf))
refused("no serial number", pick(wb, bank, box), 422, "SERIALS_REQUIRED")
refused("one serial number for two units", pick(wb, bank, box, serials=NEW[:1]), 422, "SERIAL_COUNT_MISMATCH")
refused("a unit that is not on this location", pick(wb, bank, box, serials=[NEW[0], "PB-NOPE"]), 422, "SERIAL_NOT_HERE")
refused("the same unit twice, once in small letters", pick(wb, bank, box, serials=[NEW[0], NEW[0].lower()]), 422, "DUPLICATE_SERIAL")
refused("half a power bank", pick(wb, bank, box, serials=NEW[:1], quantity=0.5), 422, "SERIALIZED_QUANTITY_NOT_WHOLE")
refused("a serial number for goods without one", pick(wc, cloth, box, serials=["X"]), 422, "NOT_SERIALIZED")
check("nothing wrong was counted", all(p["picked"] == 0 for p in work(wb)["pickLines"]) and serials_at(bal) == on_shelf)
key = "ser-" + uuid.uuid4().hex
s, j = pick(wb, bank, box, serials=[NEW[1].lower(), NEW[0]], key=key)
mine = [c for c in j.get("confirmations", []) if c["pickLineId"] == bank["id"]]
check("the right two are picked; the pick shows them as inventory writes them", s == 200 and sorted(mine[-1]["serialNumbers"]) == NEW[:2], (s, str(j)[:300]))


def picks_of(w, line):
    return [c for c in work(w)["confirmations"] if c["pickLineId"] == line["id"]]


wait("booked out", lambda: picks_of(wb, bank)[-1]["status"] != "PENDING_ISSUE")
check("inventory booked out exactly these two", picks_of(wb, bank)[-1]["status"] == "ISSUED" and set(on_shelf) - set(serials_at(bal)) == set(NEW[:2]), serials_at(bal))
s, j = pick(wb, bank, box, serials=[NEW[1].lower(), NEW[0]], key=key)
check("the same scan sent again counts once", s == 200 and len(picks_of(wb, bank)) == 1, (s, str(j)[:200]))
fix = f"{WO}/pick-work/{wb}/picks/{mine[0]['id']}/serials"
refused("an associate corrects serial numbers", http("POST", fix, assoc, {"serialNumbers": NEW[2:4]}), 403, "SUPERVISE_ROLE_REQUIRED")
refused("a supervisor changes a pick that is booked", http("POST", fix, sup, {"serialNumbers": NEW[2:4]}), 409, "PICK_NOT_FAILED")
must("cloth", pick(wc, cloth, box))

# ------------------------------------------------------------------ 2 two pickers at once; inventory falls silent
with ThreadPoolExecutor(2) as pool:
    (ob2, ps2), (ob3, ps3) = pool.map(lambda n: to_picking(n, [(BANK, 1, 40), (CLOTH, 1, 12.5)]), (B, C))
((w2, p2), cloth2), ((w3, p3), cloth3) = split(ps2), split(ps3)
# one cloth order may share a location, and so a pick work, with its power bank: whoever picks first has the whole work
with ThreadPoolExecutor(2) as pool:
    got = list(pool.map(lambda a: pick(*a), ((w2, p2, box_of(B), assoc, [NEW[2]]), (w3, p3, box_of(C), assoc2, [NEW[2]]))))
codes = sorted((s, j.get("errorCode")) for s, j in got)
check("two pickers scan the same unit at the same moment: one of them has it", codes[0][0] == 200 and codes[1] in ((409, "SERIAL_ALREADY_PICKED"), (422, "SERIAL_NOT_HERE")), codes)
first = got[0][0] == 200
lost, won, other = ((w3, p3, box_of(C), assoc2), B, C) if first else ((w2, p2, box_of(B), assoc), C, B)
pid = int(open(os.path.join(ROOT, "logs", "inventory.pid")).read())
os.kill(pid, signal.SIGSTOP)
try:
    s, j = pick(*lost, [NEW[3]])
    check("inventory does not answer: a serial number is not taken on trust", s == 503, (s, str(j)[:200]))
    s, j = pick(*cloth2, box_of(B), assoc)
    check("goods without serial numbers are picked all the same", s == 200, (s, str(j)[:200]))
finally:
    os.kill(pid, signal.SIGCONT)
check("nothing was counted for the unit", next(p for p in work(lost[0])["pickLines"] if p["id"] == lost[1]["id"])["picked"] == 0)
must("cloth", pick(*cloth3, box_of(C), assoc2))
must("the other unit", pick(*lost, [NEW[3]]))

# ------------------------------------------------------------------ 3 released before serial numbers were asked for
ob4, ((w4, p4),) = to_picking(D, [(BANK, 1, 40)])
sql(f"update scm_picking_db.pick_line set serial_required = 0 where id = {int(p4['id'])}")
must("an old pick", pick(w4, p4, box_of(D)))
wait("refused by inventory", lambda: work(w4)["confirmations"][0]["status"] == "FAILED")
c = work(w4)["confirmations"][0]
fix = f"{WO}/pick-work/{w4}/picks/{c['id']}/serials"
check("a pick from before, without serial numbers, is refused by inventory; a supervisor is asked to name them", c["serialsRefused"] and c["serialNumbers"] == [], c)
refused("the supervisor names a unit that is not there", http("POST", fix, sup, {"serialNumbers": ["PB-NOPE"]}), 422, "SERIAL_NOT_HERE")
refused("the supervisor names none", http("POST", fix, sup, {"serialNumbers": []}), 400, "VALIDATION_FAILED")
must("the supervisor names it", http("POST", fix, sup, {"serialNumbers": [NEW[4]]}))
wait("booked", lambda: work(w4)["confirmations"][0]["status"] == "ISSUED")
w = work(w4)
check("the supervisor names the unit in the tote: inventory books it out, the exception is settled", NEW[4] not in serials_at(p4["balanceId"]) and all(e["status"] != "OPEN" for e in w["exceptions"]), w["exceptions"])

# ------------------------------------------------------------------ 4 they leave; the order knows them
for n, o in ((A, ob), (B, ob2), (C, ob3), (D, ob4)):  # one after the other: they share one carrier manifest
    leave(n, o)
want = {A: NEW[:2], won: [NEW[2]], other: [NEW[3]], D: [NEW[4]]}
have = {n: sorted(bank_line(n)["serialNumbers"]) for n in want}
check("every order knows the units that left on it", have == want, have)
j = must("outbound", http("GET", f"{WO}/outbound-orders/{ob}", assoc))
check("so does the warehouse", sorted(next(l for l in j["lines"] if l["itemCode"] == BANK)["serialNumbers"]) == NEW[:2])

# ------------------------------------------------------------------ 5 they come back
agent, dock, admin, fin = (token("scm-test-om-acme-" + x) for x in ("agent", "associate", "admin", "finance"))


def request(n, q):
    return must("return", http("POST", OM + "/returns", agent, {"orderNumber": n, "lines": [{"orderLineNumber": bank_line(n)["lineNumber"], "quantity": q, "reasonCode": "DEFECTIVE"}]}))


def receive(r, units, place=QA):
    return http("POST", f"{OM}/returns/{r['rmaNumber']}/receipts", dock, {"lines": [{"lineNumber": 1, "quantity": len(units), "locationCode": place, "serialNumbers": units}]})


def grade(r, what, **more):
    a = r["receipts"][-1]["lines"][0]
    return must("grade", http("POST", f"{OM}/returns/{r['rmaNumber']}/grades", admin, {"receiptLineId": a["receiptLineId"], "quantity": a["quantity"], "disposition": what, **more}))


om = token("scm-test-om-acme-orders")
r1 = request(A, 1)
check("the return shows what left", sorted(r1["lines"][0]["shippedSerialNumbers"]) == NEW[:2], r1["lines"])
refused("a unit of another order comes back on this one", receive(r1, [NEW[2]]), 422, "SERIAL_NOT_SHIPPED")
refused("a unit still on the shelf comes back", receive(r1, [NEW[5]]), 422, "SERIAL_NOT_SHIPPED")
r1 = must("the right one", receive(r1, [NEW[0].lower()]))
a = r1["receipts"][0]["lines"][0]
check("the right one comes back, and inventory has it", a["status"] == "IN_STOCK" and a["serialNumbers"] == [NEW[0]], a)
r1 = grade(r1, "SCRAP", grade="D", disposalMethod="RECYCLE")
r2 = request(A, 1)
refused("the unit that was scrapped comes back a second time", receive(r2, [NEW[0]]), 422, "SERIAL_ALREADY_RETURNED")
r2 = must("the other one, at a wrong place", receive(r2, [NEW[1]], "NO-SUCH-PLACE"))
fix = f"{OM}/returns/{r2['rmaNumber']}/arrivals/{r2['receipts'][0]['lines'][0]['receiptLineId']}/correct"
refused("the correction names a unit of another order", http("POST", fix, dock, {"locationCode": QA, "serialNumbers": [NEW[3]]}), 422, "SERIAL_NOT_SHIPPED")
r2 = must("correct", http("POST", fix, dock, {"locationCode": QA}))
r2 = grade(r2, "RESTOCK", grade="A")
check("the correction keeps the unit, and it is for sale again", r2["receipts"][0]["lines"][0]["serialNumbers"] == [NEW[1]] and not r2["failed"], str(r2["inventoryCommands"])[:300])
for r in (r1, r2):
    must("pay", http("POST", f"{OM}/refunds/{r['refunds'][0]['refundNumber']}/approve", fin, {}))
put_away(BANK)

# ------------------------------------------------------------------ 6 a unit that came back is sold again
ob5, ((w5, p5),) = to_picking(E, [(BANK, 1, 40)])
must("sold again", pick(w5, p5, box_of(E), serials=[NEW[1]]))
leave(E, ob5)
check("a unit that came back is sold again, and its new order has it", bank_line(E)["serialNumbers"] == [NEW[1]])
left = sql("select count(*) from scm_picking_db.pick_serial where status = 'PICKED'")
check("no unit hangs between tote and stock", left == "0", left)

print(f"\n{len(failed)} wrong" if failed else "\nAll right", f"({time.time() - t0:.0f} s)")
sys.exit(1 if failed else 0)
