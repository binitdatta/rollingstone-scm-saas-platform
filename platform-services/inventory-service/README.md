# inventory-service

Port **7111** · database **scm_inventory_db** · Kafka **scm.inventory.events.v1** (owner), consumes **scm.platform.events.v1**,
publishes audit envelopes to **scm.audit.events.v1** · calls **reference-data-service** (7103), **enterprise-service** (7104),
**item-service** (7105) and **warehouse-config-service** (7107).

What the tenant has and where: **stock balances** per facility, owner, item, location, handling unit, lot and stock status;
the **append-only ledger** of every change; and the work that changes stock - **receipts**, **movements**, **allocations**
for demand, **issues**, **holds**, **status changes**, **adjustments**, **counts**, **recalls** and **reversals** - with
**snapshots** and **reconciliations** to prove it. Order management, WMS tasks and ERP integration store stock references
as codes (`MILK-WHOLE-1L`, `WH-CHI-PICK-A-A01-01-A`, `SO-1001`) and call commands here.

## What it does

### Setup: four governed types (`catalog/handlers/`)

| Type | Path | Who edits | Notes |
|---|---|---|---|
| Inventory owner | `/api/v1/inventory-owners` | `SETUP_EDIT`, approved by `SETUP_APPROVE` | one per legal entity (enterprise-service); `BLOCKED` stops receipts |
| Stock status | `/api/v1/stock-statuses` | same; template-managed | `allocatable` / `sellable` locked while ACTIVE; AVAILABLE is the default and cannot be deactivated |
| Lot | `/api/v1/lots` | `HANDLE_STOCK`, ACTIVE at once | only for lot-controlled items (item-service); dates fixed once stock exists |
| Handling unit (LPN) | `/api/v1/handling-units` | `HANDLE_STOCK`, ACTIVE at once | PALLET, CASE, TOTE, CARTON, CAGE; nested units; moves only by command (`USE_MOVE`) |

They use the same contract as the other master-data services: DRAFT → ACTIVE → INACTIVE → ARCHIVED, `Idempotency-Key`
on create, `If-Match` on change, four eyes on approval, history and events.

### Stock: balances change only through commands (`engine/`)

- **One balance per kind of stock.** `StockKey` = SHA-256 of facility | owner | item | location | unit | lot | status.
  A balance holds `on_hand`, `allocated` and `held`; *available* = on hand - allocated - held. MySQL CHECK constraints
  refuse negative values and `allocated + held > on_hand`, whatever the code does.
- **One command, one transaction.** `CommandRunner` checks the caller's permission and the tenant, then
  `IdempotencyService` runs the command once per `Idempotency-Key` (8-128 chars `[A-Za-z0-9._:-]`). A retry with the same
  body returns the first result with `Idempotent-Replayed: true`; another body is `422 IDEMPOTENCY_KEY_REUSED`.
  Allocations are also idempotent by `allocationKey` (`409 ALLOCATION_KEY_IN_USE` if the request differs).
- **`StockLedger.post`** checks every line first, locks the balances in ascending id order (no deadlocks between two
  commands), then writes one `inventory_transaction`, one `inventory_ledger` line per balance (before, delta, after),
  the command record, history and an outbox event - in one database transaction.
- **Append-only.** `V3` adds triggers that refuse UPDATE and DELETE on `inventory_transaction` and `inventory_ledger`.
  A wrong RECEIVE, MOVE, ADJUST or STATUS_CHANGE is corrected by a REVERSAL (`CONTROL`).

| Command | Endpoint | Permission | Posts |
|---|---|---|---|
| Receive | `POST /receipts` | HANDLE_STOCK | RECEIVE; creates the lot and the unit if new |
| Move | `POST /movements` (+ `/{n}/confirm`, `/cancel`) | HANDLE_STOCK | MOVE per confirmation |
| Move a unit | `POST /handling-units/{id}/move` | HANDLE_STOCK | HU_MOVE (the unit, units on it, all their stock) |
| Allocate | `POST /allocations` | ALLOCATE | ALLOCATE, FEFO or FIFO from item-service's rotation |
| Issue / release | `POST /allocations/{key}/issue`, `/release` | HANDLE_STOCK / ALLOCATE | ISSUE / RELEASE_ALLOCATION |
| Hold / release | `POST /holds`, `/holds/{n}/release` | HOLD | HOLD / RELEASE_HOLD; QUALITY and RECALL holds need a second person |
| Re-grade | `POST /status-changes` | HOLD | STATUS_CHANGE |
| Adjust | `POST /adjustments`, `/{n}/approve`, `/reject` | SUPERVISE, approved by APPROVE_ADJUSTMENT | ADJUST on approval (not your own) |
| Count | `POST /count-plans` (+ release, close, cancel), `/count-tasks/{id}/observations`, `/count-variances/{id}/accept` or `/reject`; read: `GET /count-variances`, `/count-variances/{id}` (movements around the count, same item elsewhere) | SUPERVISE / HANDLE_STOCK | an adjustment per accepted variance |
| Recall | `POST /recalls`, `/{n}/lift`, `/{n}/close` | RECALL | RECALL holds; SCRAP / RETURN_TO_SUPPLIER write the stock off |
| Reverse | `POST /transactions/{n}/reverse` | CONTROL | REVERSAL |
| Snapshot / reconcile | `POST /snapshots`, `/reconciliations` | CONTROL | - |

### Rules worth reading

