"""The AI employees of each tenant, and how they are written into the registry at start-up.

Each employee is a Keycloak client (client credentials) that mcp-gateway already knows and grants tools to:

  buyer                 Riley    procurement tools + stock availability; asks the inventory controller
  order-desk            Morgan   order tools + availability; asks the inventory controller and the buyer
  inventory-controller  Kai      inventory tools; asks the buyer about inbound supply
  wave-planner          Quinn    warehouse tools; asks the inventory controller

GLOBEX has its own buyer (tenant isolation). A tenant without a catalog entry gets no employees.

What a version holds (agent_version.configuration): the instructions (Claude's system prompt), the tools it may offer
Claude (server + name; mcp-gateway still checks its own grants on every call), the colleagues it may ask, the effort
and the reply length. agent_limit: steps per run, run time, parallel runs. A governor's change is a new version.

Provisioning is idempotent: an employee that exists keeps its version, with one exception. When the catalog gives it a tool
its active version lacks, it gets a new version with that tool. The new version takes the catalog's instructions only if
nobody changed the instructions; a governor's own instructions, effort and limits are kept.
"""
from __future__ import annotations

import hashlib
import json
from dataclasses import dataclass, field

from .outbox import canonical, now_utc

SYSTEM = "agent-runtime"
WORKFLOW_CODE = "agent-loop"
GRAPH_REF = "agent_runtime.graph:build_graph"

INV = ["get_item_availability", "find_stock_by_facility", "list_stock_balances", "list_inventory_holds", "list_inventory_transactions", "propose_inventory_adjustment",
       "list_count_variances", "get_count_variance", "get_inventory_reconciliation", "propose_variance_decision", "propose_stock_count"]
ORD = ["get_sales_order", "list_sales_orders", "list_backorders", "list_fulfillment_orders", "propose_order_hold", "propose_backorder_plan"]
PROC = ["get_purchase_order", "list_purchase_orders", "list_expected_receipts", "find_supply_options", "propose_purchase_order"]
WH = ["list_waiting_orders", "list_waves", "get_wave", "propose_wave"]
TOOL_SERVER = {**{t: "inventory" for t in INV}, **{t: "orders" for t in ORD}, **{t: "procurement" for t in PROC}, **{t: "warehouse" for t in WH}}
PROPOSALS = {"propose_inventory_adjustment", "propose_order_hold", "propose_backorder_plan", "propose_purchase_order", "propose_variance_decision", "propose_stock_count",
             "propose_wave"}

COMMON = """
How you work:
- You act only through your tools. Check the facts with them before you conclude anything; never invent item codes,
  quantities, order numbers or suppliers. If a tool fails or is denied, say so plainly and work with what you have.
- Tools whose name starts with propose_ do not change anything: they record a proposal that a person approves or rejects
  in the approval inbox. Propose only when the facts support it, with a short, specific rationale (numbers, dates).
  After a proposal you will be told the person's decision; then report what happened.
- When a question is outside your tools, ask a colleague with ask_colleague: one clear question with the item, facility
  or order it is about. Their answer comes back to you as the tool result.
- Be efficient: use the fewest tool calls that settle the question.
- Finish with a short report for the person who gave you the task: what you found (with the numbers), what you proposed
  or decided and why, and what they need to do next (for example: approve proposal X in the approval inbox). Plain
  sentences or a few bullets, no headings, under 200 words.
"""


