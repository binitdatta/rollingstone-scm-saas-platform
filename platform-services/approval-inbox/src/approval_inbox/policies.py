"""The actions the inbox can carry out, and the approval policies that govern them.

ACTIONS     one entry per command type mcp-gateway proposes: the service and the only call it may make (method + path
            pattern: a proposal naming any other call is refused), the size of a request (a purchase order's total
            quantity, an adjustment's absolute quantity) and what the domain service's answer created.
DEFAULTS    the policies every ACTIVE tenant starts with. A policy applies to one command type from a size on
            (min_magnitude); the matching ACTIVE policy with the highest min_magnitude wins. It has ordered stages; each
            stage names the roles that may decide it (any one of them) and how many different people must approve
            (quorum). One person decides at most once per request. Approval of the last stage carries the action out as
            the person whose approval completed it, so that stage's roles must be allowed to do it in the domain service.

Editing a policy writes a new version (approval_policy is never updated in place apart from being archived): requests
keep the version they started with.
"""
from __future__ import annotations

import re
from dataclasses import dataclass
from decimal import Decimal
from typing import Any, Callable

ROLE = re.compile(r"^[a-z][a-z0-9-]{1,63}$")


@dataclass(frozen=True)
class Action:
    command_type: str
    target_service: str
    label: str
    method: str
    path: re.Pattern
    magnitude: Callable[[dict], Decimal]
    scopes: Callable[[dict], list[tuple[str, str]]]
    impact: Callable[[dict], tuple[str, int, str, Decimal | None]]
    result: Callable[[dict, Any], tuple[str, str]]          # (result_ref, ui path in the target service)
    executor_roles: frozenset[str] = frozenset()            # roles the target service lets make the call (tenant-admin aside)


def _d(v: Any) -> Decimal:
    try:
        return Decimal(str(v))
    except Exception:
        return Decimal(0)


def _po_result(p: dict, body: Any) -> tuple[str, str]:
    n = (body or {}).get("poNumber") if isinstance(body, dict) else None
    status = (body or {}).get("status") if isinstance(body, dict) else None
    return (f"purchase order {n} ({status})" if n else "purchase order created"), (f"/ui/orders/{n}" if n else "/ui/orders")


def _adj_result(p: dict, body: Any) -> tuple[str, str]:
    n = (body or {}).get("adjustmentNumber") if isinstance(body, dict) else None
    status = (body or {}).get("status") if isinstance(body, dict) else None
    return (f"adjustment request {n} ({status})" if n else "adjustment requested"), (f"/ui/adjustments/{n}" if n else "/ui/adjustments")


def _variance_result(p: dict, body: Any) -> tuple[str, str]:
    plan = p.get("planNumber")
    adj = None
    for task in (body or {}).get("taskList") or [] if isinstance(body, dict) else []:
        for o in task.get("observations") or []:
            if o.get("varianceId") == p.get("varianceId"):
                adj = o.get("adjustmentNumber")
    if adj:
        return f"adjustment request {adj} (PENDING_APPROVAL)", f"/ui/adjustments/{adj}"
    return f"recount of {p.get('location')} in count {plan}", f"/ui/counts/{plan}"


def _count_result(p: dict, body: Any) -> tuple[str, str]:
    n = (body or {}).get("planNumber") if isinstance(body, dict) else None
    status = (body or {}).get("status") if isinstance(body, dict) else None
    return (f"count {n} ({status})" if n else "count planned"), (f"/ui/counts/{n}" if n else "/ui/counts")


def _hold_result(p: dict, body: Any) -> tuple[str, str]:
    order = p.get("orderNumber")
    return f"{p.get('holdType', 'MANUAL')} hold on sales order {order}", f"/ui/orders/{order}"


def _backorder_result(p: dict, body: Any) -> tuple[str, str]:
    order, plan = p.get("orderNumber"), p.get("plan")
    if plan == "SHIP_PART":
        text = f"reserved part of sales order {order} sent to the warehouse"
    elif plan == "WAIT":
        text = f"sales order {order} waits for stock until {p.get('expectedOn')}"
    else:
        text = f"stock asked again for sales order {order}" + (f" at {p['facility']}" if p.get("facility") else "")
    return text, f"/ui/orders/{order}"


def _wave_result(p: dict, body: Any) -> tuple[str, str]:
    b = body if isinstance(body, dict) else {}
    number, n = b.get("waveNumber"), b.get("orderCounts") or {}
    if not number:
        return "wave released", "/ui/waves"
    refused = f", {n['REFUSED']} refused" if n.get("REFUSED") else ""
    return f"wave {number} ({b.get('status')}): {n.get('RELEASED', 0)} of {p.get('orderCount')} orders to picking{refused}", f"/ui/waves/{number}"


