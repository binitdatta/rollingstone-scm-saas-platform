"""What the gateway offers: one MCP server per domain and the tools on each.

The code is the source of the catalog; the registry tables (mcp_server, server_version, tool_definition, tool_version,
tool_permission, tool_policy, active_tool) are its tenant-scoped, versioned record. A change to a tool's name,
description, input schema, effect or permissions changes the server's manifest hash, which makes a new server version at
the next start (see registry.py).
"""
from __future__ import annotations

from dataclasses import dataclass, field

READ = "READ"            # calls a GET of the domain service with the agent's exchanged token
PROPOSAL = "PROPOSAL"    # records a proposal for a human; changes nothing in the domain service


@dataclass(frozen=True)
class ServerSpec:
    code: str
    title: str
    description: str
    downstream: str          # key of Settings.downstreams
    instructions: str


@dataclass(frozen=True)
class ToolSpec:
    server: str
    name: str
    title: str
    description: str
    effect: str
    permissions: tuple[tuple[str, str, str], ...]     # (resource, action, scope) in the domain service
    timeout_seconds: int = 10
    max_result_bytes: int = 262144
    command_type: str | None = None                  # proposals: what a human would be approving
    target_service: str | None = None
    downstream: str | None = None                    # when it reads from another service than its server does

    @property
    def idempotent(self) -> bool:
        return self.effect == READ

    @property
    def approval_required(self) -> bool:
        return self.effect == PROPOSAL


SERVERS: dict[str, ServerSpec] = {
    "inventory": ServerSpec(
        "inventory", "Inventory", "Stock, availability, holds and inventory transactions from inventory-service.", "inventory",
        "Read-only access to the tenant's inventory: availability by facility/owner/item, stock balances by location and lot, "
        "holds, transactions, the differences stock counts found and reconciliations with other systems. To change something, call "
        "propose_inventory_adjustment, propose_variance_decision or propose_stock_count: each records a proposal that a person "
        "approves or rejects; nothing changes until then."),
    "orders": ServerSpec(
        "orders", "Orders", "Sales orders, fulfillment orders and backorders from order-management-service.", "order-management",
        "Read-only access to sales orders, their fulfillment orders and backorders. To stop an order, call propose_order_hold: "
        "it records a proposal for a person to decide; the order is not touched until then."),
    "procurement": ServerSpec(
        "procurement", "Procurement", "Purchase orders and expected receipts from purchase-order-service, supply options from supplier-service.", "purchase-order",
        "Read-only access to purchase orders, expected receipts and what suppliers offer. To buy, call propose_purchase_order: it records a proposal "
        "that a buyer approves or rejects in the approval inbox; no purchase order exists until then."),
    "warehouse": ServerSpec(
        "warehouse", "Warehouse", "Outbound orders waiting at a warehouse and waves from warehouse-outbound-service.", "warehouse-outbound",
        "Read-only access to the orders a warehouse still has to pick and to its waves. To send orders to picking together, call "
        "propose_wave: it records a proposal for a person to decide; no order goes to picking until then."),
}

