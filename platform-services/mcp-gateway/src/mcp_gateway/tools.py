"""The four MCP servers and their tools.

Each tool function only describes its inputs (the MCP SDK turns the signature into the input schema) and says which GET
of the domain service answers it; Gateway.read / Gateway.propose do the authorization, token exchange, calls and the
ledger. Paths and query parameters are those of the Java services' REST APIs.
"""
from __future__ import annotations

import datetime as dt
from typing import Annotated, Any, Literal
from decimal import Decimal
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


def qty(v) -> str:
    """A quantity as people write it, never rounded and never 1e+06."""
    d = Decimal(str(v or 0))
    return f"{d.quantize(Decimal(1)) if d == d.to_integral_value() else d.normalize():f}"


class PoLine(BaseModel):
    item: Code = Field(description="Item code")
    quantity: Annotated[float, Field(gt=0, le=1_000_000)] = Field(description="Quantity to order, in the unit below")
    uom: Annotated[str, Field(min_length=1, max_length=16)] = Field(description="Unit of measure, e.g. EA or CS24")
    unit_price: Annotated[float | None, Field(gt=0, le=10_000_000)] = Field(
        default=None, description="Price per unit in the order's currency. Leave it out to use the supplier's contract price; give it when "
                                  "the quantity is below the contract's minimum or the item has no contract price")


def opt(desc: str):
    return Field(default=None, description=desc)


