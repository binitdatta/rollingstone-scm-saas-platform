# order-management-service

Port **7114** · databases **scm_order_management_db** and **scm_returns_db** (one datasource, one transaction) · Kafka **scm.order.events.v1** (owner), consumes
**scm.platform.events.v1**, **scm.warehouse-outbound.events.v1** and **scm.shipping.events.v1** (signed deliveries), publishes audit envelopes to **scm.audit.events.v1** · reads from **reference-data-service**
(7103), **enterprise-service** (7104), **item-service** (7105) and **customer-master-service** (7108) · sends reservations,
and give-backs to **inventory-service** (7111) through a command log · hands fulfillment orders to
**warehouse-outbound-service** (7115), which picks, ships and reports back. It also owns **customer returns**, from the request to the refund.

Customer orders from the first call to the closed order: **drafts** checked against the masters, **placing** (customer
readiness, then stock reserved in inventory), **holds**, **backorders** for what inventory cannot reserve,
**cancellation** that gives stock back, and **release** to the warehouse as fulfillment orders that
warehouse-outbound-service picks and ships (its picks take the stock off hand). No call to inventory happens inside an order's transaction: each is written
to a command log and sent afterwards, with retries.

## What it does

### Setup: two governed types (`catalog/handlers/`, `returns/ReturnPolicyHandler`)

**Sales channels** (WEB, CALL_CENTER, B2B, STORE from the platform template): where an order comes from, and
optionally the facility its orders ship from by default (`default_facility_ref`, a tenant's own facility, so never in
the template: `NO_FACILITY_IN_TEMPLATE`). Governed like every setup record: DRAFT, four eyes, ETag, history. An order
needs an ACTIVE channel (`CHANNEL_NOT_ACTIVE`). The template is copied into each tenant when it becomes ACTIVE.

**Return policies** (STANDARD and B2B from the template): days to return, the value up to which nobody has to be asked, and
the restocking fee. One ACTIVE policy per channel; the one without a channel holds for the rest.

### Drafts (`engine/OrderBuilder`, `engine/OrderService`)

Checked before anything is stored, with no transaction open while the other services are asked:

| Checked | Against | Refusal |
|---|---|---|
| channel, order type (STANDARD, RUSH, SAMPLE, REPLACEMENT) | this service | `UNKNOWN_CHANNEL`, `CHANNEL_NOT_ACTIVE` |
| customer account | customer-master | `UNKNOWN_CUSTOMER_ACCOUNT` |
| items and the unit on each line (`base_units_per_uom`, 24 EA in a CS24) | item-service | `UNKNOWN_ITEM`, `UNKNOWN_UNIT` |
| currency, countries | reference-data | `INVALID_REFERENCE` |
| legal entity, ship-from and destination facilities | enterprise | `INVALID_REFERENCE` |
| ship-from: given, or the channel's default facility | - | `SHIP_FROM_REQUIRED` |
| SAMPLE lines are free; totals never below zero | - | `SAMPLE_HAS_NO_PRICE`, `NEGATIVE_TOTAL` |

Prices are given on the line (no pricing engine). Money is rounded to 2 decimals; quantities keep 6. A draft is changed
with PUT and `If-Match`; order numbers are given or generated, never reused (`ORDER_NUMBER_EXISTS`). Lines belong to
delivery groups: one ship-from facility, method and service level each.

### Placing and the command log (`engine/CommandLog`, `engine/InventoryDispatcher`)

Placing asks customer-master `order-readiness` for the account first:
- a FRAUD or COMPLIANCE block, an inactive customer or account: refused, `CUSTOMER_NOT_READY`;
- credit not approved (REVIEW, HOLD) or a CREDIT hold on the account: placed, with a CREDIT hold on the order;
- no default ship-to on the account: ignored, the order carries its own ship-to.

Then, in ONE transaction: revision 1 (the order as placed, JSON), status PLACED, and per line and delivery a
**reservation** with an **ALLOCATE command** written as PENDING. Each command is sent right after the commit, then by a
background job every 5 s.

| Command | inventory-service call | Outcome |
|---|---|---|
| ALLOCATE | `POST /api/v1/allocations`: facility, owner = the order's legal entity, item, quantity in the base unit, demand SALES_ORDER / order number / `L<line>-G<group>`, partial allowed | reserved quantity mirrored; the short part becomes a **backorder**; `422 INSUFFICIENT_AVAILABLE` = nothing reserved, all backordered |
| RELEASE | `POST /api/v1/allocations/{key}/release` with an explicit quantity | stock given back on cancel; `422 NOTHING_RESERVED` counts as done |
| ISSUE | `POST /api/v1/allocations/{key}/issue` | no longer written: warehouse-outbound issues each pick itself (the type stays for rows written by the former stand-in shipment) |