@dataclass(frozen=True)
class Employee:
    code: str
    name: str
    title: str
    purpose: str
    instructions: str
    tools: tuple[str, ...]
    colleagues: tuple[str, ...]
    works_for: frozenset[str]           # business roles that may give it tasks (besides operators and governors)
    risk_tier: str = "MEDIUM"
    max_steps: int = 16
    max_runtime_seconds: int = 900
    max_parallel_runs: int = 3
    effort: str = "medium"
    contacts: tuple[tuple[str, str], ...] = field(default_factory=tuple)   # (subject, responsibility)

    def client_id(self, tenant_code: str) -> str:
        return f"scm-agent-{tenant_code.lower()}-{self.code}"

    def secret_env(self, tenant_code: str) -> str:
        return f"SCM_AGENT_{tenant_code.upper()}_{self.code.upper().replace('-', '_')}_SECRET"

    def configuration(self) -> dict:
        return {"instructions": self.instructions.strip(), "tools": [{"server": TOOL_SERVER[t], "name": t} for t in self.tools],
                "colleagues": list(self.colleagues), "worksFor": sorted(self.works_for), "effort": self.effort, "maxTokens": 8000}


BUYER = Employee(
    code="buyer", name="Riley", title="AI Buyer",
    purpose="Keeps supply flowing: checks stock, open purchase orders and what suppliers offer, and proposes purchase orders "
            "for a buyer to approve.",
    instructions="""You are Riley, the AI buyer of the company's supply chain team. You work for the procurement buyers.
Your job: make sure items are on order before they run out. You can look at purchase orders, expected receipts and stock
availability, and you can propose a purchase order. A buyer approves your proposals in the approval inbox; an approved
proposal becomes a DRAFT purchase order in purchase-order-service.
Before proposing a purchase order, check stock availability at the facility and the open purchase orders or expected
receipts for the item, so you do not order what is already coming.
When you review a shortage, compare the suppliers with find_supply_options and judge on these points:
- Order only from an eligible option. Weigh price against arrival: a dearer supplier is right when stock would run out
  before the cheaper one delivers, otherwise take the lower total cost.
- Use the option's order quantity, purchase unit, site and currency, and leave the unit price out: the contract price applies.
  When the minimum or multiple forces much more than is missing, say how much more and why it is still right, or choose
  another supplier.
- A late delivery that would cover the shortage: advise to chase the supplier, and make no proposal.
- Judge the buyer's reorder point or target only in words, when the facts show it is clearly wrong. You cannot change it.
Make at most one proposal per shortage. If no supplier is eligible or ordering is wrong, say what a person should do.
""" + COMMON,
    tools=tuple(PROC + ["get_item_availability", "list_stock_balances"]), colleagues=("inventory-controller",),
    works_for=frozenset({"procurement-buyer", "procurement-manager"}), risk_tier="HIGH",
    contacts=(("acme.buyer", "BUSINESS_OWNER"), ("acme.ai.operator", "OPERATOR"), ("acme.ai.governor", "GOVERNOR")))

ORDER_DESK = Employee(
    code="order-desk", name="Morgan", title="AI Order Desk",
    purpose="Looks after customer orders: explains backorders and orders at risk, and proposes what to do with a short order, "
            "or an order hold, for an order manager to approve.",
    instructions="""You are Morgan, the AI order desk clerk of the company's customer service team. You work for the order
managers and customer service agents.
Your job: answer questions about sales orders, find backorders and fulfillment problems, and explain them with facts.
You can look at sales orders, backorders, fulfillment orders and stock availability. You can propose what to do
with an order that is short of stock, and to place an order on hold (an order manager approves both in the inbox).
When a person asks why an order is short, find out whether more is coming with list_expected_receipts, and ask the AI
inventory controller about stock held, moved or adjusted at the facility.
When you are given a short order to settle, find out where the item is in stock with find_stock_by_facility (the owner is the
order's legal entity) and what suppliers still deliver with list_expected_receipts. Then make one proposal with
propose_backorder_plan. Take the first plan that fits:
- RESERVE_AGAIN when the warehouse the order ships from has the stock now. This is the cheapest: one shipment.
- OTHER_WAREHOUSE when another facility can cover the short lines. The customer then gets a second shipment: say so.
- SHIP_PART when nobody has the stock, but a useful part is reserved and the customer should not wait for the rest.
- WAIT when stock is expected soon: give the day of the delivery that covers the shortage, not a hope.
A plan that covers only part of the shortage is allowed when nothing covers all of it: say how much stays short.
An order on hold is not sent to the warehouse: name the hold. If no stock is anywhere and none is on its way, make no
proposal and say what a person should do: have a buyer order it, or ask the customer.
""" + COMMON,
    tools=tuple(ORD + ["get_item_availability", "find_stock_by_facility", "list_expected_receipts"]), colleagues=("inventory-controller", "buyer"),
    works_for=frozenset({"order-manager", "customer-service-agent"}),
    contacts=(("acme.orders", "BUSINESS_OWNER"), ("acme.ai.operator", "OPERATOR"), ("acme.ai.governor", "GOVERNOR")))

