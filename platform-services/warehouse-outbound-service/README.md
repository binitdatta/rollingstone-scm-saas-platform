# warehouse-outbound-service

Port **7115** · databases **scm_warehouse_outbound_order_db**, **scm_picking_db** and **scm_wave_db** (one datasource, one transaction,
same MySQL) · Kafka **scm.warehouse-outbound.events.v1** (owner), consumes **scm.order.events.v1**,
**scm.shipping.events.v1** and **scm.platform.events.v1**, publishes audit envelopes to **scm.audit.events.v1** · reads from **enterprise-service**
(7104) and **warehouse-config-service** (7107) · reads allocations from, and sends issues and give-backs to,
**inventory-service** (7111) through a command log.

The warehouse side of a customer order: the fulfillment orders that **order-management-service** (7114) releases arrive
over Kafka and become **outbound orders**; they are held, cancelled before picking, **released to picking** (a pick run,
pick work per location, a pick line per reserved balance), **picked** into containers (each pick takes the stock off
hand in inventory), reported **short** (the reservation goes back and order management backorders it), **handed off**
to staging. A staged order goes to **shipping-service** (7116, `OutboundStaged`), which books, manifests and ships it;
its `ShipmentShipped` marks the order **SHIPPED** here. Every step is reported back to order management.

## What it does

### Setup: one governed type (`catalog/handlers/`)