# What an agent needs to pick an order from a list; get_purchase_order has the rest.
PO_LIST_FIELDS = ("poNumber", "status", "supplierCode", "supplierSiteCode", "buyer", "orderDate", "grandTotal", "currencyCode", "itemDeliveries")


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
                                    item: Annotated[Code, Field(description="Item code")], ctx: Context,
                                    owner: Code | None = opt("Owner code of the stock, e.g. ACME-US. Default: the stock of every owner")) -> dict[str, Any]:
        return await gw.read(ctx, "inventory", "get_item_availability", {"facility": facility, "owner": owner, "item": item},
                             "/api/v1/availability", {"facility": facility, "owner": owner, "item": item})

    @tool("inventory", "find_stock_by_facility")
    async def find_stock_by_facility(item: Annotated[Code, Field(description="Item code")], ctx: Context,
                                     owner: Code | None = opt("Stock owner: the legal entity of the order")) -> dict[str, Any]:
        p = {"item": item, "owner": owner}
        return await gw.read(ctx, "inventory", "find_stock_by_facility", p, "/api/v1/availability/by-facility", p)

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
                                    f"{qty(float(x.get('onHand') or 0))} on hand" for x in rows[:10])
                raise ToolError(f"{len(rows)} balances match ({options}). An adjustment changes exactly one: give lot, status "
                                "and/or lpn so that only one matches.")
            b = rows[0]
            if b.get("uom") and uom != b["uom"]:
                raise ToolError(f"uom must be the balance's base unit {b['uom']}, not {uom}")
            on_hand = float(b.get("onHand") or 0)
            available = float(b.get("available") if b.get("available") is not None else on_hand)
            if quantity_delta < 0 and -quantity_delta > available:
                raise ToolError(f"Cannot remove {qty(-quantity_delta)} {uom}: the balance has {qty(on_hand)} on hand, of which only "
                                f"{qty(available)} is available (not allocated or held)")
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

    @tool("inventory", "list_count_variances")
    async def list_count_variances(ctx: Context, status: Annotated[Literal["OPEN", "ACCEPTED", "REJECTED", "SUPERSEDED"] | None,
                                                                   Field(description="OPEN: waits for a decision")] = "OPEN",
                                   facility: Code | None = opt("Facility code"), item: Code | None = opt("Item code"),
                                   page: Page = 0, size: Size = 25) -> dict[str, Any]:
        p = {"status": status, "facility": facility, "item": item, "page": page, "size": size}
        return await gw.read(ctx, "inventory", "list_count_variances", p, "/api/v1/count-variances", p)

    @tool("inventory", "get_count_variance")
    async def get_count_variance(variance_id: Annotated[int, Field(ge=1, description="Number of the count difference")], ctx: Context) -> dict[str, Any]:
        return await gw.read(ctx, "inventory", "get_count_variance", {"variance_id": variance_id}, f"/api/v1/count-variances/{variance_id}")

    @tool("inventory", "get_inventory_reconciliation")
    async def get_inventory_reconciliation(run_number: Annotated[Code, Field(description="Run number of the reconciliation")], ctx: Context) -> dict[str, Any]:
        return await gw.read(ctx, "inventory", "get_inventory_reconciliation", {"run_number": run_number},
                             "/api/v1/reconciliations/" + quote(run_number, safe=""))

    @tool("inventory", "propose_variance_decision")
    async def propose_variance_decision(variance_id: Annotated[int, Field(ge=1, description="Number of the count difference")],
                                        decision: Annotated[Literal["ACCEPT", "RECOUNT"], Field(description="ACCEPT the count, or RECOUNT the location")],
                                        rationale: Rationale, ctx: Context, request_key: RequestKey = None) -> dict[str, Any]:
        args = {"variance_id": variance_id, "decision": decision, "rationale": rationale, "request_key": request_key}

        async def ground(g: Gateway, call: Call) -> Proposal:
            r = await g.fetch(call, f"/api/v1/count-variances/{variance_id}")
            if r.status == 404:
                raise ToolError(f"There is no count difference {variance_id}")
            if not r.ok:
                raise ToolError(f"inventory-service answered {r.status} when checking the difference: {r.problem()}")
            v = r.body or {}
            if v.get("status") != "OPEN":
                raise ToolError(f"Count difference {variance_id} is {v.get('status')}: it is decided already")
            if v.get("variance") is None:
                raise ToolError(f"The quantities of count difference {variance_id} are hidden from you, so you cannot judge it")
            diff = float(v["variance"])
            if decision == "ACCEPT":
                if v.get("correctedSinceCount"):
                    raise ToolError("The stock was corrected after this count, so the difference may be fixed already: propose RECOUNT, or "
                                    "propose_stock_count if the count is closed")
                if v.get("adjustmentPending"):
                    raise ToolError(f"Correction {v['adjustmentPending']} of the same stock still waits for approval; it must be decided first")
                free = float((v.get("stockNow") or {}).get("available") or 0)
                if diff < 0 and -diff > free:
                    raise ToolError(f"Accepting would remove {qty(-diff)}, but only {qty(free)} is free now (the rest is allocated or held). "
                                    "Say so, and propose RECOUNT or explain what must be released first")
            elif not v.get("canRecount"):
                raise ToolError(f"Count {v.get('planNumber')} is {v.get('planStatus')}: nobody can recount in it any more. Use propose_stock_count "
                                "for a new count of the location")
            where = f"{v.get('itemCode')} at {v.get('locationCode')} ({v.get('facilityCode')}, owner {v.get('ownerCode')}" \
                    + (f", lot {v['lotCode']}" if v.get("lotCode") else "") + ")"
            facts = f"counted {qty(float(v.get('counted') or 0))}, system {qty(float(v.get('systemQty') or 0))}"
            return Proposal(
                summary=(f"Accept the count of {where}: {facts}, correct stock by {diff:+g} {v.get('uom')}" if decision == "ACCEPT"
                         else f"Recount {where}: {facts}, difference {diff:+g} {v.get('uom')}"),
                payload={"varianceId": variance_id, "decision": decision, "planNumber": v.get("planNumber"), "facility": v.get("facilityCode"),
                         "item": v.get("itemCode"), "location": v.get("locationCode"), "owner": v.get("ownerCode"), "lot": v.get("lotCode"),
                         "uom": v.get("uom"), "counted": v.get("counted"), "systemQty": v.get("systemQty"), "variance": v["variance"],
                         "movedSinceCount": v.get("movedSinceCount"), "round": v.get("round"),
                         "intendedCall": {"method": "POST",
                                          "path": f"/api/v1/count-variances/{variance_id}/{'accept' if decision == 'ACCEPT' else 'reject'}",
                                          "body": {"comment": "Proposed by the AI inventory controller, approved in the approval inbox"}}},
                rationale=rationale)

        return await gw.propose(ctx, "inventory", "propose_variance_decision", args, request_key, ground)

    @tool("inventory", "propose_stock_count")
    async def propose_stock_count(facility: Annotated[Code, Field(description="Facility code")],
                                  locations: Annotated[list[Code], Field(min_length=1, max_length=20, description="Location codes to count, 1-20")],
                                  rationale: Rationale, ctx: Context,
                                  item: Code | None = opt("Count only this item; leave out to count everything at the locations"),
                                  blind: Annotated[bool, Field(description="true: the counters do not see the system quantity (recommended)")] = True,
                                  request_key: RequestKey = None) -> dict[str, Any]:
        args = {"facility": facility, "locations": locations, "item": item, "blind": blind, "rationale": rationale, "request_key": request_key}

        async def ground(g: Gateway, call: Call) -> Proposal:
            if len(set(locations)) != len(locations):
                raise ToolError("A location is listed twice")
            unknown = []
            seen: dict[str, float] = {}
            for loc in locations:
                r = await g.fetch(call, "/api/v1/stock-balances", {"facility": facility, "location": loc, "includeEmpty": "true", "size": 50})
                if not r.ok:
                    raise ToolError(f"inventory-service answered {r.status} when checking {loc}: {r.problem()}")
                rows = (r.body or {}).get("content") or []
                if not rows:
                    unknown.append(loc)
                seen[loc] = sum(float(x.get("onHand") or 0) for x in rows if item is None or x.get("itemCode") == item)
            if unknown:
                raise ToolError(f"No stock was ever kept at {', '.join(unknown)} in {facility}. Take location codes from list_stock_balances.")
            body = {"facilityCode": facility, "countType": "BLIND" if blind else "SPOT", "locationCodes": locations, "itemCode": item}
            n = len(locations)
            return Proposal(
                summary=f"Count {item or 'all stock'} at {n} location{'' if n == 1 else 's'} in {facility}: {', '.join(locations[:4])}"
                        + (f" and {n - 4} more" if n > 4 else ""),
                payload={"facility": facility, "item": item, "locations": locations, "systemOnHandSeen": seen,
                         "intendedCall": {"method": "POST", "path": "/api/v1/count-plans", "body": body}},
                rationale=rationale)

        return await gw.propose(ctx, "inventory", "propose_stock_count", args, request_key, ground)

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
                                 rationale: Rationale, ctx: Context,
                                 hold_type: Annotated[Literal["CREDIT", "FRAUD", "CUSTOMER", "MANUAL"],
                                                      Field(description="Kind of hold: CREDIT, FRAUD, CUSTOMER or MANUAL")] = "MANUAL",
                                 reason_code: Annotated[Code, Field(description="Reason code stored on the hold, e.g. SUSPECTED-FRAUD")] = "AGENT-REVIEW",
                                 request_key: RequestKey = None) -> dict[str, Any]:
        args = {"order_number": order_number, "reason": reason, "hold_type": hold_type, "reason_code": reason_code, "rationale": rationale,
                "request_key": request_key}

        async def ground(g: Gateway, call: Call) -> Proposal:
            r = await g.fetch(call, "/api/v1/orders/" + quote(order_number, safe=""))
            if r.status == 404:
                raise ToolError(f"There is no sales order {order_number}")
            if not r.ok:
                raise ToolError(f"order-management-service answered {r.status} when checking the order: {r.problem()}")
            o = r.body or {}
            status = o.get("status")
            if status in ("SHIPPED", "CLOSED", "CANCELLED"):
                raise ToolError(f"Sales order {order_number} is {status}; it can no longer be held")
            if any(h.get("holdType") == hold_type and h.get("status") == "ACTIVE" for h in o.get("holds") or []):
                raise ToolError(f"Sales order {order_number} already has an active {hold_type} hold")
            body = {"holdType": hold_type, "reasonCode": reason_code.upper(), "comment": reason}
            return Proposal(summary=f"{hold_type} hold on sales order {order_number} ({status}): {reason}",
                            payload={"orderNumber": order_number, "orderStatusSeen": status, "revisionSeen": o.get("revision"),
                                     "holdType": hold_type, "reasonCode": body["reasonCode"], "reason": reason,
                                     "intendedCall": {"method": "POST", "path": f"/api/v1/orders/{quote(order_number, safe='')}/holds",
                                                      "body": body}},
                            rationale=rationale)

        return await gw.propose(ctx, "orders", "propose_order_hold", args, request_key, ground)

    @tool("orders", "propose_backorder_plan")
    async def propose_backorder_plan(order_number: Annotated[Code, Field(description="Sales order number")],
                                     plan: Annotated[Literal["RESERVE_AGAIN", "OTHER_WAREHOUSE", "SHIP_PART", "WAIT"], Field(description="What to do")],
                                     rationale: Rationale, ctx: Context,
                                     facility: Code | None = opt("OTHER_WAREHOUSE only: the facility that has the stock"),
                                     lines: Annotated[list[int] | None, Field(max_length=200, description="RESERVE_AGAIN and OTHER_WAREHOUSE: only these "
                                                                              "order lines; leave out for all short lines")] = None,
                                     expected_on: dt.date | None = opt("WAIT only: the day the stock is expected, YYYY-MM-DD"),
                                     request_key: RequestKey = None) -> dict[str, Any]:
        args = {"order_number": order_number, "plan": plan, "facility": facility, "lines": lines, "expected_on": expected_on and expected_on.isoformat(),
                "rationale": rationale, "request_key": request_key}

        async def ground(g: Gateway, call: Call) -> Proposal:
            if (plan == "OTHER_WAREHOUSE") != (facility is not None):
                raise ToolError("Give facility with OTHER_WAREHOUSE, and only then")
            if (plan == "WAIT") != (expected_on is not None):
                raise ToolError("Give expected_on with WAIT, and only then")
            if lines is not None and plan not in ("RESERVE_AGAIN", "OTHER_WAREHOUSE"):
                raise ToolError("lines goes with RESERVE_AGAIN and OTHER_WAREHOUSE only")
            if expected_on and expected_on < dt.datetime.now(dt.timezone.utc).date():
                raise ToolError(f"expected_on {expected_on.isoformat()} is in the past")
            path = "/api/v1/orders/" + quote(order_number, safe="")
            r = await g.fetch(call, path)
            if r.status == 404:
                raise ToolError(f"There is no sales order {order_number}")
            if not r.ok:
                raise ToolError(f"order-management-service answered {r.status} when checking the order: {r.problem()}")
            o = r.body or {}
            if o.get("status") in ("DRAFT", "SHIPPED", "CLOSED", "CANCELLED"):
                raise ToolError(f"Sales order {order_number} is {o['status']}: nothing waits for stock")
            short = {x["lineNumber"]: x for x in o.get("lines") or [] if float(x.get("backorderedQty") or 0) > 0}
            if not short:
                raise ToolError(f"Sales order {order_number} has no open backorders")
            if lines is not None and (not lines or set(lines) - set(short)):
                raise ToolError(f"Only lines {sorted(short)} of {order_number} are short")
            chosen = [short[n] for n in sorted(set(lines or short))]
            what = ", ".join(f"{qty(float(x['backorderedQty']))} {x.get('uomCode')} {x.get('itemCode')}" for x in chosen[:4]) + (f" and {len(chosen) - 4} more" if len(chosen) > 4 else "")
            free = {x["lineNumber"]: float(x.get("allocatedQty") or 0) - float(x.get("releasedQty") or 0) for x in o.get("lines") or []}
            ready = ", ".join(f"{qty(free[x['lineNumber']])} {x.get('uomCode')} {x.get('itemCode')}" for x in o.get("lines") or [] if free[x["lineNumber"]] > 0)
            if plan == "SHIP_PART":
                if not ready:
                    raise ToolError(f"{order_number} has no reserved stock that is not already with the warehouse, so there is no part to ship")
                if o.get("onHold"):
                    raise ToolError(f"{order_number} is on hold, so nothing can go to the warehouse until a person lifts the hold")
                body, step, summary = {"comment": "Part first, the rest waits for stock"}, "release", f"Send the reserved part of sales order {order_number} to the warehouse: {ready}. Still waiting: {what}"
            elif plan == "WAIT":
                body, step = {"expectedOn": expected_on.isoformat()}, "expected-supply"
                summary = f"Let sales order {order_number} wait for stock until {expected_on.isoformat()}: {what}"
            else:
                body, step = {"lineNumbers": sorted(set(lines)) if lines else None, "shipFromFacilityCode": facility}, "reallocate"
                summary = f"Reserve {what} for sales order {order_number} " + (f"at {facility}, which ships it by itself" if facility else "again at the warehouse it ships from")
            units = sum(float(x["backorderedQty"]) * float(x.get("baseUnitsPerUom") or 1) for x in chosen)
            return Proposal(summary=summary,
                            payload={"orderNumber": order_number, "orderStatusSeen": o.get("status"), "plan": plan, "facility": facility,
                                     "expectedOn": expected_on and expected_on.isoformat(), "shortBaseUnits": units,
                                     "lines": [{"line": x["lineNumber"], "item": x.get("itemCode"), "short": x["backorderedQty"], "uom": x.get("uomCode")} for x in chosen],
                                     "intendedCall": {"method": "POST", "path": f"{path}/{step}", "body": {k: v for k, v in body.items() if v is not None}}},
                            rationale=rationale)

        return await gw.propose(ctx, "orders", "propose_backorder_plan", args, request_key, ground)

    # ---------------------------------------------------------------- warehouse
    @tool("warehouse", "list_waiting_orders")
    async def list_waiting_orders(facility: Annotated[Code, Field(description="Facility code, e.g. DC-CHI")], ctx: Context) -> dict[str, Any]:
        return await gw.read(ctx, "warehouse", "list_waiting_orders", {"facility": facility}, "/api/v1/waves/candidates", {"facility": facility})

    @tool("warehouse", "list_waves")
    async def list_waves(ctx: Context, facility: Code | None = opt("Facility code"),
                         status: Annotated[Literal["PLANNED", "RELEASING", "RELEASED", "CANCELLED"] | None, Field(description="Wave status")] = None,
                         page: Page = 0, size: Size = 25) -> dict[str, Any]:
        p = {"facility": facility, "status": status, "page": page, "size": size}
        return await gw.read(ctx, "warehouse", "list_waves", p, "/api/v1/waves", p)

    @tool("warehouse", "get_wave")
    async def get_wave(wave_number: Annotated[Code, Field(description="Wave number, e.g. WV-261231-7K3QF2")], ctx: Context) -> dict[str, Any]:
        return await gw.read(ctx, "warehouse", "get_wave", {"wave_number": wave_number}, "/api/v1/waves/" + quote(wave_number, safe=""), {})

    @tool("warehouse", "propose_wave")
    async def propose_wave(facility: Annotated[Code, Field(description="Facility code, e.g. DC-CHI")],
                           orders: Annotated[list[Code], Field(min_length=1, max_length=50, description="The outboundNumber of each order of the wave")],
                           rationale: Rationale, ctx: Context, template: Code | None = opt("Wave template whose limits hold"),
                           request_key: RequestKey = None) -> dict[str, Any]:
        args = {"facility": facility, "orders": orders, "template": template, "rationale": rationale, "request_key": request_key}

        async def ground(g: Gateway, call: Call) -> Proposal:
            names = list(dict.fromkeys(orders))
            r = await g.fetch(call, "/api/v1/waves/candidates", {"facility": facility})
            if not r.ok:
                raise ToolError(f"warehouse-outbound-service answered {r.status} when checking the orders: {r.problem()}")
            b = r.body or {}
            rows = {o["outboundNumber"]: o for o in b.get("orders") or []}
            if missing := [n for n in names if n not in rows]:
                raise ToolError(f"Not waiting at {facility}: {', '.join(missing[:10])}. Take the numbers from list_waiting_orders.")
            if blocked := [f"{n} ({rows[n]['blocked']})" for n in names if rows[n].get("blocked")]:
                raise ToolError("These orders cannot go now: " + "; ".join(blocked[:10]))
            chosen = [rows[n] for n in names]
            limits, own = b.get("limits") or {}, None
            if template:
                own = next((t for t in b.get("templates") or [] if t.get("code") == template), None)
                if own is None:
                    raise ToolError(f"The warehouse of {facility} has no active wave template {template}")
            most = min(limits.get("maxOrders") or 50, (own or {}).get("maxOrders") or 50)
            most_lines = min(limits.get("maxOrderLines") or 500, (own or {}).get("maxOrderLines") or 500)
            lines = sum(int(o.get("lines") or 0) for o in chosen)
            if len(chosen) > most or lines > most_lines:
                raise ToolError(f"This wave has {len(chosen)} orders with {lines} lines; the most is {most} orders and {most_lines} lines")
            left = sum(1 for o in rows.values() if not o.get("blocked")) - len(chosen)
            units = sum(float(o.get("units") or 0) for o in chosen)
            first = min((o["shipBy"] for o in chosen if o.get("shipBy")), default=None)
            many = "" if len(chosen) == 1 else "s"
            return Proposal(summary=f"Release {len(chosen)} order{many} at {facility} to picking as one wave: {lines} line{'' if lines == 1 else 's'}, {qty(units)} unit{'' if units == 1 else 's'}"
                                    + (f", first ship-by {first[:16].replace('T', ' ')} UTC" if first else "") + (f". {left} waiting order{'' if left == 1 else 's'} stay behind" if left else ""),
                            payload={"facility": facility, "template": template, "orderCount": len(chosen), "lineCount": lines, "units": units, "leftWaiting": left,
                                     "orders": [{"order": o["outboundNumber"], "salesOrder": o.get("orderNumber"), "priority": o.get("priority"), "shipBy": o.get("shipBy"),
                                                 "lines": o.get("lines"), "units": o.get("units")} for o in chosen],
                                     "intendedCall": {"method": "POST", "path": "/api/v1/waves/release", "body": {k: v for k, v in {
                                         "facilityCode": facility, "templateCode": template, "outboundNumbers": names, "comment": "Proposed by the AI wave planner"}.items() if v}}},
                            rationale=rationale)

        return await gw.propose(ctx, "warehouse", "propose_wave", args, request_key, ground)

    # ---------------------------------------------------------------- procurement
    @tool("procurement", "get_purchase_order")
    async def get_purchase_order(po_number: Annotated[Code, Field(description="Purchase order number, e.g. PO-261218-0001")],
                                 ctx: Context) -> dict[str, Any]:
        return await gw.read(ctx, "procurement", "get_purchase_order", {"po_number": po_number},
                             "/api/v1/purchase-orders/" + quote(po_number, safe=""))

    @tool("procurement", "list_purchase_orders")
    async def list_purchase_orders(ctx: Context, status: Code | None = opt("PO status, e.g. DRAFT, APPROVED, ISSUED, RECEIVED"),
                                   supplier: Code | None = opt("Supplier code"), buyer: Annotated[str | None, Field(max_length=100)] = opt("Buyer"),
                                   item: Code | None = opt("Item code: only orders with this item on a line"),
                                   q: Annotated[str | None, Field(max_length=100, description="Part of an order number, supplier code, "
                                                                                              "item code or supplier SKU")] = None,
                                   page: Page = 0, size: Size = 25) -> dict[str, Any]:
        p = {"status": status, "supplier": supplier, "buyer": buyer, "item": item, "q": q, "page": page, "size": size}
        body = await gw.read(ctx, "procurement", "list_purchase_orders", p, "/api/v1/purchase-orders", p)
        return dict(body, content=[{k: r[k] for k in PO_LIST_FIELDS if k in r} for r in body.get("content") or []])

    @tool("procurement", "list_expected_receipts")
    async def list_expected_receipts(ctx: Context, facility: Code | None = opt("Ship-to facility code"),
                                     item: Code | None = opt("Item code"),
                                     from_date: dt.date | None = opt("Expected from (YYYY-MM-DD)"),
                                     to_date: dt.date | None = opt("Expected to (YYYY-MM-DD)"),
                                     page: Page = 0, size: Size = 25) -> dict[str, Any]:
        args = {"facility": facility, "item": item, "from_date": from_date and from_date.isoformat(), "to_date": to_date and to_date.isoformat(),
                "page": page, "size": size}
        return await gw.read(ctx, "procurement", "list_expected_receipts", args, "/api/v1/expected-receipts",
                             {"facility": facility, "item": item, "from": args["from_date"], "to": args["to_date"], "page": page, "size": size})

    @tool("procurement", "find_supply_options")
    async def find_supply_options(item: Annotated[Code, Field(description="Item code")],
                                  quantity: Annotated[float, Field(gt=0, le=100_000_000, description="Quantity needed, in the item's base unit")],
                                  facility: Annotated[Code, Field(description="Ship-to facility code")], ctx: Context) -> dict[str, Any]:
        body = await gw.read(ctx, "procurement", "find_supply_options", {"item": item, "quantity": quantity, "facility": facility},
                             f"/api/v1/items/{quote(item, safe='')}/sources", {"quantity": f"{quantity:.6f}".rstrip("0").rstrip("."), "destination": facility})
        options = body.get("options") or []
        return {k: body.get(k) for k in ("itemCode", "quantityBaseUnits", "destinationFacilityCode", "on")} | {
            "options": [o if o.get("eligible") else {k: o.get(k) for k in ("supplierCode", "supplierName", "eligible", "reasons")} for o in options]}

    @tool("procurement", "propose_purchase_order")
    async def propose_purchase_order(supplier: Annotated[Code, Field(description="Supplier code")],
                                     facility: Annotated[Code, Field(description="Ship-to facility code")],
                                     need_by_date: Annotated[dt.date, Field(description="Date the goods are needed (YYYY-MM-DD), today or later")],
                                     lines: Annotated[list[PoLine], Field(min_length=1, max_length=50, description="1-50 order lines")],
                                     rationale: Rationale, ctx: Context,
                                     supplier_site: Code | None = opt("Supplier site; default: the site of this supplier's latest order"),
                                     organization: Code | None = opt("Buying organization; default: that of this supplier's latest order"),
                                     legal_entity: Code | None = opt("Legal entity; default: that of this supplier's latest order"),
                                     currency: Annotated[str | None, Field(pattern=r"^[A-Z]{3}$", description="ISO currency; default: "
                                                                           "that of this supplier's latest order")] = None,
                                     order_type: Code | None = opt("Purchase order type; default: that of this supplier's latest order"),
                                     request_key: RequestKey = None) -> dict[str, Any]:
        if need_by_date < dt.datetime.now(dt.timezone.utc).date():
            raise ToolError("need_by_date is in the past")
        seen = set()
        for ln in lines:
            if (ln.item, ln.uom) in seen:
                raise ToolError(f"Item {ln.item} ({ln.uom}) appears twice; use one line per item and unit")
            seen.add((ln.item, ln.uom))
        plain = [{"item": ln.item, "quantity": ln.quantity, "uom": ln.uom} | ({"unit_price": ln.unit_price} if ln.unit_price else {})
                 for ln in lines]
        given = {"supplierSiteCode": supplier_site, "organizationCode": organization, "legalEntityCode": legal_entity,
                 "currencyCode": currency, "orderTypeCode": order_type}
        args = {"supplier": supplier, "facility": facility, "need_by_date": need_by_date.isoformat(), "lines": plain, "rationale": rationale,
                "supplier_site": supplier_site, "organization": organization, "legal_entity": legal_entity, "currency": currency,
                "order_type": order_type, "request_key": request_key}

        async def ground(g: Gateway, call: Call) -> Proposal:
            # purchase-order-service needs the whole header (organization, legal entity, supplier site, currency, type). What
            # the agent does not give comes from this supplier's latest order in the tenant, so the proposal - and its action
            # hash - holds the exact request body a person approves.
            r = await g.fetch(call, "/api/v1/purchase-orders", {"supplier": supplier, "size": 1})
            if not r.ok:
                raise ToolError(f"purchase-order-service answered {r.status} when looking up {supplier}: {r.problem()}")
            recent = (r.body or {}).get("content") or []
            last = recent[0] if recent else {}
            header = {k: (v or last.get(k)) for k, v in given.items()}
            names = {"supplierSiteCode": "supplier_site", "organizationCode": "organization", "legalEntityCode": "legal_entity",
                     "currencyCode": "currency", "orderTypeCode": "order_type"}
            missing = [names[k] for k, v in header.items() if not v]
            if missing:
                raise ToolError(f"Supplier {supplier} has no earlier purchase order to take the header from; give {', '.join(missing)}")
            skus: dict[tuple[str, str], str] = {}
            if last.get("poNumber"):
                d = await g.fetch(call, "/api/v1/purchase-orders/" + quote(str(last["poNumber"]), safe=""))
                if d.ok:
                    for ln in (d.body or {}).get("lines") or []:
                        if ln.get("supplierSku"):
                            skus.setdefault((ln.get("itemCode"), ln.get("uomCode")), ln["supplierSku"])
            body_lines = []
            for x in plain:
                line = {"itemCode": x["item"], "quantity": x["quantity"], "uomCode": x["uom"], "facilityCode": facility,
                        "deliveryDate": need_by_date.isoformat()}
                if skus.get((x["item"], x["uom"])):
                    line["supplierSku"] = skus[(x["item"], x["uom"])]
                if x.get("unit_price"):
                    line["unitPrice"] = x["unit_price"]
                body_lines.append(line)
            body = {"orderTypeCode": header["orderTypeCode"], "organizationCode": header["organizationCode"],
                    "legalEntityCode": header["legalEntityCode"], "supplierCode": supplier, "supplierSiteCode": header["supplierSiteCode"],
                    "currencyCode": header["currencyCode"], "lines": body_lines}
            if last.get("incotermCode") and header["supplierSiteCode"] == last.get("supplierSiteCode"):
                body["incotermCode"] = last["incotermCode"]
            return Proposal(summary=f"Purchase order to {supplier} for {facility}, need by {need_by_date.isoformat()}: "
                                    + ", ".join(f"{qty(x['quantity'])} {x['uom']} {x['item']}" + (f" at {qty(x['unit_price'])}" if x.get("unit_price") else "")
                                                for x in plain[:5])
                                    + (f" and {len(plain) - 5} more line(s)" if len(plain) > 5 else ""),
                            payload={"supplier": supplier, "facility": facility, "needByDate": need_by_date.isoformat(), "lines": plain,
                                     "headerFrom": last.get("poNumber"), "totalQuantity": sum(x["quantity"] for x in plain),
                                     "intendedCall": {"method": "POST", "path": "/api/v1/purchase-orders", "body": body}},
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