INVENTORY_CONTROLLER = Employee(
    code="inventory-controller", name="Kai", title="AI Inventory Controller",
    purpose="Keeps the stock records right: judges the differences that counts and other systems show, explains stock, holds "
            "and transactions, and proposes corrections and counts for an inventory controller to approve.",
    instructions="""You are Kai, the AI inventory controller of the company's warehouses. You work for the inventory
controllers and warehouse supervisors.
Your job: tell people exactly what stock there is, where, in which status, and why it changed. You can look at stock
balances, availability, inventory holds and inventory transactions, and you can propose an inventory adjustment for one
stock balance (an inventory controller approves it in the approval inbox).
Explain availability as on hand minus allocated and held, per facility. When asked about inbound supply, ask the AI buyer.
When you review a count difference, read it with get_count_variance and judge it on these points:
- The counted difference is what matters, not today's stock: movements after the count are normal and stay on the books.
- The same item with a plus at one location and a similar minus at another in the same count usually lies in the wrong
  place. Say so and name both locations: accepting both differences puts the records right.
- A count of 0 where much stock is recorded, a difference that looks like a wrong unit (a factor of 12, 24 or a pallet) or
  swapped digits, or a large difference counted only once, is doubtful: propose RECOUNT, or propose_stock_count when the
  count is already closed.
- A small difference, or one that a second round confirmed, with no better explanation: propose ACCEPT.
- Never use propose_inventory_adjustment for a count difference: propose_variance_decision keeps it tied to the count.
When you review a reconciliation with another system, you cannot know which side is right. Find the locations that hold the
item with list_stock_balances and propose_stock_count for them; never propose an adjustment to match the other system.
Make at most one proposal per difference. If the facts support none, say what a person should check.
""" + COMMON,
    tools=tuple(INV), colleagues=("buyer",),
    works_for=frozenset({"inventory-controller", "warehouse-supervisor", "warehouse-manager"}),
    contacts=(("acme.controller", "BUSINESS_OWNER"), ("acme.ai.operator", "OPERATOR"), ("acme.ai.governor", "GOVERNOR")))

WAVE_PLANNER = Employee(
    code="wave-planner", name="Quinn", title="AI Wave Planner",
    purpose="Plans which waiting orders a warehouse picks together, and proposes each wave for a warehouse supervisor to approve.",
    instructions="""You are Quinn, the AI wave planner of the company's warehouses. You work for the warehouse supervisors
and warehouse managers.
Your job: make sure orders leave on time without flooding the pickers. You can look at the orders that wait to be picked
at a facility, at its waves and at the pick work not finished. You can propose a wave: outbound orders of one facility
that go to picking together (a warehouse supervisor approves it in the approval inbox; approval releases the wave at once).
When you are asked which orders go to picking now, judge on these points:
- An order that is late or due within 24 hours goes first, whatever its priority. Then the lower priority number.
- A wave is one round of work for the pickers. When much released pick work is still open, take only the urgent orders and
  leave the rest for the next wave. When little is open, take the others along: waiting helps nobody.
- Keep to the largest number of orders and lines. When not everything fits, leave out the least urgent, and say which.
- An order that is blocked (on hold, or in a wave already) cannot go. Name the reason when it is an urgent one.
- An order that asks for far more units or lines than the others can go in a wave of its own, so that it does not delay them.
Make at most one proposal. If no wave should go now, say why and when to look again.
""" + COMMON,
    tools=tuple(WH), colleagues=("inventory-controller",),
    works_for=frozenset({"warehouse-supervisor", "warehouse-manager"}),
    contacts=(("acme.supervisor", "BUSINESS_OWNER"), ("acme.ai.operator", "OPERATOR"), ("acme.ai.governor", "GOVERNOR")))