TOOLS: list[ToolSpec] = [
    # ---- inventory
    ToolSpec("inventory", "get_item_availability", "Item availability",
             "Available-to-allocate quantity of one item in one facility: on hand, allocated, held, allocatable, with a breakdown "
             "by inventory status and by owner. Leave owner out unless you need one owner's stock and know its exact code.", READ, (("availability", "read", "tenant"),)),
    ToolSpec("inventory", "find_stock_by_facility", "Stock of an item in every facility",
             "Where one item is in stock: per facility the quantity on hand and the quantity that can still be allocated, in base units, the "
             "facility with most first. Use it to find another warehouse for an order that is short. Give the owner (the order's legal "
             "entity): an order can only use its own company's stock.", READ, (("availability", "read", "tenant"),)),
    ToolSpec("inventory", "list_stock_balances", "Stock balances",
             "Stock balances (item, location, lot, status, on hand, allocated, held, available), filtered by facility, owner, "
             "item, location, lot or inventory status. Paged, at most 50 rows per page.", READ, (("stock-balance", "read", "tenant"),)),
    ToolSpec("inventory", "list_inventory_holds", "Inventory holds",
             "Inventory holds (quality, damage, recall ...), filtered by status, hold type or a search text. Paged.", READ,
             (("hold", "read", "tenant"),)),
    ToolSpec("inventory", "list_inventory_transactions", "Inventory transactions",
             "Inventory transactions (RECEIVE, MOVE, ALLOCATE, ISSUE, ADJUST, HOLD, ...), newest first, filtered by type, time "
             "window or a search text. Paged.", READ, (("transaction", "read", "tenant"),)),
    ToolSpec("inventory", "propose_inventory_adjustment", "Propose an inventory adjustment",
             "Proposes a stock adjustment (positive or negative quantity) of exactly one stock balance - one item at one location, "
             "narrowed by lot, status or lpn when several balances are there - with a reason code and your rationale. The "
             "proposal waits for an inventory controller or warehouse manager in the approval inbox; approval creates an "
             "adjustment request in inventory-service, which a second person approves there before stock changes. A negative "
             "adjustment must not exceed the balance's available quantity (on hand minus allocated and held).", PROPOSAL,
             (("adjustment", "create", "tenant"),), command_type="inventory.adjustment.create", target_service="inventory-service"),
    ToolSpec("inventory", "list_count_variances", "Count differences",
             "Differences between what was counted and what the system held, newest first, filtered by status (OPEN waits for a "
             "decision), facility or item. Paged.", READ, (("count-variance", "read", "tenant"),)),
    ToolSpec("inventory", "get_count_variance", "Count difference",
             "One count difference with everything needed to judge it: counted and system quantity, the stock now, what moved since the "
             "count, other counting rounds, the same item's differences elsewhere in the same count (a plus here and a minus there means "
             "goods in the wrong place), the balance's latest movements, and whether it can be accepted or recounted.", READ,
             (("count-variance", "read", "tenant"),)),
    ToolSpec("inventory", "get_inventory_reconciliation", "Inventory reconciliation",
             "One comparison of our stock with another system's, by its run number: per owner and item our quantity (local), theirs "
             "(external) and the difference (external minus local).", READ, (("reconciliation", "read", "tenant"),)),
    ToolSpec("inventory", "propose_variance_decision", "Propose what to do with a count difference",
             "Proposes a decision about one OPEN count difference, with your rationale. ACCEPT: the count is right, so ask for the stock "
             "correction of the counted difference. RECOUNT: the count is doubtful, so send the location back to be counted again (only while "
             "the count is still released). An inventory controller or warehouse supervisor decides in the approval inbox. After ACCEPT a "
             "second person still approves the correction in inventory-service before stock changes.", PROPOSAL,
             (("count-variance", "decide", "tenant"),), command_type="inventory.variance.decide", target_service="inventory-service"),
    ToolSpec("inventory", "propose_stock_count", "Propose a stock count",
             "Proposes a count of 1-20 locations in one facility, of one item or of everything there, with your rationale. Use it when "
             "another system disagrees with our stock, or when a difference is doubtful and its count is already closed. An inventory "
             "controller or warehouse supervisor decides in the approval inbox; approval creates a PLANNED count, which a supervisor "
             "releases to the floor.", PROPOSAL,
             (("count-plan", "create", "tenant"),), command_type="inventory.count.create", target_service="inventory-service"),
    # ---- orders
    ToolSpec("orders", "get_sales_order", "Sales order",
             "One sales order by its number: status, customer, ship-to, lines with ordered/allocated/shipped quantities, "
             "fulfillment orders.", READ, (("sales-order", "read", "tenant"),)),
    ToolSpec("orders", "list_sales_orders", "Sales orders",
             "Sales orders filtered by status, channel, customer or a search text, newest first. Paged.", READ,
             (("sales-order", "read", "tenant"),)),
    ToolSpec("orders", "list_backorders", "Backorders", "Order lines waiting for stock (backordered quantity). Paged.", READ,
             (("backorder", "read", "tenant"),)),
    ToolSpec("orders", "list_fulfillment_orders", "Fulfillment orders",
             "Fulfillment orders (an order's part for one facility), filtered by status, facility or a search text. Paged.", READ,
             (("fulfillment-order", "read", "tenant"),)),
    ToolSpec("orders", "propose_order_hold", "Propose an order hold",
             "Proposes putting a sales order on hold (CREDIT, FRAUD, CUSTOMER or MANUAL), with a reason and your rationale. The "
             "order must exist, must not be shipped, closed or cancelled, and must not already have an active hold of that type. "
             "A person with the order-manager or finance-analyst role decides in the approval inbox; the order is not touched "
             "until then.", PROPOSAL,
             (("sales-order", "hold", "tenant"),), command_type="order.hold.place", target_service="order-management-service"),
    ToolSpec("orders", "propose_backorder_plan", "Propose what to do with a short order",
             "Proposes one plan for a sales order that waits for stock (open backorders), with your rationale. RESERVE_AGAIN: ask stock again "
             "at the warehouse the order ships from. OTHER_WAREHOUSE: reserve the short lines at another facility, which then ships that part "
             "by itself. SHIP_PART: release what is reserved to the warehouse now, the rest keeps waiting. WAIT: nothing can be done before "
             "stock arrives, record the day it is expected. An order manager decides in the approval inbox; the order is not touched until "
             "then.", PROPOSAL,
             (("backorder", "decide", "tenant"),), command_type="order.backorder.resolve", target_service="order-management-service"),
    # ---- procurement
    ToolSpec("procurement", "get_purchase_order", "Purchase order",
             "One purchase order by its number: status, supplier, ship-to facility, lines with ordered/received quantities, "
             "approvals.", READ, (("purchase-order", "read", "tenant"),)),
    ToolSpec("procurement", "list_purchase_orders", "Purchase orders",
             "Purchase orders filtered by status, supplier, buyer, item or a search text, newest first. Give item to find every order "
             "with that item on a line, DRAFT and APPROVED ones included (those are not in expected receipts yet): each order then "
             "lists the item's deliveries (facility, due date, ordered and open quantity), and itemTotals gives the item's quantities "
             "per order status and facility over all matching orders, not just this page. Use itemTotals, do not add up the rows or "
             "open the orders for quantities. Paged.", READ,
             (("purchase-order", "read", "tenant"),)),
    ToolSpec("procurement", "list_expected_receipts", "Expected receipts",
             "Open deliveries of orders the supplier already has, by facility, item and an expected-date window. Paged. totals gives, per "
             "item on the page, the open quantity over all matching deliveries: use it, do not add up the rows.", READ,
             (("expected-receipt", "read", "tenant"),)),
    ToolSpec("procurement", "find_supply_options", "Compare suppliers for an item",
             "Which suppliers can deliver a quantity of an item (in base units) to a facility, eligible and fastest first. Per supplier: the "
             "order quantity in its purchase unit, already raised to its minimum and order multiple, contract price and total, site, lead "
             "time, arrival date and free capacity. eligible=false options must not be ordered from; reasons says why.", READ,
             (("supplier-item", "read", "tenant"),), downstream="supplier"),
    ToolSpec("procurement", "propose_purchase_order", "Propose a purchase order",
             "Proposes a purchase order (supplier, ship-to facility, need-by date, 1-50 lines of item, quantity, unit) with your "
             "rationale. Organization, legal entity, supplier site, currency and order type default to those of the supplier's "
             "latest order. A buyer approves or rejects it in the approval inbox; approval creates a DRAFT purchase order that "
             "goes through purchase-order-service's own submit and approval.", PROPOSAL,
             (("purchase-order", "create", "tenant"),), command_type="purchase-order.create", target_service="purchase-order-service"),
    ToolSpec("warehouse", "list_waiting_orders", "Orders waiting to be picked",
             "The outbound orders of a facility that are not yet released to picking (at most 200), most urgent first: due within 24 hours, then "
             "priority (a lower number is more urgent), then ship-by date and age. blocked says why an order cannot go now (null: it can). Also the "
             "wave templates of the warehouse with their limits, and the pick work already released and not finished.", READ,
             (("outbound-order", "read", "tenant"),)),
    ToolSpec("warehouse", "list_waves", "Waves", "Waves of a facility, newest first, with how many of their orders were released, refused and picked. "
             "Paged.", READ, (("wave", "read", "tenant"),)),
    ToolSpec("warehouse", "get_wave", "One wave", "A wave with its orders, how far each one is, and why an order was refused.", READ,
             (("wave", "read", "tenant"),)),
    ToolSpec("warehouse", "propose_wave", "Propose a wave",
             "Proposes to release 1-50 waiting outbound orders of one facility to picking together, with your rationale. Name each order by its "
             "outboundNumber from list_waiting_orders; orders with blocked set are refused. template is optional: its limits then hold. A warehouse "
             "supervisor approves or rejects it in the approval inbox; approval plans the wave and releases it to picking at once.", PROPOSAL,
             (("wave", "release", "tenant"),), command_type="warehouse.wave.release", target_service="warehouse-outbound-service"),
]