ACTIONS: dict[str, Action] = {
    "purchase-order.create": Action(
        "purchase-order.create", "purchase-order-service", "Purchase order", "POST", re.compile(r"^/api/v1/purchase-orders$"),
        magnitude=lambda p: sum((_d(x.get("quantity")) for x in p.get("lines") or []), Decimal(0)),
        scopes=lambda p: [("SUPPLIER", str(p.get("supplier"))), ("FACILITY", str(p.get("facility")))]
        + [("ITEM", str(x.get("item"))) for x in (p.get("lines") or [])[:20]],
        impact=lambda p: ("PurchaseOrder", 0, "ORDER_QUANTITY", sum((_d(x.get("quantity")) for x in p.get("lines") or []), Decimal(0))),
        result=_po_result, executor_roles=frozenset({"procurement-buyer", "procurement-manager"})),
    "inventory.adjustment.create": Action(
        "inventory.adjustment.create", "inventory-service", "Inventory adjustment", "POST", re.compile(r"^/api/v1/adjustments$"),
        magnitude=lambda p: abs(_d(p.get("quantityDelta"))),
        scopes=lambda p: [("FACILITY", str(p.get("facility"))), ("ITEM", str(p.get("item"))), ("LOCATION", str(p.get("location")))],
        impact=lambda p: ("StockBalance", int(p.get("balanceId") or 0), "ON_HAND_CHANGE", _d(p.get("quantityDelta"))),
        result=_adj_result, executor_roles=frozenset({"warehouse-supervisor", "warehouse-manager", "inventory-controller"})),
    "inventory.variance.decide": Action(
        "inventory.variance.decide", "inventory-service", "Count difference", "POST",
        re.compile(r"^/api/v1/count-variances/[0-9]{1,18}/(accept|reject)$"),
        magnitude=lambda p: abs(_d(p.get("variance"))) if p.get("decision") == "ACCEPT" else Decimal(0),
        scopes=lambda p: [("FACILITY", str(p.get("facility"))), ("ITEM", str(p.get("item"))), ("LOCATION", str(p.get("location")))],
        impact=lambda p: ("CountVariance", int(p.get("varianceId") or 0), "ON_HAND_CHANGE" if p.get("decision") == "ACCEPT" else "RECOUNT",
                          _d(p.get("variance")) if p.get("decision") == "ACCEPT" else None),
        result=_variance_result, executor_roles=frozenset({"warehouse-supervisor", "warehouse-manager", "inventory-controller"})),
    "inventory.count.create": Action(
        "inventory.count.create", "inventory-service", "Stock count", "POST", re.compile(r"^/api/v1/count-plans$"),
        magnitude=lambda p: Decimal(0),
        scopes=lambda p: [("FACILITY", str(p.get("facility")))] + ([("ITEM", str(p["item"]))] if p.get("item") else [])
        + [("LOCATION", str(x)) for x in (p.get("locations") or [])[:20]],
        impact=lambda p: ("CountPlan", 0, "COUNT", None),
        result=_count_result, executor_roles=frozenset({"warehouse-supervisor", "warehouse-manager", "inventory-controller"})),
    "order.hold.place": Action(
        "order.hold.place", "order-management-service", "Order hold", "POST", re.compile(r"^/api/v1/orders/[A-Za-z0-9._%-]{1,64}/holds$"),
        magnitude=lambda p: Decimal(0),
        scopes=lambda p: [("SALES_ORDER", str(p.get("orderNumber")))],
        impact=lambda p: ("SalesOrder", 0, "ORDER_HOLD", None),
        result=_hold_result, executor_roles=frozenset({"order-manager", "finance-analyst"})),
    "order.backorder.resolve": Action(
        "order.backorder.resolve", "order-management-service", "Short order", "POST",
        re.compile(r"^/api/v1/orders/[A-Za-z0-9._%-]{1,64}/(reallocate|release|expected-supply)$"),
        magnitude=lambda p: _d(p.get("shortBaseUnits")),
        scopes=lambda p: [("SALES_ORDER", str(p.get("orderNumber")))] + ([("FACILITY", str(p["facility"]))] if p.get("facility") else [])
        + [("ITEM", str(x.get("item"))) for x in (p.get("lines") or [])[:20]],
        impact=lambda p: ("SalesOrder", 0, "SHORT_QUANTITY", _d(p.get("shortBaseUnits"))),
        result=_backorder_result, executor_roles=frozenset({"order-manager"})),
    "warehouse.wave.release": Action(
        "warehouse.wave.release", "warehouse-outbound-service", "Wave", "POST", re.compile(r"^/api/v1/waves/release$"),
        magnitude=lambda p: _d(p.get("orderCount")),
        scopes=lambda p: [("FACILITY", str(p.get("facility")))] + [("OUTBOUND_ORDER", str(x.get("order"))) for x in (p.get("orders") or [])[:20]],
        impact=lambda p: ("Wave", 0, "ORDERS_TO_PICKING", _d(p.get("orderCount"))),
        result=_wave_result, executor_roles=frozenset({"warehouse-supervisor", "warehouse-manager"})),
}