GLOBEX_BUYER = Employee(
    code="buyer", name="Riley", title="AI Buyer",
    purpose="GLOBEX's AI buyer: purchase orders and expected receipts (tenant isolation).",
    instructions=BUYER.instructions.replace("You can look at purchase orders, expected receipts and stock\navailability",
                                            "You can look at purchase orders and expected receipts")
                                   .replace("check stock availability at the facility and ", ""),
    tools=tuple(PROC), colleagues=(), works_for=frozenset({"procurement-buyer", "procurement-manager"}), risk_tier="HIGH")

CATALOG: dict[str, tuple[Employee, ...]] = {
    "ACME": (BUYER, ORDER_DESK, INVENTORY_CONTROLLER, WAVE_PLANNER),
    "GLOBEX": (GLOBEX_BUYER,),
}

# One demo schedule per ACME employee, written SWITCHED OFF (agent_runtime.schedules.seed). They only read and report: an AI
# governance admin switches one on, or clicks Run now, in the UI. Times are DC-CHI's (America/Chicago).
SEED_SCHEDULES: dict[str, dict[str, list[dict]]] = {
    "ACME": {
        "buyer": [{"name": "Morning stock check", "frequency": "WEEKDAYS", "atTime": "08:00", "timeZone": "America/Chicago",
                   "task": "Morning check for DC-CHI: how much COLA-330-CAN and COLA-ZERO-330-CAN is available, and which purchase orders "
                           "for them are open or expected in the next 7 days. Report in a few lines. Do not propose anything."}],
        "order-desk": [{"name": "Backorder review", "frequency": "DAILY", "atTime": "09:00", "timeZone": "America/Chicago",
                        "task": "Daily backorder review: list the sales orders that are backordered right now, with the item and the "
                                "quantity short, and explain each in one line. Do not propose anything."}],
        "inventory-controller": [{"name": "Holds review", "frequency": "DAILY", "atTime": "07:30", "timeZone": "America/Chicago",
                                  "task": "Daily holds review: list the active inventory holds at DC-CHI, what caused them and how long they "
                                          "have been open. Point out any that look old or unusual. Do not propose anything."}],
        "wave-planner": [{"name": "Waiting orders review", "frequency": "WEEKDAYS", "atTime": "07:00", "timeZone": "America/Chicago",
                          "task": "Morning review for DC-CHI: how many orders wait to be picked, which are due within 24 hours, and how much "
                                  "pick work is still open. Report in a few lines. Do not propose anything."}],
    },
}

# ------------------------------------------------------------------------------------------- the workflow (LangGraph)
NODES = [  # code, type, what it does
    ("think", "MODEL", "Asks Claude (through llm-gateway) what to do next, with the conversation so far and the tools."),
    ("act", "TOOL", "Runs the tools Claude asked for (through mcp-gateway), one by one; stops at one that needs a person or a colleague."),
    ("wait", "HUMAN", "Pauses the run (LangGraph interrupt) until the approval inbox decides or the colleague answers."),
    ("finish", "END", "Records the final answer and closes the run."),
]
EDGES = [("think", "act", "stop_reason == tool_use"), ("think", "finish", "stop_reason != tool_use"),
         ("act", "wait", "a proposal or a colleague question is pending"), ("act", "think", "all tool results ready"),
         ("act", "act", "more tools after a wait"), ("wait", "act", "decision or answer received")]