Each command is read in a short transaction, sent over HTTP with no transaction open, and its outcome stored in another
short transaction under row locks (order first, then the command). The command id is inventory's `Idempotency-Key`, so
a resend after a lost answer is counted once. A 5xx, timeout or `409 REQUEST_IN_PROGRESS` is retried with doubling
back-off (10 s first, at most 10 min, 8 attempts). Any other refusal, or too many attempts, makes the command FAILED; an
order manager fixes the cause and resends (`/orders/{n}/resend`, *Failed commands* page). The target's `errorCode` is
read from its whole answer, not from the shortened text stored as `last_error`.

### Order status (`engine/OrderState`)

Recomputed from the lines after every change, never set by hand except DRAFT, CLOSED and CANCELLED:

```
DRAFT --place--> PLACED --inventory answers--> ALLOCATED | PARTIALLY_ALLOCATED | BACKORDERED
  |                                                |--release--> RELEASED --warehouse ships--> PARTIALLY_SHIPPED --> SHIPPED --close--> CLOSED
  \--cancel--> CANCELLED                           \--cancel (nothing with the warehouse)--> CANCELLED
```

PLACED also means "a command is still on its way". Holds (CREDIT, FRAUD, CUSTOMER, MANUAL; one active per type) do not
change the status: they stop release (`ORDER_ON_HOLD`) until lifted.

### Backorders, cancellation, release (`engine/OrderService`, `engine/FulfillmentService`)