- **Receiving** (`ReceivingService`): the owner must be ACTIVE and OPEN; the item ACTIVE in item-service and received in
  its base unit (`UOM_NOT_BASE`); a lot for lot-controlled items (`LOT_REQUIRED`), not expired, keeping at least the item's
  `minRemainingDays` (`SHELF_LIFE_TOO_SHORT`), with the same dates as before (`LOT_DATES_DIFFER`); one serial per unit for
  serial-controlled items (`SERIAL_COUNT_MISMATCH`, `SERIAL_IN_STOCK`); a recalled lot cannot come in as allocatable stock
  (`RECALLED_STOCK`).
- **Locations** come from warehouse-config-service at the moment of the command: in the facility (`LOCATION_NOT_IN_FACILITY`),
  usable (`LOCATION_NOT_USABLE`), and its mixing rules (`LOCATION_SINGLE_ITEM`, `LOCATION_SINGLE_LOT`). Allocation only takes
  stock from reservable, usable locations, never expired lots, never stock in a non-allocatable status.
- **Counts** (`CountService`): BLIND plans hide system quantities from counters; closing a plan turns stock nobody
  reported into zero counts; a variance is accepted (an adjustment someone else approves) or rejected (count again).
- **Recalls** (`RecallService`): hold every free unit of the item or lot; what is already reserved is listed so the
  orders can be stopped.
- **Returned goods** come in with status RETURNED, also for an item that has left the range. Only order-management-service may re-grade
  them (`status-change`) or take them off hand (`POST /api/v1/returned-stock/scrap`), on behalf of the person who graded them.
  They never become sellable when the lot has expired (`LOT_EXPIRED`) or was recalled (`RECALLED_STOCK`), also after the recall is closed; a recall
  that was LIFTED does not count.
- **ExpiryJob** releases allocations and holds past their `expiresAt` (every `scm.engine.expiry-interval`, 60 s).

### Read models (`engine/StockQueries`)

Balances (filters by facility, owner, item, location, lot, status, LPN), a balance's ledger, availability (ATP) by status and, for one item and owner, by facility, and
owner (one owner's stock, or everybody's),
what is at a location, on a unit, where a lot is and every transaction that touched it, a serial number, transactions,
movements, allocations, holds, adjustments, counts, recalls, snapshots, reconciliations and the dashboard.

Accepting a count corrects exactly the difference that was counted, also when stock moved in the meantime. If the same
stock was already corrected after the count, it is refused (`CORRECTED_SINCE_COUNT`): count again.

## Roles

Every stock permission also needs a `tenant_id` claim: stock lives in a tenant. Platform users read it only.

| Permission | Roles (plus `tenant-admin`) |
|---|---|
| SETUP_EDIT | inventory-controller, mdm-data-steward |
| SETUP_APPROVE | warehouse-manager, inventory-controller, mdm-approver |
| HANDLE_STOCK | warehouse-associate, warehouse-supervisor, warehouse-manager, inventory-controller |
| ALLOCATE | order-manager, warehouse-supervisor, warehouse-manager, inventory-controller |
| HOLD | quality-inspector, warehouse-supervisor, warehouse-manager, inventory-controller |
| SUPERVISE | warehouse-supervisor, warehouse-manager, inventory-controller |
| APPROVE_ADJUSTMENT | warehouse-manager, inventory-controller |
| RECALL | quality-inspector, inventory-controller |
| CONTROL | inventory-controller |

The platform template holds the stock statuses only (platform `mdm-data-steward` / `mdm-approver`, `platform-admin`).

## POC shortcuts (documented on purpose)

- **Seeded opening stock** is one RECEIVE per tenant (`TX-OPENING-ACME`, `TX-OPENING-GLOBEX`) without events: it stands
  for stock that existed before the service.
- **Base unit only**: receipts and commands are in the item's base unit; no unit conversion.
- **Location rules are read live** and not cached (the warehouse → facility mapping is). A location changed in
  warehouse-config-service later does not move or block stock already there.
- **Allocation is by owner, item and facility** (optionally lot); no location preference, no wave or pick-path logic.
- **No valuation**: quantities only; cost belongs to finance.
- **Demand and task references** (`demandRef`, `taskRef`) are stored as given; order management owns them.

## Code map

```
catalog/      MasterType (4 setup types), FieldSpec, Requests, Lookups, TypeHandler/DetailHandler, handlers/ (owners,
              statuses, lots, units, InventoryRefs), HandlerRegistry
change/       MasterDataService (setup life cycle), ChangeRecorder (business_audit + outbox, also for stock commands)
engine/       CommandRunner, StockLedger, StockKey, Numbers, the command services (Receiving, Movement, Allocation, Quality,
              Adjustment, Count, Recall, Control), SerialRules, UnitTracker, ExpiryJob, StockQueries, StockViews, StockRequests
stock/        balances, ledger, transactions, commands, allocations, holds, adjustments, counts, recalls, serials,
              snapshots, reconciliations (JPA)
idempotency/  IdempotencyService (one result per key and request hash)
remote/       RemoteServices (client-credentials calls to reference-data-, enterprise-, item- and warehouse-config-service,
              fail closed)
tenant/       TenantContext (scope + permission rules), TenantSyncListener, TemplateProvisioner, TemplateReconciler
outbox/       OutboxRelay (domain event + audit envelope), AuditEnvelopes
api/          StockController (commands and read models), MasterDataController (setup), FunctionsController,
              PlatformController (catalog, me, approvals, tenants)
ui/           InventoryUiController (setup, approvals, tenants), StockUiController + StockPage (generic stock list / detail
              pages with their forms) · templates/ui/stock-list, stock-detail
db/migration  V1 schema (= database/scm_inventory_db.sql), V2 template statuses, V3 append-only triggers
db/seed-dev   ACME and GLOBEX owners, lots, pallets and opening stock
```
