"""Kai, the AI inventory controller: what a case is, which question Kai gets, and when the result is final.

Plain rules only, no AI: this module costs nothing to run. Two kinds of case:
  COUNT_DIFFERENCE  a stock count found another quantity than the system holds (inventory-service count variance, OPEN).
  SYSTEM_MISMATCH   a reconciliation shows another system with another quantity (a line of a reconciliation, MISMATCHED).
"""
from __future__ import annotations

import json
import re
from dataclasses import dataclass, field
from datetime import datetime
from decimal import Decimal
from typing import Any

from .outbox import iso
from .peers import Client

INV = "inventory-service"
MAX_PAGES = 20          # 2,000 open differences: more than that is a data problem, and the look says so


@dataclass(frozen=True)
class Finding:
    subject_type: str
    subject_ref: int
    title: str
    units: Decimal
    facts: dict[str, Any]
    uom: str | None = None
    facility: str | None = None
    item: str | None = None
    location: str | None = None
    source_number: str | None = None
    open_key: str | None = None          # only one open case per key (None: the subject itself is enough)
    observed_at: str | None = None


@dataclass(frozen=True)
class Outcome:
    """Is the case finished? With `code` it is; `attention`: a person must decide how to go on; otherwise `waiting_for` says who has to do what."""
    code: str | None = None
    text: str = ""
    ref: str | None = None
    waiting_for: str | None = None
    attention: str | None = None


@dataclass(frozen=True)
class Found:
    findings: list[Finding] = field(default_factory=list)
    checked: int = 0
    incomplete: bool = False


def num(v: Any) -> Decimal:
    return Decimal(str(v if v is not None else 0))


def fmt(v: Any, sign: bool = False) -> str:
    d = num(v).normalize()
    d = d.quantize(Decimal(1)) if d == d.to_integral() else d
    return f"{d:+,f}" if sign else f"{d:,f}"


def when(v: str) -> datetime:
    return datetime.fromisoformat(v.replace("Z", "+00:00")).replace(tzinfo=None)


