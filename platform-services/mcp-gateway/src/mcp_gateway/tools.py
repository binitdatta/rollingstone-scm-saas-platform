"""The three MCP servers and their tools.

Each tool function only describes its inputs (the MCP SDK turns the signature into the input schema) and says which GET
of the domain service answers it; Gateway.read / Gateway.propose do the authorization, token exchange, calls and the
ledger. Paths and query parameters are those of the Java services' REST APIs.
"""
from __future__ import annotations

import datetime as dt
from typing import Annotated, Any
from urllib.parse import quote

from mcp.server.auth.settings import AuthSettings
from mcp.server.mcpserver import Context, MCPServer
from mcp.server.mcpserver.exceptions import ToolError
from mcp.types import ToolAnnotations
from pydantic import BaseModel, Field

from .catalog import PROPOSAL, SERVERS, TOOLS, TOOLS_BY_KEY, ToolManifest
from .config import Settings
from .gateway import Call, Gateway, Proposal
from .security import AGENT_SCOPE, McpTokenVerifier
from . import VERSION

Code = Annotated[str, Field(min_length=1, max_length=64, pattern=r"^[A-Za-z0-9][A-Za-z0-9._\-]*$")]
Page = Annotated[int, Field(ge=0, le=1000, description="Page number, from 0")]
Size = Annotated[int, Field(ge=1, le=50, description="Rows per page, 1-50")]
Search = Annotated[str | None, Field(max_length=100, description="Free-text search")]
Rationale = Annotated[str, Field(min_length=10, max_length=2000,
                                 description="Why you propose this: the facts you saw (with numbers) and what you expect it to fix")]
RequestKey = Annotated[str | None, Field(max_length=128, pattern=r"^[A-Za-z0-9._:\-]+$",
                                         description="Optional idempotency key: the same key with the same arguments returns the "
                                                     "first proposal instead of making a second one")]


class PoLine(BaseModel):
    item: Code = Field(description="Item code")
    quantity: Annotated[float, Field(gt=0, le=1_000_000)] = Field(description="Quantity to order, in the unit below")
    uom: Annotated[str, Field(min_length=1, max_length=16)] = Field(description="Unit of measure, e.g. EA or CS24")


def opt(desc: str):
    return Field(default=None, description=desc)