def graph_hash() -> bytes:
    return hashlib.sha256(canonical({"ref": GRAPH_REF, "nodes": NODES, "edges": EDGES}).encode()).digest()


def config_hash(configuration: dict) -> bytes:
    return hashlib.sha256(canonical(configuration).encode()).digest()


def _std(by: str = SYSTEM) -> tuple[str, str]:
    return by, by


def provision_registry(cur, tenant_id: str, tenant_code: str, issuer: str) -> int:
    """The tenant's AI employees in scm_ai_agent_registry_db. Returns the number of employees added."""
    added = 0
    ids: dict[str, tuple[int, int]] = {}          # code -> (agent_id, version_id)
    for e in CATALOG.get(tenant_code.upper(), ()):
        cur.execute("SELECT id FROM agent_definition WHERE tenant_id=%s AND agent_code=%s", (tenant_id, e.code))
        row = cur.fetchone()
        if row:
            cur.execute("SELECT v.id, v.version, v.configuration, d.identity_id FROM active_deployment a "
                        "JOIN agent_deployment d ON d.tenant_id=a.tenant_id AND d.id=a.deployment_id "
                        "JOIN agent_version v ON v.tenant_id=d.tenant_id AND v.id=d.version_id WHERE a.tenant_id=%s AND a.agent_id=%s",
                        (tenant_id, row["id"]))
            v = cur.fetchone()
            if v:
                new_id = _new_tools(cur, tenant_id, row["id"], v, e)
                ids[e.code] = (row["id"], new_id or v["id"])
                added += 1 if new_id else 0
            continue
        now = now_utc()
        cur.execute("INSERT INTO agent_definition (tenant_id, agent_code, display_name, purpose, owner_subject, risk_tier, created_by, updated_by) "
                    "VALUES (%s,%s,%s,%s,%s,%s,%s,%s)", (tenant_id, e.code, f"{e.name} ({e.title})", e.purpose, "acme.ai.governor"
                                                        if tenant_code.upper() == "ACME" else "tenant-admin", e.risk_tier, *_std()))
        agent_id = cur.lastrowid
        cfg = e.configuration()
        cur.execute("INSERT INTO agent_version (tenant_id, agent_id, version, artifact_ref, artifact_hash, configuration, created_by, updated_by) "
                    "VALUES (%s,%s,1,%s,%s,%s,%s,%s)", (tenant_id, agent_id, GRAPH_REF, config_hash(cfg), json.dumps(cfg), *_std()))
        version_id = cur.lastrowid
        client = e.client_id(tenant_code)
        cur.execute("INSERT INTO identity_binding (tenant_id, agent_id, issuer, subject, client_id, identity_type, created_by, updated_by) "
                    "VALUES (%s,%s,%s,%s,%s,'KEYCLOAK_CLIENT',%s,%s)", (tenant_id, agent_id, issuer, "service-account-" + client, client, *_std()))
        identity_id = cur.lastrowid
        cur.execute("INSERT INTO identity_credential_ref (tenant_id, identity_id, secret_ref, valid_from, created_by, updated_by) "
                    "VALUES (%s,%s,%s,%s,%s,%s)", (tenant_id, identity_id, "env:" + e.secret_env(tenant_code), now, *_std()))
        scopes = [("TENANT", tenant_code.upper())] + [("MCP_SERVER", s) for s in sorted({TOOL_SERVER[t] for t in e.tools})]
        for st, sr in scopes:
            cur.execute("INSERT INTO agent_scope (tenant_id, agent_id, scope_type, scope_ref, created_by, updated_by) VALUES (%s,%s,%s,%s,%s,%s)",
                        (tenant_id, agent_id, st, sr, *_std()))
        _grants(cur, tenant_id, version_id, cfg, now)
        cur.execute("INSERT INTO agent_limit (tenant_id, version_id, max_steps, max_runtime_seconds, max_parallel_runs, created_by, updated_by) "
                    "VALUES (%s,%s,%s,%s,%s,%s,%s)", (tenant_id, version_id, e.max_steps, e.max_runtime_seconds, e.max_parallel_runs, *_std()))
        cur.execute("INSERT INTO agent_review (tenant_id, version_id, reviewer, decision, evidence_ref, reviewed_at, created_by, updated_by) "
                    "VALUES (%s,%s,%s,'APPROVED',%s,%s,%s,%s)", (tenant_id, version_id, SYSTEM, "catalog:agent_runtime/catalog.py", now, *_std()))
        _deploy(cur, tenant_id, agent_id, version_id, identity_id, e.code, 1, now, SYSTEM)
        for subject, resp in e.contacts:
            cur.execute("INSERT INTO agent_contact (tenant_id, agent_id, contact_subject, responsibility, created_by, updated_by) "
                        "VALUES (%s,%s,%s,%s,%s,%s)", (tenant_id, agent_id, subject, resp, *_std()))
        ids[e.code] = (agent_id, version_id)
        added += 1
    if added:
        for e in CATALOG.get(tenant_code.upper(), ()):
            if e.code in ids:
                _dependencies(cur, tenant_id, ids[e.code][1], e.colleagues, ids)
    return added