**Pick strategies** (DISCRETE from the platform template; ACME's `DC-CHI-DISCRETE` from the dev seed): how an order is
picked at a facility: method (DISCRETE only in the POC), container type (TOTE, CARTON, PALLET, CART) and the staging
location totes are handed off to (checked in warehouse-config; it needs a facility: `STAGING_NEEDS_FACILITY`; a template
names none: `NO_FACILITY_IN_TEMPLATE`). Governed like every setup record: DRAFT, four eyes, ETag, history. Release uses
the ACTIVE strategy of the order's facility, else a tenant-wide one (`NO_PICK_STRATEGY` when none).

### Intake (`engine/OutboundIntake`)

A Kafka listener (group `warehouse-outbound-order-events`) on `scm.order.events.v1` takes `FulfillmentReleased` for an
ACTIVE tenant: one outbound order (`OB-<date>-<code>`, RECEIVED) with its lines (order and base unit, allocation key) and
ship-to; priority 10 for EXPRESS / NEXT_DAY / OVERNIGHT / SAME_DAY / PRIORITY service levels, else 50. It answers
`OutboundAccepted` (with the hand-off command id and the outbound order's id). Exactly once: `inbox_event`, and the
hand-off command id (a resent hand-off is "accepted again", not a second order). An event without owner, facility,
command id, lines or allocation keys (released before the hand-off carried them) is skipped with a warning.

### Release to picking (`engine/OutboundService`)

Refused while on hold (`ON_HOLD`), when not RECEIVED (`INVALID_TRANSITION`) or with nothing open (`NOTHING_OPEN`); a
refusal is recorded (`release_eligibility`, eligible = false) after the refusing transaction rolled back. Otherwise:
1. Inventory is asked what each line's allocation holds, per balance (`GET /api/v1/allocations/{key}`), with no
   transaction open.
2. In one transaction: release eligibility and a release request (`REL-...`), release lines, the allocation projection,
   and the **plan**: for each line in line order, each reserved balance of its own allocation in location order, as much
   as is open. Allocations of different lines may hold the same balance; each keeps its own quantity.
3. One **pick run** (`PR-...`), one batch, **pick work** per location (`<run>-01`, `-02` ... in walk order), one **pick
   line** per balance with its lot and LPN.
4. What inventory no longer holds is short at once (`NOT_RESERVED`) and reported (`OutboundShorted`).

Holds (MANUAL, QUALITY, CUSTOMER, CARRIER, INVENTORY; one active per type) stop release, picking and shipping.
Cancelling (a line's quantity, or the whole order) is allowed only before release: a RELEASE command gives the
reservation back, then `OutboundShorted` kind CANCELLED tells order management.

### Waves (`wave/WaveService`)

A **wave** is a set of waiting orders of one facility that go to picking together (`WV-<date>-<code>`).

- **What can go**: RECEIVED, not on hold, not in another open wave. The most urgent first: late or due within 24 hours,
  then priority, then ship-by, then the oldest.
- **Plan**: named orders, or the most urgent ones up to a limit. At most 50 orders and 500 lines; a wave template of the
  warehouse (warehouse-config) can set lower limits. The orders are locked and looked at again, so two people planning at
  once cannot take the same order (`ORDER_NOT_FREE`). An order in an open wave is released only with its wave
  (`ORDER_IN_WAVE`).
- **Before release**: orders can be taken out, the wave can be cancelled.
- **Release**: each order is released as described above, in its own transaction. An order that cannot go (a hold came in
  between) is REFUSED with the reason and is free again; the others go. When inventory cannot be reached the wave stays
  RELEASING, and releasing it again goes on with the orders that are left. No order went: the wave is CANCELLED.
- **Plan and release in one step** (`POST /api/v1/waves/release`): what an approved proposal of Quinn, the AI wave planner
  (ai-workers), does. An order that was held, cancelled or released in the meantime is refused with the reason; the others go.
  The same Idempotency-Key never makes a second wave.
- **Progress**: how many of its orders are picked. A wave is complete when all released orders are.

Events: `WavePlanned`, `WaveOrderRemoved`, `WaveReleased`, `WaveCancelled`. History and plan revisions are append-only.

### Picking (`engine/PickingService`)

| Step | Who | What happens |
|---|---|---|
| claim | associate (own), supervisor (anyone's, may assign a worker) | ASSIGNED to the worker (Keycloak username, else the token subject); someone else's work: `WORK_ASSIGNED_TO_OTHER`; assigning another worker: `SUPERVISOR_ONLY` |
| confirm | the worker or a supervisor; Idempotency-Key | at most what is open (`OVER_PICK`), the lot and LPN scanned must match when given (`WRONG_LOT`, `WRONG_LPN`); into a container by barcode (upper case; one run per open container: `CONTAINER_IN_OTHER_RUN`); goods with serial numbers: one per unit (next section); a pick confirmation and an **ISSUE** command for that balance |
| correct serial numbers | supervisor | of a pick inventory refused because of them: names the units in the tote, sends it again (`PICK_NOT_FAILED` once booked, `PICK_NOT_REFUSED_FOR_SERIALS`) |
| short | the worker or a supervisor | at most what is open (`SHORT_MORE_THAN_OPEN`), a reason (NOT_FOUND, DAMAGED, QUALITY, WRONG_ITEM, OTHER); a short pick, a shortage and a **RELEASE** command for that balance only |
| unassign | supervisor | back to OPEN; not once COMPLETED |
| hand off | associate | an OPEN container with picks (`CONTAINER_EMPTY`) to a usable location of the facility (default: the strategy's staging location; `NO_STAGING_LOCATION`) |

**Serial numbers** (`engine/PickSerials`). At release inventory says which reserved stock is kept by serial number (`serialRequired` on the
pick line). Such a pick names every unit. The units are compared with what inventory has on that location at that moment, so a wrong one is
refused while the picker still holds it: `SERIALS_REQUIRED`, `SERIAL_COUNT_MISMATCH`, `SERIAL_NOT_HERE`, `DUPLICATE_SERIAL`,
`SERIALIZED_QUANTITY_NOT_WHOLE`; goods without serial numbers take none (`NOT_SERIALIZED`). Two pickers cannot take the same unit
(`SERIAL_ALREADY_PICKED`, kept by a unique key in `pick_serial`). Inventory does not answer: `503`, nothing is taken on trust; other goods are
picked all the same. The ISSUE command names the units, so inventory books out exactly these, and `OutboundPicked` carries them to order
management, which compares a later return with them.

Order status, recomputed after every step: RECEIVED → RELEASED → PICKING → PICKED → STAGED (every container with picks
handed off) → SHIPPED; SHORTED when nothing at all was picked; CANCELLED. A STAGED order is shipping-service's: it
can no longer be held here (`409 ALREADY_STAGED`; void its booking in shipping instead).

### Shipping (`engine/OutboundState`, `engine/ShipmentFeedback`)

On the move to STAGED the order publishes **`OutboundStaged`**: header, owner, customer, service level, ship-by, ship-to,
every line with what was picked (base unit) and every container with picks and what it holds per line (picks whose ISSUE
inventory refused are left out). shipping-service makes one shipment of it, one package per container.

A Kafka listener (group `warehouse-outbound-shipping-events`) on `scm.shipping.events.v1` follows that shipment:
`ShipmentCreated`, `ShipmentBooked`, `ShipmentBookingVoided` and `ShipmentManifested` move the shipment projection shown on
the order (status, carrier, first tracking number). **`ShipmentShipped`** (its manifest was closed) adds the shipped
quantity to every line, records a shipment line per line (source event id derived from shipping's confirmation id and the
line: once only), publishes **`OutboundShipped`** (same payload as before, plus service, booking reference and manifest)
and the order becomes SHIPPED. Inbox dedupe on the event id; a shipment already SHIPPED here is not applied twice.

### The command log to inventory (`engine/CommandLog`, `engine/InventoryDispatcher`)

| Command | inventory-service call | Then |
|---|---|---|
| ISSUE | `POST /api/v1/allocations/{key}/issue` `{quantity, balanceId, serialNumbers}` | pick confirmation ISSUED; `OutboundPicked` |
| RELEASE (short pick) | `POST /api/v1/allocations/{key}/release` `{quantity, reasonCode SHORT_PICK, balanceId}` | short pick RELEASED, shortage REPORTED; `OutboundShorted` kind SHORT_PICK |
| RELEASE (cancel) | the same without a balance, reason OUTBOUND_CANCELLED | cancellation RELEASED; `OutboundShorted` kind CANCELLED |

Written PENDING in the business transaction, sent right after the commit with no transaction open, then by a
background job every 5 s; the outcome is stored under row locks (order first, then the command). The command uuid is
inventory's `Idempotency-Key`. A 5xx or timeout is retried with doubling back-off (10 s first, at most 10 min, 8
attempts); any other refusal makes it FAILED with a pick exception (`ISSUE_REFUSED`, `RELEASE_REFUSED`) and an
`InventoryCommandFailed` event; a supervisor resends (`/outbound-orders/{n}/resend`, *Failed commands* page). A late
success confirms a FAILED command; `422 NOTHING_RESERVED` on a RELEASE counts as done. Every event carries inventory's
allocation totals (reserved, issued, released) for order management to mirror.

### Events (`scm.warehouse-outbound.events.v1`)

`OutboundAccepted`, `OutboundHoldPlaced`, `OutboundHoldReleased`, `OutboundReleasedToPicking`, `PickWorkAssigned`,
`PickConfirmed`, `PickShorted`, `OutboundPicked`, `OutboundShorted` (SHORT_PICK, CANCELLED, NOT_RESERVED),
`ContainerHandedOff`, `OutboundStaged` (shipping-service), `OutboundShipped`, `OutboundStatusChanged`, `InventoryCommandFailed`, `InventoryCommandResent`.
order-management-service follows Accepted, Picked, Shorted and Shipped (its `engine/OutboundEvents`).

## Trusted service path

The service account `scm-warehouse-outbound-service` has realm roles **platform-support** (reads any tenant) and
**scm-integration**. Inventory lets an scm-integration client run `issue:*` and `release:*` for the tenant named in
`X-Tenant-Id`, on behalf of the person in `X-On-Behalf-Of` (the picker or supervisor). For the balance-level give-back
of a short pick, inventory's `release` takes an optional `balanceId` (added with this service).

## Roles

| Permission | What | Roles (plus `tenant-admin`) |
|---|---|---|
| SETUP_EDIT | pick strategies: create, edit, deactivate | warehouse-manager, mdm-data-steward |
| SETUP_APPROVE | approve / reject / reactivate them (not your own edit) | warehouse-manager, mdm-approver |
| RELEASE | holds, cancel before release, release to picking | warehouse-supervisor, warehouse-manager |
| PICK | claim, confirm, short, hand off | warehouse-associate, warehouse-supervisor, warehouse-manager |
| SUPERVISE | others' work, assign, unassign, resend failed commands, correct serial numbers | warehouse-supervisor, warehouse-manager |

## POC shortcuts (documented on purpose)

- **Core pick flow only.** The schemas also have tables for work (`wave_assignment_projection`,
  `work_projection`), packing (`packing_projection`), instructions and service requirements (`outbound_instruction`,
  `outbound_line_instruction`, `outbound_service_requirement`), exceptions and reconciliation (`outbound_exception`,
  `outbound_reconciliation`, `outbound_reconciliation_line`), and in picking destinations, RF sessions and scans
  (`pick_destination`, `pick_session`, `pick_scan`), weights, verification (`pick_weight`,
  `pick_verification`), reallocation, reversals and metrics (`pick_reallocation`, `pick_reversal`, `pick_metric`).
  They exist for later and are not used.
- **DISCRETE only**: one order per run, one batch per run. A wave releases orders together; it does not pick them in one walk.
- In `scm_wave_db` the tables for capacity, shortages, rules and metrics exist for later and are not used.
- **Shipping is shipping-service's**: carrier booking, labels and manifests live there; this service only announces the
  staged order and applies `ShipmentShipped`.
- **Stock is issued at pick**, not at ship; a short pick gives back that balance only. Nothing is re-allocated here: order
  management backorders the shortfall and an order manager reallocates.
- **A tote with a refused pick can still be staged and shipped**: inventory's refusal is an open exception for the supervisor, it does not stop
  the truck. The serial numbers can be corrected afterwards too.
- **Cancel only before release.** Once picking started, a line is short-picked instead.

## Code map

```
catalog/      MasterType (PICK_STRATEGY), FieldSpec, Requests, TypeHandler, handlers/PickStrategyHandler
change/       MasterDataService (setup life cycle), ChangeRecorder (business_audit + outbox)
engine/       CommandRunner (tenant, permission, idempotency), OutboundIntake (Kafka), OutboundService (holds, cancel,
              release + plan), ShipmentFeedback (Kafka from shipping-service), PickingService (claim, confirm, short, hand-off), PickSerials, CommandLog + InventoryDispatcher
              (command log), OutboundState (line, pick line, work and order status, OutboundStaged), OutboundQueries, OutboundJournal,
              OutboundRequests, BodyCheck, Numbers
outbound/     outbound orders, lines, addresses, holds, cancellations, shortages, release eligibility / requests /
              lines, allocation and shipment projections, status history (JPA, scm_warehouse_outbound_order_db)
model/        PickStrategy (governed setup, catalog scm_picking_db)
picking/      pick runs, batches, work, lines, confirmations, containers, short picks, exceptions,
              hand-offs, inventory commands, status history (JPA, catalog scm_picking_db)
remote/       RemoteServices (client credentials: facilities, locations, allocations; deliver() for the command log)
tenant/       TenantContext, TenantSyncListener, TemplateProvisioner, TemplateReconciler, PickingTenantMirror
outbox/       OutboxRelay (domain event + audit envelope), AuditEnvelopes
api/          OutboundController, MasterDataController (setup), FunctionsController, PlatformController
ui/           SetupUiController (overview, setup, approvals, tenants), OutboundUiController (outbound, picking, failed)
db/picking    V1 schema (= database/scm_picking_db.sql), V2 template pick strategy, V3 append-only history, V4 serial numbers (migrated first)
db/migration  V1 schema (= database/scm_warehouse_outbound_order_db.sql), V2 platform template, V3 append-only history
db/seed-dev   ACME and GLOBEX registered in both databases, the template strategy, ACME's DC-CHI-DISCRETE
```
