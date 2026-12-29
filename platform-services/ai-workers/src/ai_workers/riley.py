"""Riley, the AI buyer: when an item runs short, which question Riley gets, and when the order is on its way.

Plain rules only, no AI: this module costs nothing to run. One kind of case:
  SHORTAGE   stock and orders of an item in a warehouse are at or below the reorder point a buyer entered.

The stock position is what can be allocated now, plus what suppliers still owe on issued orders, plus what is on orders still
being prepared (draft, waiting for approval, approved). The last part keeps Riley from proposing what a person is already
ordering. Everything is in the item's base unit.
"""
from __future__ import annotations

import json
import re
import uuid
from datetime import datetime, timedelta, timezone
from decimal import Decimal

from .db import Database
from .kai import INV, Finding, Found, Outcome, fmt, num
from .outbox import iso, now_utc
from .peers import Client

PO, SUP = "purchase-order-service", "supplier-service"
PREPARING = ("DRAFT", "PENDING_APPROVAL", "APPROVED")
WITH_SUPPLIER = ("ISSUED", "ACKNOWLEDGED", "PARTIALLY_RECEIVED")
ORDERED = WITH_SUPPLIER + ("RECEIVED", "CLOSED")
QUIET = timedelta(days=7)          # a shortage whose advice a person rejected, or which a person closed, stays quiet this long


def plain(d: Decimal) -> int | float:
    return int(d) if d == d.to_integral() else float(d)