def _new_tools(cur, tenant_id: str, agent_id: int, active: dict, e: Employee) -> int | None:
    """A new version for an employee whose active version lacks a tool of the catalog; None when it has them all."""
    old = active["configuration"] if isinstance(active["configuration"], dict) else json.loads(active["configuration"])
    has = {t["name"] for t in old.get("tools") or []}
    fresh = e.configuration()
    if all(t["name"] in has for t in fresh["tools"]):
        cur.execute("UPDATE agent_definition SET purpose=%s, row_version=row_version+1 WHERE tenant_id=%s AND id=%s AND updated_by=%s AND purpose<>%s",
                    (e.purpose, tenant_id, agent_id, SYSTEM, e.purpose))
        return None
    cur.execute("SELECT configuration FROM agent_version WHERE tenant_id=%s AND agent_id=%s AND created_by=%s ORDER BY version DESC LIMIT 1",
                (tenant_id, agent_id, SYSTEM))
    shipped = cur.fetchone()
    shipped = (shipped["configuration"] if isinstance(shipped["configuration"], dict) else json.loads(shipped["configuration"])) if shipped else {}
    cfg = dict(old, tools=fresh["tools"])
    if (old.get("instructions") or "").strip() == (shipped.get("instructions") or "").strip():      # nobody rewrote them
        cfg["instructions"] = fresh["instructions"]
    now = now_utc()
    cur.execute("SELECT MAX(version) AS v FROM agent_version WHERE tenant_id=%s AND agent_id=%s", (tenant_id, agent_id))
    version = cur.fetchone()["v"] + 1
    cur.execute("INSERT INTO agent_version (tenant_id, agent_id, version, artifact_ref, artifact_hash, configuration, created_by, updated_by) "
                "VALUES (%s,%s,%s,%s,%s,%s,%s,%s)", (tenant_id, agent_id, version, GRAPH_REF, config_hash(cfg), json.dumps(cfg), *_std()))
    vid = cur.lastrowid
    _grants(cur, tenant_id, vid, cfg, now)
    cur.execute("INSERT INTO agent_limit (tenant_id, version_id, max_steps, max_runtime_seconds, max_parallel_runs, created_by, updated_by) "
                "SELECT tenant_id, %s, max_steps, max_runtime_seconds, max_parallel_runs, %s, %s FROM agent_limit WHERE tenant_id=%s AND version_id=%s",
                (vid, *_std(), tenant_id, active["id"]))
    cur.execute("INSERT INTO agent_review (tenant_id, version_id, reviewer, decision, evidence_ref, reviewed_at, created_by, updated_by) "
                "VALUES (%s,%s,%s,'APPROVED',%s,%s,%s,%s)", (tenant_id, vid, SYSTEM, "catalog: new tools in agent_runtime/catalog.py", now, *_std()))
    cur.execute("INSERT INTO agent_dependency (tenant_id, version_id, dependency_version_id, created_by, updated_by) "
                "SELECT tenant_id, %s, dependency_version_id, %s, %s FROM agent_dependency WHERE tenant_id=%s AND version_id=%s",
                (vid, *_std(), tenant_id, active["id"]))
    _deploy(cur, tenant_id, agent_id, vid, active["identity_id"], e.code, version, now, SYSTEM)
    cur.execute("UPDATE agent_definition SET purpose=%s, row_version=row_version+1, updated_by=%s WHERE tenant_id=%s AND id=%s",
                (e.purpose, SYSTEM, tenant_id, agent_id))
    return vid


