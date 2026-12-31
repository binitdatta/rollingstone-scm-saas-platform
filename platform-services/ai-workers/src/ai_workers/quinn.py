"""Quinn, the AI wave planner: at which warehouse orders wait to be picked, which question Quinn gets, and when they have gone to picking.

Plain rules only, no AI: this module costs nothing to run. One kind of case:
  WAITING_ORDERS   a warehouse has outbound orders that are ready and not yet released to picking (warehouse-outbound-service).

A warehouse can be a case again and again, but never twice at a time. After a case it stays quiet until something changed: a new order
came in, an order has become due within 24 hours, or some hours went by. An order that is on hold or already in a wave does not count.
"""
from __future__ import annotations

import json
from datetime import datetime, timedelta
from decimal import Decimal
from urllib.parse import quote

from .db import Database
from .kai import Finding, Found, Outcome, fmt, num, when
from .outbox import iso, now_utc
from .peers import Client, PeerRefused

WH = "warehouse-outbound-service"
QUIET = timedelta(hours=24)            # after a rejected or closed case
QUIET_WAVE = timedelta(hours=4)        # after a wave: what was left out on purpose is looked at again the same day
DUE = timedelta(hours=24)
SHOWN = 60                             # orders the task names one by one, the most urgent first (a wave holds at most 50)


def orders(n) -> str:
    return f"{n:,} order" + ("" if n == 1 else "s")