@dataclass(frozen=True)
class StageSpec:
    name: str
    roles: tuple[str, ...]
    quorum: int


@dataclass(frozen=True)
class PolicySpec:
    code: str
    command_type: str
    name: str
    risk_tier: str
    min_magnitude: Decimal
    timeout_seconds: int
    stages: tuple[StageSpec, ...]


DAY = 86400
DEFAULTS: list[PolicySpec] = [
    PolicySpec("PO-STANDARD", "purchase-order.create", "Purchase order", "STANDARD", Decimal(0), 3 * DAY,
               (StageSpec("Buyer", ("procurement-buyer", "procurement-manager"), 1),)),
    PolicySpec("PO-LARGE", "purchase-order.create", "Large purchase order (1,000 units or more)", "HIGH", Decimal(1000), 3 * DAY,
               (StageSpec("Buyer", ("procurement-buyer", "procurement-manager"), 1),
                StageSpec("Procurement manager", ("procurement-manager",), 1))),
    PolicySpec("ADJ-STANDARD", "inventory.adjustment.create", "Inventory adjustment", "STANDARD", Decimal(0), 3 * DAY,
               (StageSpec("Inventory control", ("inventory-controller", "warehouse-manager", "warehouse-supervisor"), 1),)),
    PolicySpec("ADJ-LARGE", "inventory.adjustment.create", "Large inventory adjustment (500 units or more)", "HIGH", Decimal(500), 3 * DAY,
               (StageSpec("Inventory control", ("inventory-controller", "warehouse-supervisor"), 1),
                StageSpec("Warehouse manager", ("warehouse-manager",), 1))),
    PolicySpec("VAR-STANDARD", "inventory.variance.decide", "Count difference", "STANDARD", Decimal(0), 3 * DAY,
               (StageSpec("Inventory control", ("inventory-controller", "warehouse-manager", "warehouse-supervisor"), 1),)),
    PolicySpec("VAR-LARGE", "inventory.variance.decide", "Large count difference (500 units or more)", "HIGH", Decimal(500), 3 * DAY,
               (StageSpec("Inventory control", ("inventory-controller", "warehouse-supervisor"), 1),
                StageSpec("Warehouse manager", ("warehouse-manager",), 1))),
    PolicySpec("COUNT-STANDARD", "inventory.count.create", "Stock count", "STANDARD", Decimal(0), 3 * DAY,
               (StageSpec("Inventory control", ("inventory-controller", "warehouse-manager", "warehouse-supervisor"), 1),)),
    PolicySpec("HOLD-STANDARD", "order.hold.place", "Order hold", "STANDARD", Decimal(0), 3 * DAY,
               (StageSpec("Order desk", ("order-manager", "finance-analyst"), 1),)),
    PolicySpec("BACKORDER-STANDARD", "order.backorder.resolve", "Short order", "STANDARD", Decimal(0), 3 * DAY,
               (StageSpec("Order manager", ("order-manager",), 1),)),
    PolicySpec("WAVE-STANDARD", "warehouse.wave.release", "Wave", "STANDARD", Decimal(0), DAY,
               (StageSpec("Warehouse supervisor", ("warehouse-supervisor", "warehouse-manager"), 1),)),
]
BY_CODE = {p.code: p for p in DEFAULTS}


def ensure_defaults(cur, tenant_id: str) -> int:
    """Insert, as version 1, each default policy the tenant has never had (an edited or archived one is left alone)."""
    added = 0
    for p in DEFAULTS:
        cur.execute("SELECT 1 FROM approval_policy WHERE tenant_id = %s AND policy_code = %s LIMIT 1", (tenant_id, p.code))
        if cur.fetchone():
            continue
        insert_version(cur, tenant_id, p.code, 1, p.command_type, p.name, p.risk_tier, p.min_magnitude, p.timeout_seconds,
                       [(s.name, s.roles, s.quorum) for s in p.stages], "approval-inbox")
        added += 1
    return added