def build_servers(gw: Gateway, settings: Settings, verifier: McpTokenVerifier) -> dict[str, MCPServer]:
    servers: dict[str, MCPServer] = {}
    for code, spec in SERVERS.items():
        servers[code] = MCPServer(
            f"scm-{code}", title=f"Rollingstone SCM {spec.title}", description=spec.description, instructions=spec.instructions,
            version=VERSION, token_verifier=verifier,
            auth=AuthSettings(issuer_url=settings.issuer, resource_server_url=f"{settings.public_url}/mcp/{code}",
                              required_scopes=[AGENT_SCOPE], scopes_supported=[], validate_token_resource=False),
            warn_on_duplicate_tools=True)

    def tool(server: str, name: str):
        spec = TOOLS_BY_KEY[(server, name)]
        ann = ToolAnnotations(readOnlyHint=spec.effect != PROPOSAL, destructiveHint=False, idempotentHint=spec.idempotent, openWorldHint=False)
        return servers[server].tool(name=name, title=spec.title, description=spec.description, annotations=ann)

    # ---------------------------------------------------------------- inventory
    @tool("inventory", "get_item_availability")
    async def get_item_availability(facility: Annotated[Code, Field(description="Facility code, e.g. DC-CHI")],
                                    owner: Annotated[Code, Field(description="Owner (enterprise) code of the stock")],
                                    item: Annotated[Code, Field(description="Item code")], ctx: Context) -> dict[str, Any]:
        return await gw.read(ctx, "inventory", "get_item_availability", {"facility": facility, "owner": owner, "item": item},
                             "/api/v1/availability", {"facility": facility, "owner": owner, "item": item})

    @tool("inventory", "list_stock_balances")
    async def list_stock_balances(ctx: Context, facility: Code | None = opt("Facility code"), owner: Code | None = opt("Owner code"),
                                  item: Code | None = opt("Item code"), location: Code | None = opt("Location code"),
                                  lot: Code | None = opt("Lot code"), status: Code | None = opt("Inventory status code, e.g. AVAILABLE"),
                                  page: Page = 0, size: Size = 25) -> dict[str, Any]:
        p = {"facility": facility, "owner": owner, "item": item, "location": location, "lot": lot, "status": status, "page": page, "size": size}
        return await gw.read(ctx, "inventory", "list_stock_balances", p, "/api/v1/stock-balances", p)

    @tool("inventory", "list_inventory_holds")
    async def list_inventory_holds(ctx: Context, status: Code | None = opt("Hold status, e.g. ACTIVE or RELEASED"),
                                   hold_type: Code | None = opt("Hold type"), q: Search = None, page: Page = 0, size: Size = 25) -> dict[str, Any]:
        args = {"status": status, "hold_type": hold_type, "q": q, "page": page, "size": size}
        return await gw.read(ctx, "inventory", "list_inventory_holds", args, "/api/v1/holds",
                             {"status": status, "type": hold_type, "q": q, "page": page, "size": size})

    @tool("inventory", "list_inventory_transactions")
    async def list_inventory_transactions(ctx: Context, type: Code | None = opt("Transaction type: RECEIVE, MOVE, ADJUST, STATUS_CHANGE, ALLOCATE, RELEASE_ALLOCATION, ISSUE, HOLD, RELEASE_HOLD, HU_MOVE or REVERSAL"),
                                          from_time: dt.datetime | None = opt("From (ISO-8601 date-time, UTC)"),
                                          to_time: dt.datetime | None = opt("To (ISO-8601 date-time, UTC)"),
                                          q: Search = None, page: Page = 0, size: Size = 25) -> dict[str, Any]:
        def ts(v):
            return None if v is None else (v if v.tzinfo else v.replace(tzinfo=dt.timezone.utc)).isoformat().replace("+00:00", "Z")
        args = {"type": type, "from_time": ts(from_time), "to_time": ts(to_time), "q": q, "page": page, "size": size}
        return await gw.read(ctx, "inventory", "list_inventory_transactions", args, "/api/v1/transactions",
                             {"type": type, "from": ts(from_time), "to": ts(to_time), "q": q, "page": page, "size": size})

    @tool("inventory", "propose_inventory_adjustment")
    async def propose_inventory_adjustment(facility: Annotated[Code, Field(description="Facility code")],
                                           owner: Annotated[Code, Field(description="Owner code of the stock")],
                                           item: Annotated[Code, Field(description="Item code")],
                                           location: Annotated[Code, Field(description="Location code where the stock is")],
                                           quantity_delta: Annotated[float, Field(ge=-1_000_000, le=1_000_000,
                                                                                  description="Change in the stock's base unit: + adds, - removes")],
                                           uom: Annotated[str, Field(min_length=1, max_length=16, description="The stock's base unit, e.g. EA")],
                                           reason_code: Annotated[Code, Field(description="Adjustment reason code, e.g. CYCLE-COUNT, DAMAGE")],
                                           rationale: Rationale, ctx: Context, lot: Code | None = opt("Lot code (for lot-controlled items)"),
                                           status: Code | None = opt("Inventory status code of the balance, e.g. AVAILABLE"),
                                           lpn: Code | None = opt("License plate (handling unit), when the stock is on one"),
                                           request_key: RequestKey = None) -> dict[str, Any]:
        if quantity_delta == 0:
            raise ToolError("quantity_delta must not be 0")
        args = {"facility": facility, "owner": owner, "item": item, "location": location, "lot": lot, "status": status, "lpn": lpn,
                "quantity_delta": quantity_delta, "uom": uom, "reason_code": reason_code, "rationale": rationale, "request_key": request_key}

        async def ground(g: Gateway, call: Call) -> Proposal:
            # inventory-service adjusts exactly one balance (one lot, status and handling unit at one location), and refuses
            # a write-off bigger than that balance's available quantity: the proposal is checked the same way.
            r = await g.fetch(call, "/api/v1/stock-balances", {"facility": facility, "owner": owner, "item": item, "location": location,
                                                               "lot": lot, "status": status, "lpn": lpn, "includeEmpty": "true",
                                                               "size": 50})
            if not r.ok:
                raise ToolError(f"inventory-service answered {r.status} when checking the stock: {r.problem()}")
            rows = (r.body or {}).get("content") or []
            if not rows:
                raise ToolError(f"No stock balance of {item} for owner {owner} at {location} in {facility}"
                                + "".join(f", {k} {v}" for k, v in (("lot", lot), ("status", status), ("lpn", lpn)) if v)
                                + ". Check the codes with list_stock_balances.")
            if len(rows) > 1:
                options = "; ".join(f"lot {x.get('lotCode') or '-'} / status {x.get('statusCode')} / lpn {x.get('lpn') or '-'}: "
                                    f"{float(x.get('onHand') or 0):g} on hand" for x in rows[:10])
                raise ToolError(f"{len(rows)} balances match ({options}). An adjustment changes exactly one: give lot, status "
                                "and/or lpn so that only one matches.")
            b = rows[0]
            if b.get("uom") and uom != b["uom"]:
                raise ToolError(f"uom must be the balance's base unit {b['uom']}, not {uom}")
            on_hand = float(b.get("onHand") or 0)
            available = float(b.get("available") if b.get("available") is not None else on_hand)
            if quantity_delta < 0 and -quantity_delta > available:
                raise ToolError(f"Cannot remove {-quantity_delta:g} {uom}: the balance has {on_hand:g} on hand, of which only "
                                f"{available:g} is available (not allocated or held)")
            where = ", ".join(f"{k} {v}" for k, v in (("lot", b.get("lotCode")), ("status", b.get("statusCode")), ("lpn", b.get("lpn"))) if v)
            return Proposal(
                summary=f"Adjust {item} at {location} ({facility}, owner {owner}{', ' + where if where else ''}) by {quantity_delta:+g} "
                        f"{uom}, reason {reason_code}",
                payload={"facility": facility, "owner": owner, "item": item, "location": location, "lot": b.get("lotCode"),
                         "status": b.get("statusCode"), "lpn": b.get("lpn"), "uom": uom, "quantityDelta": quantity_delta,
                         "reasonCode": reason_code, "balanceId": b.get("id"), "balanceVersionSeen": b.get("version"),
                         "observedOnHand": on_hand, "observedAvailable": available,
                         "intendedCall": {"method": "POST", "path": "/api/v1/adjustments",
                                          "body": {"balanceId": b.get("id"), "quantityDelta": quantity_delta, "reasonCode": reason_code}}},
                rationale=rationale)

        return await gw.propose(ctx, "inventory", "propose_inventory_adjustment", args, request_key, ground)

    # ---------------------------------------------------------------- orders
    @tool("orders", "get_sales_order")
    async def get_sales_order(order_number: Annotated[Code, Field(description="Sales order number, e.g. SO-100045")],
                              ctx: Context) -> dict[str, Any]:
        return await gw.read(ctx, "orders", "get_sales_order", {"order_number": order_number}, "/api/v1/orders/" + quote(order_number, safe=""))

    @tool("orders", "list_sales_orders")
    async def list_sales_orders(ctx: Context, status: Code | None = opt("Order status, e.g. PLACED, ALLOCATED, BACKORDERED, SHIPPED"),
                                channel: Code | None = opt("Sales channel, e.g. WEB"), customer: Code | None = opt("Customer code"),
                                q: Search = None, page: Page = 0, size: Size = 25) -> dict[str, Any]:
        p = {"status": status, "channel": channel, "customer": customer, "q": q, "page": page, "size": size}
        return await gw.read(ctx, "orders", "list_sales_orders", p, "/api/v1/orders", p)

    @tool("orders", "list_backorders")
    async def list_backorders(ctx: Context, page: Page = 0, size: Size = 25) -> dict[str, Any]:
        p = {"page": page, "size": size}
        return await gw.read(ctx, "orders", "list_backorders", p, "/api/v1/backorders", p)

    @tool("orders", "list_fulfillment_orders")
    async def list_fulfillment_orders(ctx: Context, status: Code | None = opt("Fulfillment status"), facility: Code | None = opt("Facility code"),
                                      q: Search = None, page: Page = 0, size: Size = 25) -> dict[str, Any]:
        p = {"status": status, "facility": facility, "q": q, "page": page, "size": size}
        return await gw.read(ctx, "orders", "list_fulfillment_orders", p, "/api/v1/fulfillment-orders", p)

    @tool("orders", "propose_order_hold")
    async def propose_order_hold(order_number: Annotated[Code, Field(description="Sales order number")],
                                 reason: Annotated[str, Field(min_length=3, max_length=200, description="Short reason shown on the order")],
                                 rationale: Rationale, ctx: Context, request_key: RequestKey = None) -> dict[str, Any]:
        args = {"order_number": order_number, "reason": reason, "rationale": rationale, "request_key": request_key}

        async def ground(g: Gateway, call: Call) -> Proposal:
            r = await g.fetch(call, "/api/v1/orders/" + quote(order_number, safe=""))
            if r.status == 404:
                raise ToolError(f"There is no sales order {order_number}")
            if not r.ok:
                raise ToolError(f"order-management-service answered {r.status} when checking the order: {r.problem()}")
            status = (r.body or {}).get("status")
            if status in ("SHIPPED", "CLOSED", "CANCELLED"):
                raise ToolError(f"Sales order {order_number} is {status}; it can no longer be held")
            return Proposal(summary=f"Hold sales order {order_number} ({status}): {reason}",
                            payload={"orderNumber": order_number, "orderStatusSeen": status, "revisionSeen": (r.body or {}).get("revision"),
                                     "reason": reason, "intendedCall": {"method": "POST", "path": f"/api/v1/orders/{order_number}/holds"}},
                            rationale=rationale)

        return await gw.propose(ctx, "orders", "propose_order_hold", args, request_key, ground)

    # ---------------------------------------------------------------- procurement
    @tool("procurement", "get_purchase_order")
    async def get_purchase_order(po_number: Annotated[Code, Field(description="Purchase order number, e.g. PO-261218-0001")],
                                 ctx: Context) -> dict[str, Any]:
        return await gw.read(ctx, "procurement", "get_purchase_order", {"po_number": po_number},
                             "/api/v1/purchase-orders/" + quote(po_number, safe=""))

    @tool("procurement", "list_purchase_orders")
    async def list_purchase_orders(ctx: Context, status: Code | None = opt("PO status, e.g. DRAFT, APPROVED, ISSUED, RECEIVED"),
                                   supplier: Code | None = opt("Supplier code"), buyer: Annotated[str | None, Field(max_length=100)] = opt("Buyer"),
                                   q: Search = None, page: Page = 0, size: Size = 25) -> dict[str, Any]:
        p = {"status": status, "supplier": supplier, "buyer": buyer, "q": q, "page": page, "size": size}
        return await gw.read(ctx, "procurement", "list_purchase_orders", p, "/api/v1/purchase-orders", p)

    @tool("procurement", "list_expected_receipts")
    async def list_expected_receipts(ctx: Context, facility: Code | None = opt("Ship-to facility code"),
                                     from_date: dt.date | None = opt("Expected from (YYYY-MM-DD)"),
                                     to_date: dt.date | None = opt("Expected to (YYYY-MM-DD)"),
                                     page: Page = 0, size: Size = 25) -> dict[str, Any]:
        args = {"facility": facility, "from_date": from_date and from_date.isoformat(), "to_date": to_date and to_date.isoformat(),
                "page": page, "size": size}
        return await gw.read(ctx, "procurement", "list_expected_receipts", args, "/api/v1/expected-receipts",
                             {"facility": facility, "from": args["from_date"], "to": args["to_date"], "page": page, "size": size})

    @tool("procurement", "propose_purchase_order")
    async def propose_purchase_order(supplier: Annotated[Code, Field(description="Supplier code")],
                                     facility: Annotated[Code, Field(description="Ship-to facility code")],
                                     need_by_date: Annotated[dt.date, Field(description="Date the goods are needed (YYYY-MM-DD), today or later")],
                                     lines: Annotated[list[PoLine], Field(min_length=1, max_length=50, description="1-50 order lines")],
                                     rationale: Rationale, ctx: Context, request_key: RequestKey = None) -> dict[str, Any]:
        if need_by_date < dt.datetime.now(dt.timezone.utc).date():
            raise ToolError("need_by_date is in the past")
        seen = set()
        for ln in lines:
            if (ln.item, ln.uom) in seen:
                raise ToolError(f"Item {ln.item} ({ln.uom}) appears twice; use one line per item and unit")
            seen.add((ln.item, ln.uom))
        plain = [{"item": ln.item, "quantity": ln.quantity, "uom": ln.uom} for ln in lines]
        args = {"supplier": supplier, "facility": facility, "need_by_date": need_by_date.isoformat(), "lines": plain, "rationale": rationale,
                "request_key": request_key}

        async def ground(g: Gateway, call: Call) -> Proposal:
            return Proposal(summary=f"Purchase order to {supplier} for {facility}, need by {need_by_date.isoformat()}: "
                                    + ", ".join(f"{x['quantity']:g} {x['uom']} {x['item']}" for x in plain[:5])
                                    + (f" and {len(plain) - 5} more line(s)" if len(plain) > 5 else ""),
                            payload={"supplier": supplier, "facility": facility, "needByDate": need_by_date.isoformat(), "lines": plain,
                                     "intendedCall": {"method": "POST", "path": "/api/v1/purchase-orders"}},
                            rationale=rationale)

        return await gw.propose(ctx, "procurement", "propose_purchase_order", args, request_key, ground)

    return servers


async def manifests(servers: dict[str, MCPServer]) -> dict[str, list[ToolManifest]]:
    """The tools as each server lists them (input schemas from the SDK), checked against the catalog."""
    out: dict[str, list[ToolManifest]] = {}
    for code, server in servers.items():
        listed = {t.name: t for t in await server.list_tools()}
        wanted = [t for t in TOOLS if t.server == code]
        if set(listed) != {t.name for t in wanted}:
            raise RuntimeError(f"MCP server {code} lists {sorted(listed)}, the catalog says {sorted(t.name for t in wanted)}")
        out[code] = [ToolManifest(spec=t, input_schema=_dump(listed[t.name], "input_schema"),
                                  output_schema=_dump(listed[t.name], "output_schema")) for t in wanted]
    return out


def _dump(tool, attr: str):
    v = getattr(tool, attr, None)
    if v is None:
        return None
    return v if isinstance(v, dict) else v.model_dump(mode="json", by_alias=True, exclude_none=True)