class Riley:
    key = "procurement"                  # folder of its migrations
    identity = "procurement-"            # its own service identity: scm-ai-workers-procurement-<tenant>
    code = "buyer"                       # the employee at agent-runtime
    name = "Riley"
    title = "AI Buyer"
    objective = "SHORTAGES"
    source = "inventory-service, purchase-order-service"
    peers = (INV, PO, SUP, "agent-runtime", "llm-gateway")
    people = frozenset({"procurement-buyer", "procurement-manager"})
    types = {"SHORTAGE": "Running short"}
    resolutions = {"ORDER_ISSUED": "Order issued to the supplier", "SHORTAGE_GONE": "No longer short", "LEVEL_OFF": "Reorder level switched off",
                   "ADVICE_REJECTED": "Advice rejected by a person", "HANDLED_BY_PERSON": "Handled by a person"}
    advice_labels = {"ORDER": "Order from a supplier", "OTHER": "Another proposal"}
    closes_undecided = False             # the case stays open while its request waits in the inbox: an approval would still order
    texts = {
        "icon": "bi-cart3", "lead": "What Riley found short, what waits for a person, and which orders came of it.", "cases": "One case per shortage, from the finding to the issued order.",
        "watch": "When Riley looks, how large a shortage must be, and how many tasks Riley may get.", "min": "Smallest shortage (base units below the target)",
        "search": "Item or facility", "off": "Off: Riley looks only when a person presses Look now.", "since": None}

    db: Database                         # set by the engine

    # ---------------------------------------------------------------------------------------------- the stock position
    @staticmethod
    def position(c: Client, facility: str, item: str) -> dict:
        stock = c.get(INV, "/api/v1/availability", facility=facility, item=item)
        totals = c.get(PO, "/api/v1/purchase-orders", item=item, size=1)["itemTotals"]

        def orders(statuses) -> Decimal:
            return sum((num(t["openBaseQty"]) for t in totals if t["itemCode"] == item and t["facilityCode"] == facility and t["status"] in statuses), Decimal(0))
        available, ordered, preparing = num(stock["allocatable"]), orders(WITH_SUPPLIER), orders(PREPARING)
        return {"available": plain(available), "onHand": plain(num(stock["onHand"])), "onOrder": plain(ordered), "inPreparation": plain(preparing),
                "position": plain(available + ordered + preparing)}

    def _facts(self, c: Client, level: dict) -> dict:
        p = self.position(c, level["facility_code"], level["item_code"])
        with self.db.tx() as cur:
            cur.execute("UPDATE reorder_level SET position=%s, checked_at=%s WHERE tenant_id=%s AND id=%s", (json.dumps(p), now_utc(), level["tenant_id"], level["id"]))
        return {**p, "facilityCode": level["facility_code"], "itemCode": level["item_code"], "reorderPoint": plain(level["reorder_point"]),
                "targetLevel": plain(level["target_level"]), "shortBy": plain(max(Decimal(0), level["target_level"] - num(p["position"]))),
                "levelId": str(uuid.UUID(bytes=bytes(level["level_uuid"]))), "levelActive": level["lifecycle_status"] == "ACTIVE", "checkedAt": iso(now_utc())}

    @staticmethod
    def _overdue(c: Client, f: dict) -> dict:
        """Late deliveries among what is on order: a reason to chase the supplier before ordering more."""
        yesterday = (datetime.now(timezone.utc).date() - timedelta(days=1)).isoformat()
        r = c.get(PO, "/api/v1/expected-receipts", facility=f["facilityCode"], item=f["itemCode"], to=yesterday, size=5)
        return {"overdue": plain(sum((num(t["openBaseQty"]) for t in r["totals"] if t["itemCode"] == f["itemCode"]), Decimal(0))),
                "overdueOrders": sorted({x["poNumber"] for x in r["content"]})}

    # ---------------------------------------------------------------------------------------------- finding
    def find(self, c: Client, since: datetime, min_units: Decimal) -> Found:
        out = []
        levels = self.db.all("SELECT * FROM reorder_level WHERE tenant_id=%s AND lifecycle_status='ACTIVE' ORDER BY id", (c.tenant_id,))
        for level in levels:
            f = self._facts(c, level)
            if num(f["position"]) > level["reorder_point"]:
                self._over(level, "COVERED")
            elif num(f["shortBy"]) >= min_units and (need := self._need(level, f)):
                f.update(self._overdue(c, f))
                out.append(Finding("SHORTAGE", need, f"{f['itemCode']} in {f['facilityCode']}: {fmt(f['shortBy'])} below target", num(f["shortBy"]), f, None, f["facilityCode"],
                                   f["itemCode"], None, f"SH-{need}", open_key=self._key(level), observed_at=f["checkedAt"]))
        out.sort(key=lambda x: (-x.units, x.subject_ref))
        return Found(out, len(levels))

    @staticmethod
    def _key(level: dict) -> str:
        return f"shortage|{level['facility_code']}|{level['item_code']}"

    def _open_case(self, level: dict) -> bool:
        return self.db.one("SELECT 1 FROM agent_case WHERE tenant_id=%s AND open_key=%s", (level["tenant_id"], self._key(level))) is not None

    def _over(self, level: dict, why: str) -> None:
        """The shortage ended. While its case is open it is left alone: the case finds out by itself."""
        if not self._open_case(level):
            with self.db.tx() as cur:
                cur.execute("UPDATE purchase_need SET open_key=NULL, ended_at=%s, end_reason=%s WHERE tenant_id=%s AND open_key=%s", (now_utc(), why, level["tenant_id"], level["id"]))

    def _need(self, level: dict, f: dict) -> int | None:
        """The number of this shortage, a new one when it is a new shortage; None when it has its case already or is to stay quiet."""
        t = level["tenant_id"]
        if self._open_case(level):
            return None
        need = self.db.one("SELECT n.id, c.closed_at, x.resolution_code FROM purchase_need n LEFT JOIN agent_case c ON c.tenant_id=n.tenant_id AND c.subject_type='SHORTAGE' "
                           "AND c.subject_ref=n.id LEFT JOIN case_resolution x ON x.tenant_id=c.tenant_id AND x.case_id=c.id WHERE n.tenant_id=%s AND n.open_key=%s", (t, level["id"]))
        if need and need["closed_at"] is None:
            return need["id"]                      # found before, but this service stopped before the case was written
        if need:
            if need["resolution_code"] in ("ADVICE_REJECTED", "HANDLED_BY_PERSON") and now_utc() < need["closed_at"] + QUIET and level["changed_at"] < need["closed_at"]:
                return None
            self._over(level, need["resolution_code"] or "CLOSED")
        with self.db.tx() as cur:
            cur.execute("INSERT IGNORE INTO purchase_need (tenant_id, level_id, open_key, required_qty, found_at, created_by, updated_by) VALUES (%s,%s,%s,%s,%s,'ai-workers','ai-workers')",
                        (t, level["id"], level["id"], num(f["shortBy"]), now_utc()))
            cur.execute("SELECT id FROM purchase_need WHERE tenant_id=%s AND open_key=%s", (t, level["id"]))
            return cur.fetchone()["id"]

    # ---------------------------------------------------------------------------------------------- the facts now
    def facts(self, c: Client, case: dict) -> dict:
        level = self.db.one("SELECT l.* FROM reorder_level l JOIN purchase_need n ON n.tenant_id=l.tenant_id AND n.level_id=l.id WHERE n.tenant_id=%s AND n.id=%s",
                            (case["tenant_id"], case["subject_ref"]))
        f = self._facts(c, level)
        return {**f, **self._overdue(c, f)}

    def handled(self, case: dict, facts: dict) -> bool:
        return not facts["levelActive"] or num(facts["position"]) > num(facts["reorderPoint"])

    # ---------------------------------------------------------------------------------------------- the question
    def task(self, c: Client, case: dict, facts: dict, simulated: bool) -> str:
        f = facts
        late = f" Of what is on order, {fmt(f['overdue'])} is overdue ({', '.join(f['overdueOrders'])})." if f["overdue"] else ""
        text = (f"{f['itemCode']} is running short in {f['facilityCode']}. All quantities are base units.\n"
                f"Available now {fmt(f['available'])}, on order {fmt(f['onOrder'])}, on orders still being prepared {fmt(f['inPreparation'])}: together {fmt(f['position'])}.\n"
                f"The buyer's reorder point is {fmt(f['reorderPoint'])} and the target level {fmt(f['targetLevel'])}, so {fmt(f['shortBy'])} are missing.{late}\n\n"
                f"Compare the suppliers with find_supply_options (item {f['itemCode']}, quantity {f['shortBy']}, facility {f['facilityCode']}).\n"
                "Then make one proposal with propose_purchase_order: one eligible supplier, its order quantity and purchase unit, its site and currency, and a need-by "
                "date it can meet. Leave the unit price out: the contract price applies. A person decides.\n"
                "Make no proposal when ordering would be wrong, for example when chasing a late delivery is enough. Then say what a person should do.\n"
                "In the rationale, give the reason for this supplier, what the alternatives cost and when they would arrive, and what speaks against the order.")
        if not simulated:
            return text
        steps = [("find_supply_options", {"item": f["itemCode"], "quantity": f["shortBy"], "facility": f["facilityCode"]})]
        o = c.get(SUP, f"/api/v1/items/{f['itemCode']}/sources", quantity=f["shortBy"], destination=f["facilityCode"]).get("best")
        if o:
            steps.append(("propose_purchase_order", {
                "supplier": o["supplierCode"], "facility": f["facilityCode"], "need_by_date": o["arrivesOn"], "supplier_site": o["site"]["siteCode"], "currency": o["currencyCode"],
                "lines": [{"item": f["itemCode"], "quantity": o["orderQuantity"], "uom": o["purchaseUomCode"]}],
                "rationale": f"Simulated advice: {o['supplierCode']} is the fastest eligible supplier, {o['leadDays']} days, {o['totalPrice']} {o['currencyCode']}."}))
        return text + "\n\n" + "\n".join(f"simulate:tool {n} {json.dumps(a)}" for n, a in steps)

    @staticmethod
    def advice(tool: str, args: dict) -> str:
        return "ORDER" if tool == "propose_purchase_order" else "OTHER"

    # ---------------------------------------------------------------------------------------------- the result
    def outcome(self, c: Client, case: dict, facts: dict, result_ref: str | None) -> Outcome:
        """`result_ref`: the order the approved proposal created, None when the shortage ended without it."""
        if result_ref is None:
            if not facts["levelActive"]:
                return Outcome("LEVEL_OFF", "The reorder level was switched off.")
            return Outcome("SHORTAGE_GONE", f"Stock and orders are {fmt(facts['position'])}, above the reorder point of {fmt(facts['reorderPoint'])}.")
        m = re.search(r"purchase order (PO-[\w-]+)", result_ref)
        if not m:
            return Outcome(attention=f"The approval created an order, but its number is missing ({result_ref}). Find it in purchase orders.")
        n = m[1]
        status = c.get(PO, "/api/v1/purchase-orders/" + n)["status"]
        if status in ORDERED:
            return Outcome("ORDER_ISSUED", f"Order {n} is with the supplier.", n)
        if status == "CANCELLED":
            return Outcome(attention=f"Order {n} was cancelled before the supplier got it, so the item may still run short. Ask Riley again, or close the case.")
        return Outcome(waiting_for=f"Order {n} " + {"DRAFT": "is a draft: a buyer checks and submits it", "PENDING_APPROVAL": "waits for approval in purchase orders",
                                                    "APPROVED": "is approved: a buyer issues it to the supplier"}.get(status, f"is {status}"))

    elsewhere = "The shortage ended."

    def links(self, ui: dict[str, str], case: dict) -> list[dict]:
        return [{"label": "Orders with this item", "url": f"{ui.get(PO, '')}/ui/orders?item={case['item_code']}"},
                {"label": "Reorder level", "url": f"/ui/levels?worker={self.code}"}]

    def result_url(self, ui: dict[str, str], ref: str | None) -> str | None:
        m = re.search(r"(PO-[\w-]+)", ref or "")
        return f"{ui.get(PO, '')}/ui/orders/{m[1]}" if m else None