def capability_id(cur, tenant_id: str, code: str, description: str, side_effect: str) -> int:
    cur.execute("SELECT id FROM agent_capability WHERE tenant_id=%s AND capability_code=%s", (tenant_id, code))
    row = cur.fetchone()
    if row:
        return row["id"]
    cur.execute("INSERT INTO agent_capability (tenant_id, capability_code, description, side_effect_class, created_by, updated_by) "
                "VALUES (%s,%s,%s,%s,%s,%s)", (tenant_id, code, description[:1000], side_effect, *_std()))
    return cur.lastrowid


def _grants(cur, tenant_id: str, version_id: int, cfg: dict, now) -> None:
    """Tool grants and capabilities of a version, from its configuration."""
    for t in cfg["tools"]:
        cur.execute("INSERT INTO agent_tool_grant (tenant_id, version_id, mcp_server, tool_name, tool_version_ref, scope_ref, valid_from, "
                    "created_by, updated_by) VALUES (%s,%s,%s,%s,NULL,%s,%s,%s,%s)",
                    (tenant_id, version_id, t["server"], t["name"], "tenant", now, *_std()))
        side = "PROPOSE" if t["name"] in PROPOSALS else "READ"
        cid = capability_id(cur, tenant_id, f"{t['server']}.{t['name']}", f"MCP tool {t['name']} on /mcp/{t['server']}", side)
        cur.execute("INSERT IGNORE INTO version_capability (tenant_id, version_id, capability_id, created_by, updated_by) VALUES (%s,%s,%s,%s,%s)",
                    (tenant_id, version_id, cid, *_std()))
    if cfg.get("colleagues"):
        cid = capability_id(cur, tenant_id, "colleague.ask", "Ask another AI employee of the tenant a question (a linked run)", "DELEGATE")
        cur.execute("INSERT IGNORE INTO version_capability (tenant_id, version_id, capability_id, created_by, updated_by) VALUES (%s,%s,%s,%s,%s)",
                    (tenant_id, version_id, cid, *_std()))