class Kai:
    key = "inventory"                    # folder of its migrations
    identity = ""                        # its service identity: scm-ai-workers-<tenant>
    source = INV
    peers = (INV, "agent-runtime", "llm-gateway")
    people = frozenset({"inventory-controller", "warehouse-supervisor", "warehouse-manager"})
    closes_undecided = True              # inventory-service itself refuses a decision that comes too late
    elsewhere = "Decided in inventory."
    texts = {
        "icon": "bi-boxes", "lead": "What Kai found, what waits for a person, and what came of it.", "cases": "One case per difference, from the finding to the result.",
        "watch": "When Kai looks, what counts as a difference, and how many tasks Kai may get.", "min": "Smallest difference (units)", "search": "Item, location, count or facility",
        "off": "Off: Kai looks only when a person presses Look now.", "since": "Counts and reconciliations since (UTC)"}
    code = "inventory-controller"        # the employee at agent-runtime
    name = "Kai"
    title = "AI Inventory Controller"
    objective = "STOCK_DIFFERENCES"
    types = {"COUNT_DIFFERENCE": "Count difference", "SYSTEM_MISMATCH": "Other system disagrees"}
    resolutions = {"STOCK_CORRECTED": "Stock corrected", "CORRECTION_REJECTED": "Correction rejected, stock unchanged",
                   "RECOUNT_ORDERED": "Sent back to be counted again", "RECOUNTED": "Counted again, this count no longer applies",
                   "COUNT_DONE": "New count done", "COUNT_CANCELLED": "New count cancelled", "ADVICE_REJECTED": "Advice rejected by a person",
                   "HANDLED_BY_PERSON": "Handled by a person"}
    advice_labels = {"ACCEPT": "Accept the count and correct the stock", "RECOUNT": "Count the location again", "NEW_COUNT": "Plan a new count",
                     "OTHER": "Another proposal"}

    # ---------------------------------------------------------------------------------------------- finding
    def find(self, c: Client, since: datetime, min_units: Decimal) -> Found:
        out: list[Finding] = []
        checked, incomplete = 0, False
        for page in range(MAX_PAGES + 1):
            if page == MAX_PAGES:
                incomplete = True
                break
            p = c.get(INV, "/api/v1/count-variances", status="OPEN", since=iso(since), page=page, size=100)
            for v in p["content"]:
                checked += 1
                diff = num(v.get("variance"))
                if diff and abs(diff) >= min_units:
                    out.append(self._difference(v, diff))
            if page + 1 >= p["totalPages"]:
                break
        for page in range(MAX_PAGES + 1):
            if page == MAX_PAGES:
                incomplete = True
                break
            p = c.get(INV, "/api/v1/reconciliations", page=page, size=100)
            for r in p["content"]:
                if not r.get("mismatched") or not r.get("finishedAt") or when(r["finishedAt"]) < since:
                    continue
                full = c.get(INV, "/api/v1/reconciliations/" + r["runNumber"])
                for line in full["lines"]:
                    checked += 1
                    diff = num(line["difference"])
                    if line["status"] == "MISMATCHED" and diff and abs(diff) >= min_units:
                        out.append(self._mismatch(full, line, diff))
            if page + 1 >= p["totalPages"]:
                break
        out.sort(key=lambda f: (-f.units, f.subject_type, f.subject_ref))
        return Found(out, checked, incomplete)

    def _difference(self, v: dict, diff: Decimal) -> Finding:
        return Finding("COUNT_DIFFERENCE", int(v["varianceId"]), f"{v['itemCode']} at {v['locationCode']}: {fmt(diff, True)} {v['uom']}", abs(diff), v, v["uom"],
                       v["facilityCode"], v["itemCode"], v["locationCode"], v["planNumber"], observed_at=v["countedAt"])

    def _mismatch(self, r: dict, line: dict, diff: Decimal) -> Finding:
        facts = {**line, "runNumber": r["runNumber"], "facilityCode": r["facilityCode"], "sourceSystem": r["sourceSystem"], "finishedAt": r["finishedAt"]}
        return Finding("SYSTEM_MISMATCH", int(line["lineId"]), f"{line['itemCode']} in {r['facilityCode']}: {r['sourceSystem']} has {fmt(diff, True)}", abs(diff),
                       facts, None, r["facilityCode"], line["itemCode"], None, r["runNumber"],
                       open_key="|".join(("mismatch", r["facilityCode"], str(line["ownerCode"]), line["itemCode"], r["sourceSystem"])), observed_at=r["finishedAt"])

    # ---------------------------------------------------------------------------------------------- the facts now
    def facts(self, c: Client, case: dict) -> dict:
        """Fresh facts of a count difference; a reconciliation line never changes."""
        if case["subject_type"] == "COUNT_DIFFERENCE":
            return c.get(INV, f"/api/v1/count-variances/{case['subject_ref']}")
        return case["facts"]

    def handled(self, case: dict, facts: dict) -> bool:
        """Did somebody decide it in inventory-service already?"""
        return case["subject_type"] == "COUNT_DIFFERENCE" and facts.get("status") != "OPEN"

    # ---------------------------------------------------------------------------------------------- the question
    def task(self, c: Client, case: dict, facts: dict, simulated: bool) -> str:
        if case["subject_type"] == "COUNT_DIFFERENCE":
            v = facts
            lot = f", lot {v['lotCode']}" if v.get("lotCode") else ""
            text = (f"Count difference {v['varianceId']} in {v['facilityCode']}: {v['itemCode']} at {v['locationCode']} (owner {v['ownerCode']}{lot}).\n"
                    f"Count {v['planNumber']}, round {v['round']}: counted {fmt(v['counted'])}, system {fmt(v['systemQty'])}, "
                    f"difference {fmt(v['variance'], True)} {v['uom']}.\n\n"
                    f"Find the most likely cause and advise what to do. Start with get_count_variance {v['varianceId']}; look at transactions, holds or "
                    "other locations only where they can change your advice.\n"
                    "Then make one proposal: propose_variance_decision (ACCEPT or RECOUNT), or propose_stock_count when the count is closed and the "
                    "difference is doubtful. A person decides. If the facts support no proposal, say what a person should check.\n"
                    "In the rationale, give the cause you think most likely, the facts it rests on, and what speaks against it.")
            sim = self._simulate_difference(v)
        else:
            f = case["facts"]
            text = (f"Reconciliation {f['runNumber']} of {f['facilityCode']} with {f['sourceSystem']}: item {f['itemCode']} (owner {f['ownerCode']}).\n"
                    f"We hold {fmt(f['local'])}, {f['sourceSystem']} holds {fmt(f['external'])}, difference {fmt(f['difference'], True)}.\n\n"
                    "Nobody knows yet which side is right. Look at the item's stock by location and at its latest transactions, and propose with "
                    "propose_stock_count to count the locations that can settle it. Do not propose an adjustment.\n"
                    "In the rationale, give the cause you think most likely, the facts it rests on, and why these locations.")
            sim = self._simulate_mismatch(c, f) if simulated else []
        return text + ("\n\n" + "\n".join(f"simulate:tool {n} {json.dumps(a)}" for n, a in sim) if simulated and sim else "")

    @staticmethod
    def _simulate_difference(v: dict) -> list[tuple[str, dict]]:
        """What the stand-in Claude is told to do (SIMULATED mode only): small or confirmed differences are accepted, the rest counted again."""
        diff, system = abs(num(v["variance"])), num(v["systemQty"])
        steps: list[tuple[str, dict]] = [("get_count_variance", {"variance_id": v["varianceId"]})]
        note = "Simulated advice: "
        if v.get("canAccept") and (v["round"] > 1 or diff * 10 <= system):
            steps.append(("propose_variance_decision", {"variance_id": v["varianceId"], "decision": "ACCEPT",
                                                        "rationale": note + "the difference is small, or a second round confirmed it."}))
        elif v.get("canRecount"):
            steps.append(("propose_variance_decision", {"variance_id": v["varianceId"], "decision": "RECOUNT",
                                                        "rationale": note + "a large difference that was counted only once is doubtful."}))
        else:
            steps.append(("propose_stock_count", {"facility": v["facilityCode"], "locations": [v["locationCode"]], "item": v["itemCode"],
                                                  "rationale": note + "the difference is doubtful and its count is closed."}))
        return steps

    @staticmethod
    def _simulate_mismatch(c: Client, f: dict) -> list[tuple[str, dict]]:
        rows = c.get(INV, "/api/v1/stock-balances", facility=f["facilityCode"], item=f["itemCode"], size=50)["content"]
        places = list(dict.fromkeys(r["locationCode"] for r in rows if r.get("locationCode")))[:20]
        return [("propose_stock_count", {"facility": f["facilityCode"], "locations": places, "item": f["itemCode"],
                                         "rationale": "Simulated advice: only a count shows which of the two systems is right."})] if places else []

    @staticmethod
    def advice(tool: str, args: dict) -> str:
        if tool == "propose_variance_decision":
            return "ACCEPT" if args.get("decision") == "ACCEPT" else "RECOUNT"
        return "NEW_COUNT" if tool == "propose_stock_count" else "OTHER"

    # ---------------------------------------------------------------------------------------------- the result
    def outcome(self, c: Client, case: dict, facts: dict, result_ref: str | None) -> Outcome:
        """`result_ref`: what the approved proposal created, None when a person acted in inventory-service without it."""
        if m := re.search(r"\bcount (\S+) \(", result_ref or ""):
            number = m.group(1)
            status = c.get(INV, "/api/v1/count-plans/" + number)["status"]
            if status == "CLOSED":
                return Outcome("COUNT_DONE", f"Count {number} is done. Differences it found are cases of their own.", number)
            if status == "CANCELLED":
                return Outcome("COUNT_CANCELLED", f"Count {number} was cancelled.", number)
            return Outcome(waiting_for=f"Count {number} is {'planned: a supervisor releases it' if status == 'PLANNED' else 'on the floor'}")
        status = facts.get("status")
        if status == "ACCEPTED":
            adj, s = facts.get("adjustmentNumber"), facts.get("adjustmentStatus")
            if s == "APPROVED":
                return Outcome("STOCK_CORRECTED", f"Correction {adj} was approved: stock changed by {fmt(facts.get('variance'), True)} {facts.get('uom')}.", adj)
            if s == "REJECTED":
                return Outcome("CORRECTION_REJECTED", f"Correction {adj} was rejected by the second person: stock did not change.", adj)
            return Outcome(waiting_for=f"Correction {adj} waits for a second person's approval in inventory")
        if status == "REJECTED":
            return Outcome("RECOUNT_ORDERED", f"{facts.get('locationCode')} is counted again in {facts.get('planNumber')}. A difference found then is a new case.",
                           facts.get("planNumber"))
        if status in ("SUPERSEDED", "MATCHED"):
            return Outcome("RECOUNTED", "The location was counted again, so this count no longer applies.", facts.get("planNumber"))
        return Outcome(waiting_for="The approved action has not reached inventory yet")

    def links(self, ui: dict[str, str], case: dict) -> list[dict]:
        base = ui.get(INV, "")
        if case["subject_type"] == "COUNT_DIFFERENCE":
            return [{"label": f"Count {case['source_number']}", "url": f"{base}/ui/counts/{case['source_number']}"}]
        return [{"label": f"Reconciliation {case['source_number']}", "url": f"{base}/ui/reconciliations/{case['source_number']}"}]

    def result_url(self, ui: dict[str, str], ref: str | None) -> str | None:
        base = ui.get(INV, "")
        if m := re.search(r"adjustment request (\S+)", ref or ""):
            return f"{base}/ui/adjustments/{m.group(1)}"
        if m := re.search(r"\bcount (\S+)(?: \(|$)", ref or ""):
            return f"{base}/ui/counts/{m.group(1)}"
        return None
