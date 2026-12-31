"""Morgan, the AI order desk clerk: which customer orders wait for stock, which question Morgan gets, and when the order has its answer.

Plain rules only, no AI: this module costs nothing to run. One kind of case:
  SHORT_ORDER   a placed sales order has open backorders (order-management-service could not reserve everything).

Placing an order already reserves stock, so a backorder means: at that moment there was not enough. What can be done changes with the
stock, so an order can be a case more than once, but never two at a time. After a case it stays quiet until something changed: a new
backorder, more stock that could cover it, the agreed day has passed, or a week went by. All quantities are base units.
"""
from __future__ import annotations

import json
from datetime import date, datetime, timedelta, timezone
from decimal import Decimal
from urllib.parse import quote

from .db import Database
from .kai import INV, MAX_PAGES, Finding, Found, Outcome, fmt, num, when
from .outbox import iso, now_utc
from .peers import Client, PeerRefused

OM, PO = "order-management-service", "purchase-order-service"
OVER = ("DRAFT", "SHIPPED", "CLOSED", "CANCELLED")
QUIET = timedelta(days=7)
MAX_ORDERS = 200                      # short orders one look reads; the look says so when there are more


def plain(d: Decimal) -> int | float:
    return int(d) if d == d.to_integral() else float(d)


class Morgan:
    key = "fulfillment"                  # folder of its migrations
    identity = "fulfillment-"            # its own service identity: scm-ai-workers-fulfillment-<tenant>
    code = "order-desk"                  # the employee at agent-runtime
    name = "Morgan"
    title = "AI Order Desk"
    objective = "SHORT_ORDERS"
    source = "order-management-service"
    peers = (OM, INV, PO, "agent-runtime", "llm-gateway")
    people = frozenset({"order-manager", "customer-service-agent"})
    types = {"SHORT_ORDER": "Order waits for stock"}
    resolutions = {"STOCK_RESERVED": "Stock reserved for the order", "PART_RESERVED": "Part of the shortage reserved", "PART_SHIPS": "Reserved part sent to the warehouse",
                   "WAITS_FOR_STOCK": "Waits for stock until an agreed day", "NOT_SHORT": "No longer short", "ORDER_OVER": "Order cancelled or finished",
                   "ADVICE_REJECTED": "Advice rejected by a person", "HANDLED_BY_PERSON": "Handled by a person"}
    advice_labels = {"RESERVE_AGAIN": "Reserve again at the same warehouse", "OTHER_WAREHOUSE": "Ship the missing part from another warehouse",
                     "SHIP_PART": "Ship what is reserved now", "WAIT": "Wait for stock", "OTHER": "Another proposal"}
    closes_undecided = True              # order-management itself refuses a plan for an order that is no longer short
    texts = {
        "icon": "bi-receipt", "lead": "Which orders wait for stock, what waits for a person, and what came of it.", "cases": "One case per short order, from the finding to the answer.",
        "watch": "When Morgan looks, how large a shortage must be, and how many tasks Morgan may get.", "min": "Smallest shortage (base units)",
        "search": "Order, item or facility", "off": "Off: Morgan looks only when a person presses Look now.", "since": "Orders short since (UTC)"}

    db: Database                         # set by the engine

    # ---------------------------------------------------------------------------------------------- one order
    def _look(self, c: Client, number: str) -> dict:
        """The order as it stands, and for each short item where stock is and what suppliers still deliver."""
        o = c.get(OM, "/api/v1/orders/" + quote(number, safe=""))
        facility = {g["groupNumber"]: g["shipFromFacilityCode"] for g in o["deliveryGroups"]}
        items: dict[str, dict] = {}
        ready, last, day = Decimal(0), 0, None
        for x in o["lines"]:
            per = num(x["baseUnitsPerUom"] or 1)
            ready += max(Decimal(0), num(x.get("allocatedQty")) - num(x.get("releasedQty"))) * per
            for b in x["backorders"]:
                if b["status"] != "OPEN":
                    continue
                i = items.setdefault(x["itemCode"], {"itemCode": x["itemCode"], "short": Decimal(0), "lines": [], "shipFrom": facility.get(b["groupNumber"])})
                i["short"] += num(b["quantity"]) * per
                if x["lineNumber"] not in i["lines"]:
                    i["lines"].append(x["lineNumber"])
                last = max(last, b["id"])
                day = max(filter(None, (day, (b.get("expectedSupplyAt") or "")[:10] or None)), default=None)
        cover = Decimal(0)
        for i in items.values():
            rows = c.get(INV, "/api/v1/availability/by-facility", item=i["itemCode"], owner=o["legalEntityCode"])["facilities"]
            free = {r["facilityCode"]: num(r["allocatable"]) for r in rows if num(r["allocatable"]) > 0}
            i["here"] = plain(free.get(i["shipFrom"], Decimal(0)))
            i["elsewhere"] = [{"facilityCode": f, "available": plain(q)} for f, q in sorted(free.items(), key=lambda x: -x[1]) if f != i["shipFrom"]][:5]
            due = c.get(PO, "/api/v1/expected-receipts", item=i["itemCode"], size=20)["content"]
            i["expected"] = [{"poNumber": r["poNumber"], "facilityCode": r["facilityCode"], "quantity": plain(num(r["openBaseQty"])), "on": self._due(r)} for r in due][:5]
            cover += min(i["short"], max(free.values(), default=Decimal(0)))
            i["short"] = plain(i["short"])
        return {"orderNumber": o["orderNumber"], "status": o["status"], "customer": o["customerAccountNumber"], "owner": o["legalEntityCode"], "onHold": o["onHold"],
                "holds": [h["holdType"] for h in o["holds"] if h["status"] == "ACTIVE"], "wantedBy": next((g["requestedEnd"] for g in o["deliveryGroups"] if g["requestedEnd"]), None),
                "items": list(items.values()), "short": plain(sum((num(i["short"]) for i in items.values()), Decimal(0))), "readyToShip": plain(ready),
                "canCover": plain(cover), "lastBackorder": last, "expectedOn": day, "pending": o["commandSummary"]["PENDING"], "failed": o["commandSummary"]["FAILED"],
                "checkedAt": iso(now_utc())}

    @staticmethod
    def _due(r: dict) -> str | None:
        return r.get("expectedDate") or r.get("dueDate") or r.get("confirmedDate") or r.get("requestedDate")

    # ---------------------------------------------------------------------------------------------- finding
    def find(self, c: Client, since: datetime, min_units: Decimal) -> Found:
        orders: dict[str, None] = {}
        incomplete = False
        for page in range(MAX_PAGES + 1):
            if page == MAX_PAGES:
                incomplete = True
                break
            p = c.get(OM, "/api/v1/backorders", page=page, size=100)
            for b in p["content"]:
                if b.get("orderNumber") and when(b["createdAt"]) >= since:
                    orders[b["orderNumber"]] = None
            if page + 1 >= p["totalPages"] or (p["content"] and when(p["content"][-1]["createdAt"]) < since):      # newest first
                break
        out, checked = [], 0
        for number in orders:
            if self.db.one("SELECT 1 FROM agent_case WHERE tenant_id=%s AND open_key=%s", (c.tenant_id, self._key(number))):
                continue                                                    # its case finds out by itself what changed
            if checked == MAX_ORDERS:
                incomplete = True
                break
            checked += 1
            try:
                f = self._look(c, number)
            except PeerRefused:                                             # one order that cannot be read does not stop the look
                incomplete = True
                continue
            if f["status"] in OVER or f["pending"] or not f["short"] or num(f["short"]) < min_units:
                continue
            if ref := self._episode(c.tenant_id, number, f):
                f["shortBefore"] = f["short"]
                item = f["items"][0]["itemCode"] + (f" and {len(f['items']) - 1} more" if len(f["items"]) > 1 else "")
                out.append(Finding("SHORT_ORDER", ref, f"Order {number}: {fmt(f['short'])} short, {item}", num(f["short"]), f, None, f["items"][0]["shipFrom"],
                                   f["items"][0]["itemCode"], None, number, open_key=self._key(number), observed_at=f["checkedAt"]))
        out.sort(key=lambda x: (-x.units, x.subject_ref))
        return Found(out, len(orders), incomplete)

    @staticmethod
    def _key(number: str) -> str:
        return "short|" + number

    def _episode(self, tenant: str, number: str, f: dict) -> int | None:
        """The number of this shortage: a new one when the order is to be a case (again); None when it is to stay quiet."""
        e = self.db.one("SELECT s.id, c.closed_at, c.facts, x.resolution_code FROM order_shortage s LEFT JOIN agent_case c ON c.tenant_id=s.tenant_id AND c.subject_type='SHORT_ORDER' "
                        "AND c.subject_ref=s.id LEFT JOIN case_resolution x ON x.tenant_id=c.tenant_id AND x.case_id=c.id WHERE s.tenant_id=%s AND s.open_key=%s", (tenant, number))
        if e and e["closed_at"] is None:
            return e["id"]                                                  # found before, but this service stopped before the case was written
        if e and not self._changed(e, f):
            return None
        with self.db.tx() as cur:
            if e:
                cur.execute("UPDATE order_shortage SET open_key=NULL, ended_at=%s, end_reason=%s WHERE tenant_id=%s AND id=%s AND open_key IS NOT NULL",
                            (now_utc(), e["resolution_code"] or "CLOSED", tenant, e["id"]))
            cur.execute("INSERT IGNORE INTO order_shortage (tenant_id, order_number, open_key, short_qty, found_at, created_by, updated_by) VALUES (%s,%s,%s,%s,%s,'ai-workers','ai-workers')",
                        (tenant, number, number, num(f["short"]), now_utc()))
            cur.execute("SELECT id FROM order_shortage WHERE tenant_id=%s AND open_key=%s", (tenant, number))
            return cur.fetchone()["id"]

    @staticmethod
    def _changed(e: dict, f: dict) -> bool:
        """Is there a reason to look at the order again after its last case?"""
        old = json.loads(e["facts"]) if isinstance(e["facts"], (str, bytes)) else e["facts"]
        if f["lastBackorder"] > old.get("lastBackorder", 0):
            return True
        if e["resolution_code"] == "WAITS_FOR_STOCK" and f["expectedOn"]:
            return num(f["canCover"]) > num(old.get("canCover")) or date.fromisoformat(f["expectedOn"]) < datetime.now(timezone.utc).date()
        if e["resolution_code"] not in ("ADVICE_REJECTED", "HANDLED_BY_PERSON") and num(f["canCover"]) > num(old.get("canCover")):
            return True
        return now_utc() >= e["closed_at"] + QUIET

    # ---------------------------------------------------------------------------------------------- the facts now
    def facts(self, c: Client, case: dict) -> dict:
        f = self._look(c, case["source_number"])
        f["shortBefore"] = f["short"] if case["case_status"] == "OPEN" else case["facts"].get("shortBefore", f["short"])       # when Morgan was asked
        return f

    def handled(self, case: dict, facts: dict) -> bool:
        return facts["status"] in OVER or (not facts["short"] and not facts["pending"])

    # ---------------------------------------------------------------------------------------------- the question
    def task(self, c: Client, case: dict, facts: dict, simulated: bool) -> str:
        f = facts
        rows = []
        for i in f["items"]:
            there = ", ".join(f"{fmt(x['available'])} in {x['facilityCode']}" for x in i["elsewhere"]) or "none"
            due = ", ".join(f"{fmt(x['quantity'])} for {x['facilityCode']} on {x['on'] or 'an unknown day'} ({x['poNumber']})" for x in i["expected"]) or "nothing"
            rows.append(f"- {i['itemCode']} (line {', '.join(map(str, i['lines']))}): {fmt(i['short'])} short. Ships from {i['shipFrom']}, which has {fmt(i['here'])} free now. "
                        f"Other warehouses: {there}. On order: {due}.")
        text = (f"Sales order {f['orderNumber']} of customer {f['customer']} waits for stock. All quantities are base units; the stock owner is {f['owner']}.\n"
                + "\n".join(rows) + f"\nReserved and not yet with the warehouse: {fmt(f['readyToShip'])}."
                + (f" The order is on hold ({', '.join(f['holds'])})." if f["onHold"] else "") + (f" The customer wants it by {f['wantedBy'][:10]}." if f["wantedBy"] else "")
                + "\n\nSettle it: these figures are from a moment ago, so check only what can change your advice. Then make one proposal with propose_backorder_plan for order "
                f"{f['orderNumber']}. A person decides.\nMake no proposal when no stock is anywhere and none is on its way. Then say what a person should do.\n"
                "In the rationale, give the reason for this plan, what it means for the customer, and what stays short.")
        if not simulated:
            return text
        steps = [("get_sales_order", {"order_number": f["orderNumber"]})]
        if p := self._simple_plan(f):
            steps.append(("propose_backorder_plan", {"order_number": f["orderNumber"], **p}))
        return text + "\n\n" + "\n".join(f"simulate:tool {n} {json.dumps(a)}" for n, a in steps)

    @staticmethod
    def _simple_plan(f: dict) -> dict | None:
        """What the stand-in Claude is told to do (SIMULATED mode only): the first plan that fits."""
        note = "Simulated advice: "
        if any(i["here"] for i in f["items"]):
            return {"plan": "RESERVE_AGAIN", "rationale": note + "the warehouse of the order has stock again."}
        i = next((x for x in f["items"] if x["elsewhere"]), None)
        if i:
            return {"plan": "OTHER_WAREHOUSE", "facility": i["elsewhere"][0]["facilityCode"], "lines": i["lines"], "rationale": note + "another warehouse has the most stock of it."}
        if f["readyToShip"] and not f["onHold"]:
            return {"plan": "SHIP_PART", "rationale": note + "nobody has the missing stock, but a part is reserved."}
        today = datetime.now(timezone.utc).date().isoformat()
        days = [x["on"] for i in f["items"] for x in i["expected"] if x["on"] and x["on"] >= today]
        return {"plan": "WAIT", "expected_on": min(days), "rationale": note + "a supplier delivers it that day."} if days else None

    @staticmethod
    def advice(tool: str, args: dict) -> str:
        return args.get("plan", "OTHER") if tool == "propose_backorder_plan" else "OTHER"

    # ---------------------------------------------------------------------------------------------- the result
    def outcome(self, c: Client, case: dict, facts: dict, result_ref: str | None) -> Outcome:
        f, n = facts, facts["orderNumber"]
        if result_ref and result_ref.startswith("reserved part"):
            return Outcome("PART_SHIPS", f"The reserved part of {n} is with the warehouse. {fmt(f['short'])} still wait for stock." if f["short"]
                           else f"Everything reserved for {n} is with the warehouse.", n)
        if f["status"] in OVER:
            return Outcome("ORDER_OVER", f"Order {n} is {f['status'].lower()}.", n)
        if result_ref and "waits for stock" in result_ref:
            return Outcome("WAITS_FOR_STOCK", f"Order {n} waits until {f['expectedOn'] or result_ref.rsplit(' ', 1)[-1]}. It becomes a case again when that day has passed or stock arrives earlier.", n)
        if f["pending"]:
            return Outcome(waiting_for="Inventory is still answering")
        if f["failed"]:
            return Outcome(attention=f"Inventory refused a step of order {n}. Look at the order's inventory commands and send them again there.")
        if not f["short"]:
            return Outcome("STOCK_RESERVED" if result_ref else "NOT_SHORT", f"Everything on {n} has its stock. An order manager releases it to the warehouse.", n)
        got = num(f["shortBefore"]) - num(f["short"])
        if result_ref is None:
            return Outcome(waiting_for=f"Order {n} is still short of {fmt(f['short'])}")
        if got > 0:
            return Outcome("PART_RESERVED", f"{fmt(got)} reserved for {n}, {fmt(f['short'])} still short.", n)
        return Outcome(attention=f"No stock was reserved: somebody else took it first. Ask Morgan again, or close the case.")

    elsewhere = "The order changed."

    def links(self, ui: dict[str, str], case: dict) -> list[dict]:
        return [{"label": f"Order {case['source_number']}", "url": f"{ui.get(OM, '')}/ui/orders/{quote(case['source_number'], safe='')}"}]

    def result_url(self, ui: dict[str, str], ref: str | None) -> str | None:
        parts = (ref or "").split("sales order ")
        return f"{ui.get(OM, '')}/ui/orders/{quote(parts[1].split(' ')[0], safe='')}" if len(parts) > 1 else None