def insert_version(cur, tenant_id: str, code: str, version: int, command_type: str, name: str, risk_tier: str, min_magnitude: Decimal,
                   timeout_seconds: int, stages: list[tuple[str, tuple[str, ...] | list[str], int]], by: str) -> int:
    quorum = sum(q for _, _, q in stages)
    cur.execute("INSERT INTO approval_policy (tenant_id, policy_code, version, command_type, name, risk_tier, min_magnitude, quorum, "
                "timeout_seconds, created_by, updated_by) VALUES (%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s)",
                (tenant_id, code, version, command_type, name, risk_tier, min_magnitude, quorum, timeout_seconds, by, by))
    pid = cur.lastrowid
    for i, (sname, roles, q) in enumerate(stages, start=1):
        cur.execute("INSERT INTO approval_stage (tenant_id, policy_id, sequence_no, name, required_role, quorum, created_by, updated_by) "
                    "VALUES (%s,%s,%s,%s,%s,%s,%s,%s)", (tenant_id, pid, i, sname, " ".join(roles), q, by, by))
    return pid


def match(cur, tenant_id: str, command_type: str, magnitude: Decimal) -> dict | None:
    cur.execute("SELECT * FROM approval_policy WHERE tenant_id = %s AND command_type = %s AND lifecycle_status = 'ACTIVE' "
                "AND min_magnitude <= %s ORDER BY min_magnitude DESC, id DESC LIMIT 1", (tenant_id, command_type, magnitude))
    return cur.fetchone()


def stages_of(cur, tenant_id: str, policy_id: int) -> list[dict]:
    cur.execute("SELECT * FROM approval_stage WHERE tenant_id = %s AND policy_id = %s ORDER BY sequence_no", (tenant_id, policy_id))
    return list(cur.fetchall())


def roles_of(stage: dict) -> set[str]:
    return set(str(stage["required_role"]).split())


# ---------------------------------------------------------------------------------------------------------- editing

class PolicyError(Exception):
    def __init__(self, status: int, code: str, message: str, violations: list[dict] | None = None):
        super().__init__(message)
        self.status = status
        self.code = code
        self.violations = violations or []


RISK_TIERS = ("STANDARD", "HIGH", "CRITICAL")


def validate(body: dict, command_type: str) -> tuple[str, str, Decimal, int, list[tuple[str, tuple[str, ...], int]]]:
    """The editable part of a policy: name, riskTier, minMagnitude, timeoutSeconds (1 h - 30 days), 1-5 stages of
    {name, roles (1-6 realm roles), quorum 1-5}. The last stage carries the action out, so each of its roles must be one
    the target service accepts for the call."""
    v: list[dict] = []
    name = str(body.get("name") or "").strip()
    if not 3 <= len(name) <= 200:
        v.append({"field": "name", "message": "3-200 characters"})
    tier = str(body.get("riskTier") or "STANDARD").upper()
    if tier not in RISK_TIERS:
        v.append({"field": "riskTier", "message": "one of " + ", ".join(RISK_TIERS)})
    try:
        minimum = Decimal(str(body.get("minMagnitude", 0)))
        if minimum < 0 or minimum > Decimal("999999999") or minimum != minimum.quantize(Decimal("0.000001")):
            raise ValueError
    except Exception:
        minimum = Decimal(0)
        v.append({"field": "minMagnitude", "message": "a number from 0 to 999999999 (6 decimals at most)"})
    try:
        timeout = int(body.get("timeoutSeconds", 3 * DAY))
        if not 3600 <= timeout <= 30 * DAY:
            raise ValueError
    except (TypeError, ValueError):
        timeout = 3 * DAY
        v.append({"field": "timeoutSeconds", "message": "3600 (1 hour) to 2592000 (30 days)"})
    raw = body.get("stages")
    stages: list[tuple[str, tuple[str, ...], int]] = []
    if not isinstance(raw, list) or not 1 <= len(raw) <= 5:
        v.append({"field": "stages", "message": "1-5 stages"})
        raw = []
    for i, st in enumerate(raw):
        f = f"stages[{i}]"
        if not isinstance(st, dict):
            v.append({"field": f, "message": "an object with name, roles and quorum"})
            continue
        sname = str(st.get("name") or "").strip()
        if not 2 <= len(sname) <= 100:
            v.append({"field": f + ".name", "message": "2-100 characters"})
        roles = st.get("roles")
        if isinstance(roles, str):
            roles = roles.replace(",", " ").split()
        if not isinstance(roles, list) or not 1 <= len(roles) <= 6 or not all(isinstance(r, str) and ROLE.match(r) for r in roles):
            v.append({"field": f + ".roles", "message": "1-6 realm role names (lower case, digits and dashes)"})
            roles = []
        try:
            q = int(st.get("quorum", 1))
            if not 1 <= q <= 5:
                raise ValueError
        except (TypeError, ValueError):
            q = 1
            v.append({"field": f + ".quorum", "message": "1-5 different approvers"})
        stages.append((sname, tuple(dict.fromkeys(roles)), q))
    action = ACTIONS.get(command_type)
    if stages and action is not None and stages[-1][1]:
        outside = [r for r in stages[-1][1] if r not in action.executor_roles]
        if outside:
            v.append({"field": f"stages[{len(stages) - 1}].roles",
                      "message": f"the last stage carries the action out in {action.target_service}, which lets only "
                                 + ", ".join(sorted(action.executor_roles)) + " do it; not: " + ", ".join(outside)})
    if v:
        raise PolicyError(400, "VALIDATION_FAILED", "The policy is not valid", v)
    return name, tier, minimum, timeout, stages


