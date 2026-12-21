# order-management-service

Port **7114** · database **scm_order_management_db** · Kafka **scm.order.events.v1** (owner), consumes
**scm.platform.events.v1**, publishes audit envelopes to **scm.audit.events.v1** · reads from **reference-data-service**
(7103), **enterprise-service** (7104), **item-service** (7105) and **customer-master-service** (7108) · sends reservations,
give-backs and issues to **inventory-service** (7111) through a command log.

Customer orders from the first call to the closed order: **drafts** checked against the masters, **placing** (customer
readiness, then stock reserved in inventory), **holds**, **backorders** for what inventory cannot reserve,
**cancellation** that gives stock back, **release** to the warehouse as fulfillment orders, and a stand-in
**shipment** that takes the stock off hand. No call to inventory happens inside an order's transaction: each is written
to a command log and sent afterwards, with retries.

## What it does

### Setup: one governed type (`catalog/handlers/`)

**Sales channels** (WEB, CALL_CENTER, B2B, STORE from the platform template): where an order comes from, and
optionally the facility its orders ship from by default (`default_facility_ref`, a tenant's own facility, so never in
the template: `NO_FACILITY_IN_TEMPLATE`). Governed like every setup record: DRAFT, four eyes, ETag, history. An order
needs an ACTIVE channel (`CHANNEL_NOT_ACTIVE`). The template is copied into each tenant when it becomes ACTIVE.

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
| ISSUE | `POST /api/v1/allocations/{key}/issue` | stock off hand at shipment |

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
  |                                                |--release--> RELEASED --ship--> PARTIALLY_SHIPPED --> SHIPPED --close--> CLOSED
  \--cancel--> CANCELLED                           \--cancel (nothing with the warehouse)--> CANCELLED
```

PLACED also means "a command is still on its way". Holds (CREDIT, FRAUD, CUSTOMER, MANUAL; one active per type) do not
change the status: they stop release (`ORDER_ON_HOLD`) until lifted.

### Backorders, cancellation, release, shipment (`engine/OrderService`, `engine/FulfillmentService`)

| Action | Who | What happens |
|---|---|---|
| reallocate | order manager | open backorders asked of inventory again (a new reservation each) |
| cancel a line (quantity or all) | order manager | backorders cancelled first, then reservations newest first are given back with RELEASE; not what is with the warehouse (`NOTHING_TO_CANCEL`); idempotent by key |
| cancel an order | agent (draft), order manager (placed) | a comment is required; refused while anything is released to the warehouse (`RELEASED_TO_WAREHOUSE`) |
| release | order manager | one **fulfillment order** per delivery group (`<order>-F<n>`) for what is reserved and not yet released, and a hand-off record WAITING for `WAREHOUSE_OUTBOUND`; refused on hold or while commands are PENDING |
| ship (stand-in) | warehouse associate | per line, at most what was released (`SHIP_MORE_THAN_RELEASED`); each shipment writes ISSUE commands; idempotent by key |
| close | order manager | a SHIPPED order only |

### Read models (`engine/OrderQueries`)

Lists and details of orders (lines with reservations, backorders and figures; holds; fulfillment orders; commands and
their count per status; cancellations; revisions; history), fulfillment orders, open backorders, FAILED commands, and
the dashboard counts.

Every change writes its status history, `business_audit` and an outbox event in the same transaction.

## Trusted service path

Allocations in inventory-service normally need a tenant user. Inventory accepts one more caller: a client with realm
role **scm-integration** (here `scm-order-management-service`, as for `scm-inbound-service`). It names the tenant in
`X-Tenant-Id` and the person in `X-On-Behalf-Of`, and may run only these operations; everything else is refused with
`403 INTEGRATION_NOT_ALLOWED`:

| Target | Allowed operations |
|---|---|
| inventory-service | `receive`, `move`, `move-confirm:*`, `move-unit:*` (HANDLE_STOCK); `allocate`, `release:*` (ALLOCATE); `issue:*` (HANDLE_STOCK) |

The list is shared by every scm-integration client and lives in inventory's `tenant/TenantContext`.

## Roles

Every order permission also needs a `tenant_id` claim: orders live in a tenant. Platform users read them only.

| Permission | What | Roles (plus `tenant-admin`) |
|---|---|---|
| SETUP_EDIT | sales channels: create, edit, deactivate | order-manager, mdm-data-steward |
| SETUP_APPROVE | approve / reject / reactivate them (not your own edit) | order-manager, mdm-approver |
| TAKE_ORDER | create, change, place orders; cancel drafts | customer-service-agent, order-manager |
| MANAGE | cancel placed orders and lines, release, reallocate, resend, close | order-manager |
| HOLD | place and lift holds | order-manager, finance-analyst |
| SHIP | record shipments (stand-in) | warehouse-associate, warehouse-supervisor, warehouse-manager |

## POC shortcuts (documented on purpose)

- **Core order flow only.** The schema also has tables for sourcing (`sourcing_run`, `sourcing_candidate`), promising
  (`order_promise`, `availability_position`, `availability_event`), payments (`payment_reference`), store pickup
  (`customer_pickup`), exceptions (`order_exception`) and the shipment projection (`order_shipment_projection`). They
  exist for later and are not used.
- **Inventory owner = the order's legal entity.** Inventory's owner codes are the legal entity codes (owner ACME-US).
- **The facility is chosen, not sourced**: the delivery group's ship-from, or the channel's default.
- **Prices are given on the line**: no price lists, promotions or tax engine; tax, freight and discount are order totals.
- **Shipment is a stand-in** until warehouse-outbound exists: a warehouse associate records it here. The hand-off rows
  (`fulfillment_dispatch`, WAITING) are what warehouse-outbound will pick up.
- **Credit is customer-master's word**: no credit exposure is computed here.

## Code map

```
catalog/      MasterType (SALES_CHANNEL), FieldSpec, Requests, TypeHandler, handlers/SalesChannelHandler
change/       MasterDataService (setup life cycle), ChangeRecorder (business_audit + outbox)
engine/       CommandRunner (tenant, permission, idempotency), OrderJournal (history, events), OrderBuilder (checks,
              totals), OrderService (drafts, place, cancel, holds, close), FulfillmentService (release, ship,
              reallocate), CommandLog + InventoryDispatcher (command log), OrderState (line and order status),
              OrderQueries, OrderRequests, BodyCheck, Numbers
order/        orders, addresses, delivery groups, lines and line deliveries, holds, revisions, cancellations,
              reservations and their events, backorders, inventory commands, fulfillment orders, lines, events and
              hand-offs, status history (JPA)
model/        SalesChannel
idempotency/  IdempotencyService (one result per key and request hash)
remote/       RemoteServices (client credentials: channels' facilities, items and units, customer accounts and
              readiness, reference codes; deliver() for the command log, with X-On-Behalf-Of)
tenant/       TenantContext, TenantSyncListener, TemplateProvisioner, TemplateReconciler
outbox/       OutboxRelay (domain event + audit envelope), AuditEnvelopes
api/          OrderController, MasterDataController (setup), FunctionsController, PlatformController
ui/           OrderSetupUiController (overview, setup, approvals, tenants), OrderUiController (orders to shipment)
db/migration  V1 schema (= database/scm_order_management_db.sql), V2 template sales channels, V3 append-only history (status history, revisions,
              reservation and fulfillment events)
db/seed-dev   ACME and GLOBEX registered, with the template channels (WEB ships from DC-CHI for ACME)
```