TOOLS_BY_KEY: dict[tuple[str, str], ToolSpec] = {(t.server, t.name): t for t in TOOLS}

# Local profile: the demo agents' grants (tenant code -> agent client -> [(server, tool)]). Given once: a grant revoked
# later (UI, API, tests) is not given back at the next start.
_INV = [("inventory", t.name) for t in TOOLS if t.server == "inventory"]
_ORD = [("orders", t.name) for t in TOOLS if t.server == "orders"]
_PROC = [("procurement", t.name) for t in TOOLS if t.server == "procurement"]
_WH = [("warehouse", t.name) for t in TOOLS if t.server == "warehouse"]
DEV_GRANTS: dict[str, dict[str, list[tuple[str, str]]]] = {
    "ACME": {
        "scm-agent-acme-inventory-controller": _INV,
        "scm-agent-acme-buyer": _PROC + [("inventory", "get_item_availability"), ("inventory", "list_stock_balances")],
        "scm-agent-acme-order-desk": _ORD + [("inventory", "get_item_availability"), ("inventory", "find_stock_by_facility"),
                                             ("procurement", "list_expected_receipts")],
        "scm-agent-acme-wave-planner": _WH,
    },
    "GLOBEX": {
        "scm-agent-globex-buyer": _PROC,
    },
}


@dataclass
class ToolManifest:
    """A tool as the MCP server lists it, plus its governance data: the input of the hashes."""
    spec: ToolSpec
    input_schema: dict
    output_schema: dict | None = None
    extra: dict = field(default_factory=dict)

    def contract(self) -> dict:
        return {"name": self.spec.name, "title": self.spec.title, "description": self.spec.description,
                "inputSchema": self.input_schema, "outputSchema": self.output_schema, "effect": self.spec.effect,
                "idempotent": self.spec.idempotent, "permissions": [list(p) for p in self.spec.permissions],
                "commandType": self.spec.command_type}
