# warehouse-config-service

Port **7107** · database **scm_warehouse_config_db** · Kafka **scm.warehouse-config.events.v1** (owner), consumes
**scm.platform.events.v1**, publishes audit envelopes to **scm.audit.events.v1** · calls **reference-data-service** (7103),
**enterprise-service** (7104) and **item-service** (7105).

How each building is laid out and run (spec MDM-051 to MDM-063, MDM-093 to MDM-095): the **warehouse** of a facility,
its **zones**, **aisles**, **racks** and the **locations** scanners read, with **capacity** and **storage segregation** by
handling class; **dock doors** and the **yard**; **equipment**, **work areas** and **packing stations**; **pick paths**,
putaway / allocation / picking / replenishment **strategies**, **wave templates** and **label templates** with revisions.
Inventory, receiving, picking and the RF guns store a warehouse **code** (`WH-CHI`) and a location **barcode**, and ask this
service where goods may go, what a scanned label means and which rules are in force.

## What it does

### One contract for 21 types (`catalog/`)

Every type is served by the same REST contract, `/api/v1/{collection}`, with list, read, create, update, approve,
reject, deactivate, reactivate, archive and history. `GET /api/v1/catalog` describes each type's fields, which fields
are fixed or locked while ACTIVE, and how a record is addressed (by code for warehouses and the three type catalogs,
by id for the rest).

| Group | Types |
|---|---|
| Site & layout | warehouses, zones, aisles, racks, zone types (template) |
| Locations | locations, location capacity, storage compatibility, location types (template) |
| Dock & yard | dock doors, yard positions |
| Equipment & work areas | equipment, equipment types (template), work areas, work area zones, packing stations |
| Operating rules | pick paths, pick path steps, warehouse strategies, wave templates, label templates |

Codes owned elsewhere are stored as codes and checked with their owner on every create or update that changes them:

| Code | Owner |
|---|---|
| facility of a warehouse | enterprise-service |
| business calendar of a warehouse | reference-data-service |
| temperature profile of a zone, handling class of a storage rule (and of a putaway question) | item-service |

### Rules worth reading (`catalog/handlers/`, `catalog/handlers/Rules`)

- **Warehouse**: one per facility (`409 FACILITY_HAS_WAREHOUSE`); the time zone is an IANA region
  (`America/Chicago`), never an offset or `UTC` (`INVALID_TIME_ZONE`), because shifts follow daylight saving.
- **Location type**: mixing items needs mixing lots (`MIXED_ITEM_NEEDS_MIXED_LOT`). Pickable and reservable decide where
  pick paths and putaway may go.
- **Location**: a rack needs its aisle (`RACK_INCOMPLETE`); the barcode defaults to `WAREHOUSE-ZONE-CODE` and is unique in
  the tenant (`409 DUPLICATE_BARCODE`). Type, rack and barcode are locked while ACTIVE; the operational state
  (OPEN / BLOCKED / MAINTENANCE) changes without a new approval.
- **Capacity**: at least one limit (`CAPACITY_EMPTY`), all positive, three dimensions or none (`DIMENSIONS_INCOMPLETE`),
  and the volume fits the dimensions (`VOLUME_EXCEEDS_DIMENSIONS`). One per location.
- **Storage compatibility**: per warehouse, location type and handling class; putaway skips types that a rule forbids.
- **Equipment**: a serial number is unique in the tenant (`409 DUPLICATE_SERIAL_NUMBER`).
- **Work areas**: a zone appears once per area (`409 ZONE_ALREADY_IN_WORK_AREA`) and once per operation type
  (`ZONE_ALREADY_COVERED`); packing stations only in PACKING areas (`WORK_AREA_NOT_PACKING`); a membership is replaced,
  not edited (`NOT_UPDATABLE`).
- **Pick paths**: at least two steps before approval (`PATH_TOO_SHORT`), pickable locations only
  (`LOCATION_NOT_PICKABLE`), each sequence number and location once (`SEQUENCE_TAKEN`, `LOCATION_ALREADY_ON_PATH`).
- **Strategies**: the method belongs to the type (`UNKNOWN_STRATEGY_METHOD`, e.g. FEFO is allocation, NEAREST_EMPTY is
  putaway); no two ACTIVE strategies of a type share a priority in overlapping periods (`PRIORITY_TAKEN`).
- **Waves**: orders ≤ lines (`WAVE_LIMITS_INCONSISTENT`), cut-off `HH:mm` (`INVALID_CUTOFF_TIME`), rules are JSON objects.
- **Labels**: revisions count up by one (`REVISION_NOT_NEXT`); the object key has no host, credentials or `..`
  (`INVALID_OBJECT_KEY`) and its extension matches the format (`TEMPLATE_FORMAT_MISMATCH`). Approving a revision makes
  the previous ACTIVE one INACTIVE ("Superseded") in the same transaction: one revision prints at a time.

### Governed life cycle (`change/MasterDataService`)

Every record follows the same life cycle as the other master data services:
- DRAFT → approve by a second person → ACTIVE. Reject needs a comment.
- A record is approved only after the records it hangs under are ACTIVE (`PARENT_NOT_ACTIVE`).
- Records can be deactivated, reactivated and archived; `409 IN_USE` while ACTIVE records depend on them.
- `If-Match` is required on every change, and `Idempotency-Key` on every create.
- Each change writes `business_audit` and `outbox_event` in the same transaction.