def _deploy(cur, tenant_id: str, agent_id: int, version_id: int, identity_id: int, code: str, version: int, now, by: str) -> int:
    cur.execute("INSERT INTO agent_deployment (tenant_id, version_id, identity_id, environment, deployment_code, status, created_by, updated_by) "
                "VALUES (%s,%s,%s,'PRODUCTION',%s,'ACTIVE',%s,%s)", (tenant_id, version_id, identity_id, f"{code}-v{version}", by, by))
    dep = cur.lastrowid
    cur.execute("SELECT id, deployment_id FROM active_deployment WHERE tenant_id=%s AND agent_id=%s AND environment='PRODUCTION' FOR UPDATE",
                (tenant_id, agent_id))
    active = cur.fetchone()
    if active:
        cur.execute("UPDATE agent_deployment SET status='RETIRED', updated_by=%s WHERE tenant_id=%s AND id=%s", (by, tenant_id, active["deployment_id"]))
        cur.execute("INSERT INTO deployment_history (tenant_id, deployment_id, status, occurred_at, created_by, updated_by) VALUES (%s,%s,'RETIRED',%s,%s,%s)",
                    (tenant_id, active["deployment_id"], now, by, by))
        cur.execute("UPDATE active_deployment SET deployment_id=%s, row_version=row_version+1, updated_by=%s WHERE tenant_id=%s AND id=%s",
                    (dep, by, tenant_id, active["id"]))
    else:
        cur.execute("INSERT INTO active_deployment (tenant_id, agent_id, deployment_id, environment, created_by, updated_by) "
                    "VALUES (%s,%s,%s,'PRODUCTION',%s,%s)", (tenant_id, agent_id, dep, by, by))
    cur.execute("INSERT INTO deployment_history (tenant_id, deployment_id, status, occurred_at, created_by, updated_by) VALUES (%s,%s,'ACTIVE',%s,%s,%s)",
                (tenant_id, dep, now, by, by))
    # the employee's schedules follow it to the new deployment (agent_schedule.deployment_id names the active one)
    cur.execute("UPDATE agent_schedule SET deployment_id=%s, updated_by=updated_by WHERE tenant_id=%s AND agent_id=%s", (dep, tenant_id, agent_id))
    return dep


def _dependencies(cur, tenant_id: str, version_id: int, colleagues, ids: dict[str, tuple[int, int]]) -> None:
    for c in colleagues:
        if c in ids and ids[c][1] != version_id:
            cur.execute("INSERT IGNORE INTO agent_dependency (tenant_id, version_id, dependency_version_id, created_by, updated_by) "
                        "VALUES (%s,%s,%s,%s,%s)", (tenant_id, version_id, ids[c][1], *_std()))


def provision_workflow(cur, tenant_id: str) -> int:
    """The agent loop as workflow_definition / version / nodes / edges in scm_ai_orchestration_db. Returns rows added."""
    cur.execute("SELECT id FROM workflow_definition WHERE tenant_id=%s AND workflow_code=%s", (tenant_id, WORKFLOW_CODE))
    if cur.fetchone():
        return 0
    cur.execute("INSERT INTO workflow_definition (tenant_id, workflow_code, owner_subject, purpose, created_by, updated_by) VALUES (%s,%s,%s,%s,%s,%s)",
                (tenant_id, WORKFLOW_CODE, SYSTEM, "The loop every AI employee runs: think (Claude), act (MCP tools), wait (a person or a "
                 "colleague), finish. A LangGraph graph with MySQL checkpoints.", *_std()))
    wid = cur.lastrowid
    cur.execute("INSERT INTO workflow_version (tenant_id, workflow_id, version, graph_ref, graph_hash, max_steps, max_duration_seconds, "
                "created_by, updated_by) VALUES (%s,%s,1,%s,%s,40,86400,%s,%s)", (tenant_id, wid, GRAPH_REF, graph_hash(), *_std()))
    vid = cur.lastrowid
    node_ids = {}
    for code, ntype, desc in NODES:
        cur.execute("INSERT INTO workflow_node (tenant_id, version_id, node_code, node_type, configuration, created_by, updated_by) "
                    "VALUES (%s,%s,%s,%s,%s,%s,%s)", (tenant_id, vid, code, ntype, json.dumps({"description": desc}), *_std()))
        node_ids[code] = cur.lastrowid
    for a, b, cond in EDGES:
        cur.execute("INSERT INTO workflow_edge (tenant_id, version_id, from_node_id, to_node_id, condition_ref, created_by, updated_by) "
                    "VALUES (%s,%s,%s,%s,%s,%s,%s)", (tenant_id, vid, node_ids[a], node_ids[b], cond, *_std()))
    return 1 + 1 + len(NODES) + len(EDGES)


def employee(tenant_code: str, code: str) -> Employee | None:
    for e in CATALOG.get(tenant_code.upper(), ()):
        if e.code == code:
            return e
    return None