def edit(cur, tenant_id: str, code: str, body: dict, by: str) -> tuple[dict, dict, int]:
    """A new ACTIVE version of policy `code`; the current one is archived. Returns (before, after, new id)."""
    cur.execute("SELECT * FROM approval_policy WHERE tenant_id = %s AND policy_code = %s AND lifecycle_status = 'ACTIVE' FOR UPDATE",
                (tenant_id, code))
    current = cur.fetchone()
    if current is None:
        raise PolicyError(404, "POLICY_NOT_FOUND", f"No active approval policy {code}")
    if "rowVersion" in body and str(body["rowVersion"]) != str(current["row_version"]):
        raise PolicyError(409, "STALE_POLICY", "The policy changed since you read it; reload and edit again")
    name, tier, minimum, timeout, stages = validate(body, current["command_type"])
    cur.execute("SELECT policy_code FROM approval_policy WHERE tenant_id = %s AND command_type = %s AND lifecycle_status = 'ACTIVE' "
                "AND policy_code <> %s AND min_magnitude = %s", (tenant_id, current["command_type"], code, minimum))
    clash = cur.fetchone()
    if clash:
        raise PolicyError(409, "THRESHOLD_TAKEN", f"Policy {clash['policy_code']} already applies from {minimum}; give another minimum")
    if minimum > 0:
        cur.execute("SELECT 1 FROM approval_policy WHERE tenant_id = %s AND command_type = %s AND lifecycle_status = 'ACTIVE' "
                    "AND policy_code <> %s AND min_magnitude = 0", (tenant_id, current["command_type"], code))
        if cur.fetchone() is None:
            raise PolicyError(409, "NO_BASE_POLICY", f"{code} is the only policy from 0 for {current['command_type']}: "
                                                     "every proposal needs a policy, so its minimum stays 0")
    before = {"version": current["version"], "name": current["name"], "riskTier": current["risk_tier"],
              "minMagnitude": str(current["min_magnitude"]), "timeoutSeconds": current["timeout_seconds"],
              "stages": [{"name": s["name"], "roles": str(s["required_role"]).split(), "quorum": s["quorum"]} for s in stages_of(cur, tenant_id, current["id"])]}
    cur.execute("UPDATE approval_policy SET lifecycle_status = 'ARCHIVED', row_version = row_version + 1, updated_by = %s "
                "WHERE tenant_id = %s AND id = %s", (by[:255], tenant_id, current["id"]))
    cur.execute("UPDATE approval_stage SET lifecycle_status = 'ARCHIVED', updated_by = %s WHERE tenant_id = %s AND policy_id = %s",
                (by[:255], tenant_id, current["id"]))
    pid = insert_version(cur, tenant_id, code, current["version"] + 1, current["command_type"], name, tier, minimum, timeout, stages, by[:255])
    after = {"version": current["version"] + 1, "name": name, "riskTier": tier, "minMagnitude": str(minimum), "timeoutSeconds": timeout,
             "stages": [{"name": n, "roles": list(r), "quorum": q} for n, r, q in stages]}
    return before, after, pid