| Action | Who | What happens |
|---|---|---|
| reallocate | order manager | open backorders asked of inventory again (a new reservation each); optionally only some lines, and from another warehouse, which then ships them as a delivery group of its own |
| expected-supply | order manager | the day the missing stock is expected, kept on every open backorder |
| cancel a line (quantity or all) | order manager | backorders cancelled first, then reservations newest first are given back with RELEASE; not what is with the warehouse (`NOTHING_TO_CANCEL`); idempotent by key |
| cancel an order | agent (draft), order manager (placed) | a comment is required; refused while anything is released to the warehouse (`RELEASED_TO_WAREHOUSE`) |
| release | order manager | one **fulfillment order** per delivery group (`<order>-F<n>`) for what is reserved and not yet released, a hand-off record WAITING for `WAREHOUSE_OUTBOUND`, and `FulfillmentReleased` with what the warehouse needs (owner, customer, channel, promise, ship-to, lines in the order's and the base unit, allocation keys); refused on hold or while commands are PENDING |
| resend hand-off | order manager | `FulfillmentReleased` again for a hand-off still WAITING (same command id, accepted once); `NOT_WAITING` once accepted |
| close | order manager | a SHIPPED order only |

### Read models (`engine/OrderQueries`)

Lists and details of orders (lines with reservations, backorders and figures; holds; fulfillment orders; commands and
their count per status; cancellations; revisions; history), fulfillment orders, open backorders, FAILED commands, and
the dashboard counts.

Every change writes its status history, `business_audit` and an outbox event in the same transaction.

### What the warehouse reports (`engine/OutboundEvents`)

`ShipmentDelivered` of shipping-service (group `order-management-shipping-events`, exactly once) puts the day, who signed and what was damaged,
refused or missing on the fulfillment order, and publishes `FulfillmentDelivered`.

A Kafka listener (group `order-management-outbound-events`) on `scm.warehouse-outbound.events.v1`, exactly once per
event (`inbox_event`), matching by fulfillment number and allocation key:

| Event | Effect here |
|---|---|
| OutboundAccepted | hand-off ACCEPTED, with the outbound order's id; `FulfillmentAccepted` |
| OutboundPicked | the reservation takes inventory's totals (issued); a PICKED fulfillment event; the serial numbers of the units (`order_line_serial`, append-only, shown on the order); `FulfillmentPicked` |
| OutboundShorted (SHORT_PICK, CANCELLED, NOT_RESERVED) | the fulfillment line shrinks by the quantity (CANCELLED at zero), the reservation takes inventory's totals (released), a **backorder** opens for the order line; `FulfillmentShorted` |
| OutboundShipped | fulfillment and order lines count it shipped; the fulfillment order SHIPPED / PARTIALLY_SHIPPED; `FulfillmentShipped` |

Inventory's issued and released totals only go up here, so a late or repeated report never counts twice.

### Customer returns (`returns/`)

A return (`RMA-<date>-<code>`) brings back goods that shipped on **one order**. Quantities are in the item's base unit.

| Step | Who | What happens |
|---|---|---|
| request | customer service, order manager | within the policy: AUTHORIZED at once. Too late, above the value limit (all returns of the order count together) or another currency: REQUESTED |
| decide | order manager, **not the requester** | AUTHORIZED or REJECTED |
| arrival | dock (associate, supervisor, warehouse manager) | inventory books the goods in status RETURNED: nobody can sell them. The form shows the lots and serial numbers that left. A unit with a serial number must be one that left on this order line (`SERIAL_NOT_SHIPPED`) and comes back once (`SERIAL_ALREADY_RETURNED`) |
| grade | quality inspector, supervisor, warehouse manager | A or B may go back on sale (RESTOCK); also REPAIR (DAMAGED), RETURN_TO_VENDOR (QUARANTINE), SCRAP (off hand; **not by who received them**) |
| refund | order manager, finance analyst, **not the requester** | worked out when everything of an arrival is graded; paid in full, paid less with a reason, or rejected |
| close | nobody | by itself, when nothing is left to do. `finish` ends a return of which no more will come |

- **From when**: goods that went by truck count from the end of the signed day of delivery, others from shipping.
- **Days**: the return terms agreed with the customer in customer-master win over those of the channel policy. Customer-master
  down: `503`, no return on a guess.
- **Refund**: each line's share of price, discount and tax, by running totals, so that all refunds of an order add up to what
  was paid. Our fault (damaged, defective, wrong item, late): freight back too, no fee. Otherwise: no freight, and the restocking fee.
- **Inventory is told through a command log** (`ReturnDispatcher`), like reservations: down means later, never lost, never
  twice. What it refuses is shown with the reason: correct or take back the arrival, decide again, or send again.
- Inventory refuses to sell returned goods of an expired or recalled lot, also after the recall is closed.
- Goods for sale again stand where they were graded: move them to a pick location in inventory before new orders can have them.

API: `GET /returns`, `/returns/{rma}`, `/returns/{rma}/shipped-lots`, `/orders/{n}/returnable`; `POST /returns`,
`/returns/{rma}/approve|reject|cancel|transport|receipts|grades|finish|resend`, `/returns/{rma}/arrivals/{id}/correct|withdraw`,
`/returns/{rma}/dispositions/{id}/change`, `/refunds/{number}/approve|reject`. Request, arrival and grade need an Idempotency-Key.

Every step is an event on `scm.order.events.v1` (resource type `Return`) and audit evidence. Status history, decisions,
inspections, disposals and payment answers are append-only.

## Trusted service path

Allocations in inventory-service normally need a tenant user. Inventory accepts one more caller: a client with realm
role **scm-integration** (here `scm-order-management-service`, as for `scm-inbound-service`). It names the tenant in
`X-Tenant-Id` and the person in `X-On-Behalf-Of`, and may run only these operations; everything else is refused with
`403 INTEGRATION_NOT_ALLOWED`:

| Target | Allowed operations |
|---|---|
| inventory-service | `receive`, `move`, `move-confirm:*`, `move-unit:*` (HANDLE_STOCK); `allocate`, `release:*` (ALLOCATE); `issue:*` (HANDLE_STOCK). Only this service, only on stock in status RETURNED: `status-change`, `scrap-returned` |

The list is shared by every scm-integration client and lives in inventory's `tenant/TenantContext`.

## Roles

Every order permission also needs a `tenant_id` claim: orders live in a tenant. Platform users read them only.

| Permission | What | Roles (plus `tenant-admin`) |
|---|---|---|
| SETUP_EDIT | sales channels and return policies: create, edit, deactivate | order-manager, mdm-data-steward |
| SETUP_APPROVE | approve / reject / reactivate them (not your own edit) | order-manager, mdm-approver |
| TAKE_ORDER | create, change, place orders; cancel drafts | customer-service-agent, order-manager |
| MANAGE | cancel placed orders and lines, release, reallocate, expected supply, resend, close | order-manager |
| HOLD | place and lift holds | order-manager, finance-analyst |
| RETURN_REQUEST | ask for a return, tracking number, cancel it | customer-service-agent, order-manager |
| RETURN_APPROVE | decide about a return, end it | order-manager |
| RETURN_RECEIVE | record, correct, take back an arrival | warehouse-associate, warehouse-supervisor, warehouse-manager |
| RETURN_GRADE | grade goods and decide what happens to them | quality-inspector, warehouse-supervisor, warehouse-manager |
| RETURN_RESEND | send refused commands again | order-manager, warehouse-supervisor, warehouse-manager |
| REFUND_APPROVE | pay or reject a refund | order-manager, finance-analyst |

Picking and shipping are warehouse-outbound's permissions (PICK, SHIP there).

## POC shortcuts (documented on purpose)

- **Core order flow only.** The schema also has tables for sourcing (`sourcing_run`, `sourcing_candidate`), promising
  (`order_promise`, `availability_position`, `availability_event`), payments (`payment_reference`), store pickup
  (`customer_pickup`), exceptions (`order_exception`) and the shipment projection (`order_shipment_projection`). They
  exist for later and are not used.
- **Inventory owner = the order's legal entity.** Inventory's owner codes are the legal entity codes (owner ACME-US).
- **The facility is chosen, not sourced**: the delivery group's ship-from, or the channel's default.
- **Prices are given on the line**: no price lists, promotions or tax engine; tax, freight and discount are order totals.
- **The shipment is reported by warehouse-outbound** (`OutboundShipped`), sent once shipping-service closes the manifest the
  shipment is on; order management does not talk to shipping-service. A backorder opened by a
  warehouse short is reallocated or cancelled here by an order manager (no automatic re-release).
- **Credit is customer-master's word**: no credit exposure is computed here.
- **Refunds are paid by a simulated provider** (`SimulatedPaymentProvider`, references `SIM-...`): no money moves. A real one
  implements `PaymentProvider`.
- **A returned lot is taken from the label**, not compared with what left; the form shows the lots that left. Serial numbers are compared,
  except for goods that shipped before serial numbers were recorded (V4, 2027-01-01): of those nobody knows which units left.
- **Not built for returns**: labels, returns in a store, exchanges, repair orders, shipping goods back to the vendor, liquidation,
  fraud scoring. Their tables in `scm_returns_db` exist for later.

## Code map

```
catalog/      MasterType (SALES_CHANNEL), FieldSpec, Requests, TypeHandler, handlers/SalesChannelHandler
change/       MasterDataService (setup life cycle), ChangeRecorder (business_audit + outbox)
engine/       CommandRunner (tenant, permission, idempotency), OrderJournal (history, events), OrderBuilder (checks,
              totals), OrderService (drafts, place, cancel, holds, close), FulfillmentService (release, resend
              hand-off, reallocate), OutboundEvents (what warehouse-outbound reports), CommandLog + InventoryDispatcher (command log), OrderState (line and order status),
              OrderQueries, OrderRequests, BodyCheck, Numbers
order/        orders, addresses, delivery groups, lines and line deliveries, holds, revisions, cancellations,
              reservations and their events, backorders, inventory commands, fulfillment orders, lines, events and
              hand-offs, status history (JPA)
model/        SalesChannel
returns/      returns in their own database: ReturnService (every step), ReturnLedger (locks, status, events), ReturnMath (refunds),
              ReturnDispatcher (command log to inventory), ReturnQueries, ReturnPolicyHandler, PaymentProvider, entities
idempotency/  IdempotencyService (one result per key and request hash)
remote/       RemoteServices (client credentials: channels' facilities, items and units, customer accounts and
              readiness, reference codes; deliver() for the command log, with X-On-Behalf-Of)
tenant/       TenantContext, TenantSyncListener, TemplateProvisioner, TemplateReconciler
outbox/       OutboxRelay (domain event + audit envelope), AuditEnvelopes
api/          OrderController, MasterDataController (setup), FunctionsController, PlatformController
ui/           OrderSetupUiController (overview, setup, approvals, tenants), OrderUiController (orders to shipment)
db/migration  V1 schema (= database/scm_order_management_db.sql), V2 template sales channels, V3 append-only history (status history, revisions,
              reservation and fulfillment events), V4 serial numbers that left
db/returns    scm_returns_db: V1 schema (= database/scm_returns_db.sql), V2 template policies, V3 append-only history, V4 customer terms
db/seed-dev   ACME and GLOBEX registered, with the template channels (WEB ships from DC-CHI for ACME)
```