class Quinn:
    key = "wave"                         # folder of its migrations
    identity = "wave-"                   # its own service identity: scm-ai-workers-wave-<tenant>
    code = "wave-planner"                # the employee at agent-runtime
    name = "Quinn"
    title = "AI Wave Planner"
    objective = "WAITING_ORDERS"
    source = WH
    peers = (WH, "agent-runtime", "llm-gateway")
    people = frozenset({"warehouse-supervisor", "warehouse-manager"})
    types = {"WAITING_ORDERS": "Orders wait to be picked"}
    resolutions = {"WAVE_RELEASED": "Wave released to picking", "NOTHING_WAITS": "No order waits any more",
                   "ADVICE_REJECTED": "Advice rejected by a person", "HANDLED_BY_PERSON": "Handled by a person"}
    advice_labels = {"RELEASE_WAVE": "Release these orders to picking as one wave", "OTHER": "Another proposal"}
    closes_undecided = True              # the warehouse itself refuses a wave whose orders are no longer free
    texts = {
        "icon": "bi-collection", "lead": "Where orders wait to be picked, what waits for a person, and what came of it.", "cases": "One case per warehouse with waiting orders, from the finding to the wave.",
        "watch": "When Quinn looks, how many orders must wait, and how many tasks Quinn may get.", "min": "Fewest waiting orders",
        "search": "Facility", "off": "Off: Quinn looks only when a person presses Look now.", "since": "Orders received since (UTC)"}

    db: Database                         # set by the engine

    # ---------------------------------------------------------------------------------------------- one warehouse
    @staticmethod
    def _look(c: Client, facility: str) -> dict:
        """The orders that wait at a warehouse now, its wave limits and the pick work it still has."""
        j = c.get(WH, "/api/v1/waves/candidates", facility=facility)
        free = [o for o in j["orders"] if o["blocked"] is None]
        soon = now_utc() + DUE
        due = [o["outboundNumber"] for o in free if o["shipBy"] and when(o["shipBy"]) <= soon]
        return {"facilityCode": facility, "waiting": j["waiting"], "free": len(free), "blocked": len(j["orders"]) - len(free), "due": due,
                "urgent": sum(1 for o in free if o["priority"] < 50), "lines": sum(o["lines"] for o in free),
                "orders": [{k: o[k] for k in ("outboundNumber", "orderNumber", "customerCode", "serviceLevel", "priority", "shipBy", "receivedAt", "lines", "units")} for o in free[:SHOWN]],
                "templates": [{k: t.get(k) for k in ("code", "fulfillmentType", "maxOrders", "maxOrderLines")} for t in j["templates"]], "limits": j["limits"],
                "pickWork": {"open": j["pickWork"]["OPEN"], "withPicker": j["pickWork"]["ASSIGNED"] + j["pickWork"]["IN_PROGRESS"]},
                "lastOrder": max((o["id"] for o in free), default=0), "newest": max((o["receivedAt"] for o in free), default=None), "checkedAt": iso(now_utc())}

    # ---------------------------------------------------------------------------------------------- finding
    def find(self, c: Client, since: datetime, min_units: Decimal) -> Found:
        out, checked, incomplete = [], 0, False
        for w in c.get(WH, "/api/v1/waves/waiting"):
            facility = w["facilityCode"]
            checked += w["waiting"]
            if self.db.one("SELECT 1 FROM agent_case WHERE tenant_id=%s AND open_key=%s", (c.tenant_id, self._key(facility))):
                continue                                                    # its case finds out by itself what changed
            try:
                f = self._look(c, facility)
            except PeerRefused:                                             # one warehouse that cannot be read does not stop the look
                incomplete = True
                continue
            if not f["free"] or f["free"] < min_units or when(f["newest"]) < since:
                continue
            if ref := self._episode(c.tenant_id, facility, f):
                due = f", {len(f['due'])} of them due within 24 hours" if f["due"] else ""
                out.append(Finding("WAITING_ORDERS", ref, f"{facility}: {orders(f['free'])} wait to be picked{due}", Decimal(f["free"]), f, "orders", facility,
                                   None, None, facility, open_key=self._key(facility), observed_at=f["checkedAt"]))
        out.sort(key=lambda x: (-len(x.facts["due"]), -x.units, x.subject_ref))
        return Found(out, checked, incomplete)

    @staticmethod
    def _key(facility: str) -> str:
        return "wave|" + facility

    def _episode(self, tenant: str, facility: str, f: dict) -> int | None:
        """The number of this need: a new one when the warehouse is to be a case (again); None when it is to stay quiet."""
        e = self.db.one("SELECT s.id, c.closed_at, c.facts, x.resolution_code FROM wave_need s LEFT JOIN agent_case c ON c.tenant_id=s.tenant_id AND c.subject_type='WAITING_ORDERS' "
                        "AND c.subject_ref=s.id LEFT JOIN case_resolution x ON x.tenant_id=c.tenant_id AND x.case_id=c.id WHERE s.tenant_id=%s AND s.open_key=%s", (tenant, facility))
        if e and e["closed_at"] is None:
            return e["id"]                                                  # found before, but this service stopped before the case was written
        if e and not self._changed(e, f):
            return None
        with self.db.tx() as cur:
            if e:
                cur.execute("UPDATE wave_need SET open_key=NULL, ended_at=%s, end_reason=%s WHERE tenant_id=%s AND id=%s AND open_key IS NOT NULL",
                            (now_utc(), e["resolution_code"] or "CLOSED", tenant, e["id"]))
            cur.execute("INSERT IGNORE INTO wave_need (tenant_id, facility_code, open_key, order_count, found_at, created_by, updated_by) VALUES (%s,%s,%s,%s,%s,'ai-workers','ai-workers')",
                        (tenant, facility, facility, f["free"], now_utc()))
            cur.execute("SELECT id FROM wave_need WHERE tenant_id=%s AND open_key=%s", (tenant, facility))
            return cur.fetchone()["id"]

    @staticmethod
    def _changed(e: dict, f: dict) -> bool:
        """Is there a reason to look at the warehouse again after its last case?"""
        old = json.loads(e["facts"]) if isinstance(e["facts"], (str, bytes)) else e["facts"]
        if f["lastOrder"] > old.get("lastSeen", old.get("lastOrder", 0)) or set(f["due"]) - set(old.get("due", [])):
            return True
        return now_utc() >= e["closed_at"] + (QUIET_WAVE if e["resolution_code"] == "WAVE_RELEASED" else QUIET)

    # ---------------------------------------------------------------------------------------------- the facts now
    def facts(self, c: Client, case: dict) -> dict:
        f = self._look(c, case["source_number"])
        # the newest order any look of this case saw: when all of them are gone, a later look must still know which orders are new
        f["lastSeen"] = max(f["lastOrder"], case["facts"].get("lastSeen", case["facts"].get("lastOrder", 0)))
        return f

    def handled(self, case: dict, facts: dict) -> bool:
        return facts["free"] == 0

    # ---------------------------------------------------------------------------------------------- the question
    def task(self, c: Client, case: dict, facts: dict, simulated: bool) -> str:
        f = facts
        rows = [f"- {o['outboundNumber']}: priority {o['priority']}, {o['serviceLevel'] or 'no service level'}, ship by {o['shipBy'][:16].replace('T', ' ') if o['shipBy'] else 'not given'}, "
                f"received {o['receivedAt'][:16].replace('T', ' ')}, {o['lines']} line{'' if o['lines'] == 1 else 's'}, {fmt(o['units'])} unit{'' if num(o['units']) == 1 else 's'}, customer {o['customerCode'] or '-'}" for o in f["orders"]]
        limits = "; ".join(f"{t['code']} ({t['fulfillmentType']}) at most {t['maxOrders'] or f['limits']['maxOrders']} orders and {t['maxOrderLines'] or f['limits']['maxOrderLines']} lines" for t in f["templates"]) or "none"
        text = (f"At warehouse {f['facilityCode']}, {orders(f['free'])} with {f['lines']} lines wait to go to picking (times are UTC, now {f['checkedAt'][:16].replace('T', ' ')}). "
                "The lower the priority number, the more urgent.\n" + "\n".join(rows)
                + (f"\n... and {f['free'] - len(f['orders'])} less urgent ones." if f["free"] > len(f["orders"]) else "")
                + (f"\n{f['blocked']} more cannot go now: on hold or already in a wave." if f["blocked"] else "")
                + f"\nPick work already released and not finished: {f['pickWork']['open']} open, {f['pickWork']['withPicker']} with a picker."
                + f"\nA wave holds at most {f['limits']['maxOrders']} orders and {f['limits']['maxOrderLines']} lines. Wave templates of this warehouse: {limits}."
                + f"\n\nDecide which of these orders go to picking together now. These figures are from a moment ago, so check only what can change your advice. Then make one proposal with "
                f"propose_wave for facility {f['facilityCode']}. A person decides; the approval releases the wave to picking.\nMake no proposal when no wave should go now. Then say what a person should do.\n"
                "In the rationale, give the reason for this choice, which orders you left out and why, and what the wave means for the pickers. "
                "Give no totals of lines or units: the request shows them, counted by the system.")
        if not simulated:
            return text
        # the stand-in takes the urgent orders when there are any, otherwise every order that waits
        urgent = [o for o in f["orders"] if o["priority"] < 50 or o["outboundNumber"] in f["due"]]
        take = [o["outboundNumber"] for o in (urgent or f["orders"])[:f["limits"]["maxOrders"]]]
        steps = [("list_waiting_orders", {"facility": f["facilityCode"]}),
                 ("propose_wave", {"facility": f["facilityCode"], "orders": take, "rationale": "Simulated advice: " + ("the urgent orders go in one wave, the others wait." if urgent else "every order that waits goes in one wave.")})]
        return text + "\n\n" + "\n".join(f"simulate:tool {n} {json.dumps(a)}" for n, a in steps)

    @staticmethod
    def advice(tool: str, args: dict) -> str:
        return "RELEASE_WAVE" if tool == "propose_wave" else "OTHER"

    # ---------------------------------------------------------------------------------------------- the result
    def outcome(self, c: Client, case: dict, facts: dict, result_ref: str | None) -> Outcome:
        f = facts
        if result_ref is None:
            if f["free"]:
                return Outcome(waiting_for=f"{orders(f['free'])} still wait at {f['facilityCode']}")
            return Outcome("NOTHING_WAITS", f"No order that can be picked waits at {f['facilityCode']} any more.", f["facilityCode"])
        number = result_ref.split(" ")[1]
        w = c.get(WH, "/api/v1/waves/" + quote(number, safe=""))
        n = w["orderCounts"]
        if w["status"] == "RELEASING":
            return Outcome(attention=f"The release of wave {number} stopped halfway: {orders(n['PLANNED'])} still to go. Open the wave in the warehouse and release it again.")
        if w["status"] != "RELEASED":
            return Outcome(attention=f"No order of wave {number} could go to picking. The wave shows the reason per order. Ask Quinn again, or close the case.")
        left = f" {orders(n['REFUSED'])} could not go; the wave shows why." if n["REFUSED"] else ""
        rest = f" {orders(f['free'])} still wait." if f["free"] else ""
        return Outcome("WAVE_RELEASED", f"Wave {number} is released: {orders(n['RELEASED'])} went to picking at {f['facilityCode']}.{left}{rest}", number)

    elsewhere = "The orders went to picking."

    def links(self, ui: dict[str, str], case: dict) -> list[dict]:
        return [{"label": f"Waiting at {case['source_number']}", "url": f"{ui.get(WH, '')}/ui/waves/plan?facility={quote(case['source_number'], safe='')}"}]

    def result_url(self, ui: dict[str, str], ref: str | None) -> str | None:
        parts = (ref or "").split(" ")
        return f"{ui.get(WH, '')}/ui/waves/{quote(parts[1], safe='')}" if len(parts) > 1 and parts[0] == "wave" else None