The outbox relay publishes the domain event (`ZoneApproved`, …) and an audit envelope: category BUSINESS for record
changes, CONFIGURATION for `WarehouseTemplateApplied`.

### Tenants and the template (`tenant/`)

**The template** (pseudo-tenant PLATFORM) holds the standard **zone types** (9), **location types** (6, with their
pickable / reservable / mixing flags) and **equipment types** (8). They are copied into each tenant when it becomes
ACTIVE on the platform (`TenantActivated` on Kafka, deduplicated through `inbox_event`); a reconciler covers tenants
without zone types; `POST /api/v1/tenants/{id}/apply-template` (platform admin) pushes later additions. Warehouses and
everything in them are never in the template (`NOT_A_TEMPLATE_TYPE`).

**Local demo data** (`db/seed-dev`, local profile only, re-runnable, never overwrites):
- **ACME** `WH-CHI` (facility `DC-CHI`, calendar `US-WAREHOUSE-6D`, America/Chicago), fully configured: zones RCV,
  RES-A, PICK-A, COLD-1 (CHILLED), PACK, STG-OUT, QA; 10 locations (`A02-02-A` BLOCKED) with capacity; storage rules
  (no FRAGILE on BULK_FLOOR, no HEAVY in SHELF_BIN); doors D01-D03; yard; equipment; work areas with packing stations;
  pick path `AMB-MAIN`; strategies (`FEFO-FOOD` before `FIFO-DEFAULT`); waves; labels `CARTON-STD`, `PALLET-SSCC`.
- **ACME** `WH-NJ` (`DC-NJ`): layout only - the API tests build their zones here.
- **GLOBEX** `WH-MAN` (`DC-MAN`, Europe/London): a small layout, pick path, a PDF label.

### Read models other services call (`functions/WarehouseFunctions`, `api/FunctionsController`)

| Call | Answer |
|---|---|
| `GET /warehouses/{code}/layout` | zones with aisles and racks, location counts by state and type, usable locations, capacity totals, doors, yard, equipment, work areas, pick paths, strategies in force, waves, printing labels |
| `GET /locations/by-barcode/{barcode}` | what a scanner gets: the address, what the location allows, capacity, usable now (and why not) |
| `GET /warehouses/{code}/putaway-candidates?handlingClass=&temperatureProfile=&weightKg=&volumeM3=&pallets=` | usable, reservable locations the goods may use and fit in (forward pick first; unknown capacity last), and how many were skipped for which reason |
| `GET /warehouses/{code}/strategies/effective?type=&at=` | the ACTIVE strategies of a type in force at an instant, by priority |
| `GET /warehouses/{code}/pick-paths/{path}/route` | the ACTIVE steps in order, each with its address and whether it can be visited now |
| `POST /validate` | are these codes ACTIVE here (e.g. `WAREHOUSE WH-CHI`), for services before they store a reference |
| `/external-identifiers` | link a record to its id in another WMS or ERP, resolve, unlink |

## Roles

| Caller | Own tenant | Platform template | Other tenants |
|---|---|---|---|
| `mdm-data-steward` | create, edit, deactivate, archive | same (zone, location, equipment types) | platform stewards: read |
| `mdm-approver` | approve, reject, reactivate | same | platform approvers: read |
| `tenant-admin` | steward **and** approver (never on their own change) | - | - |
| `platform-admin` | - | steward and approver; apply template | read |
| `platform-support` | - | read | read |
| `tenant-viewer` | read | - | - |

## POC shortcuts (documented on purpose)

- **Seeded demo rows** have no history or events: they stand for data that existed before the service.
- **Remote checks are not cached**: each create or update that changes a code makes one call. Production would cache
  them and invalidate on the owners' event topics. If item-service is down, zones with a temperature profile cannot be
  added (`503`).
- **Putaway candidates** check configuration only (type, state, segregation, temperature, capacity limits); they do not
  know what is already stored - occupancy belongs to an inventory service.
- **Label templates** are object-storage keys; nothing renders or prints them here. Strategy and wave rules are JSON
  objects whose `method` / `cutoffTime` are checked; the rest is read by the execution services.

## Code map

```
catalog/      MasterType, FieldSpec, Requests, Lookups, TypeHandler/CodedHandler/DetailHandler, handlers/ (one per type,
              Rules, WarehouseRefs, WarehouseDependents), HandlerRegistry
change/       MasterDataService (life cycle, decision hooks), ChangeRecorder (business_audit + outbox)
functions/    WarehouseFunctions (layout, barcode, putaway, strategies, route), ValidationService, ExternalIdService
remote/       OwnerServices (client-credentials calls to reference-data-, enterprise- and item-service, fail closed)
tenant/       TenantContext (scope + role rules), TenantSyncListener, TemplateProvisioner, TemplateReconciler, TenantRegistry
outbox/       OutboxRelay (domain event + audit envelope), AuditEnvelopes
api/          MasterDataController (generic), FunctionsController, PlatformController (catalog, me, approvals, tenants)
ui/           WarehouseUiController + templates/ui/* (list / detail / form, warehouse layout, floor tools, approvals, tenants, guide)
db/migration  V1 schema (= database/scm_warehouse_config_db.sql), V2 template types · db/seed-dev: ACME and GLOBEX warehouses
```
