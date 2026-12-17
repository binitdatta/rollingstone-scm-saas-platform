# store-master-service

Port **7110** · database **scm_store_db** · Kafka **scm.store.events.v1** (owner), consumes **scm.platform.events.v1**,
publishes audit envelopes to **scm.audit.events.v1** · calls **reference-data-service** (7103), **enterprise-service**
(7104) and **item-service** (7105).

Where the tenant sells: **retail stores**, each standing on a STORE **facility** of enterprise-service, with their
**format** and **clusters**, **departments**, **storage areas** and **shelves**; **opening hours** for customers,
fulfillment and receiving, with **calendar exceptions**; **receiving limits**, **supply sources** and **delivery
schedules**; the **assortments** they range, **stock levels** per item and **shelf placements**; and what they do for
online orders - **fulfillment capabilities**, **pickup setup** and the **service regions** (postal code prefixes) they
serve. Order management, replenishment and POS integration store a store **code** (`S-CHI-001`) and ask this service
when a store is open, what it should order and which store serves a customer.

## What it does

### One contract for 20 types (`catalog/`)

Every type is served by the same generic API (`/api/v1/{collection}`) and UI, driven by its `TypeHandler`: fields,
create/apply, view, parents (must be ACTIVE before a child is approved), readiness before approval and active
dependents. `GET /api/v1/catalog` lists them with their fields.

| Group | Types (collection) |
|---|---|
| Stores | `stores` (code), `store-formats` (code, template), `store-clusters` (code), `store-cluster-members`, `store-contacts`, `store-pos-mappings` |
| Layout | `store-departments`, `store-storage-areas`, `store-shelves` |
| Hours & supply | `store-operating-windows`, `store-calendar-exceptions`, `store-receiving-profiles`, `store-supply-sources`, `store-delivery-schedules` |
| Range & stock | `store-assortments`, `store-item-profiles`, `store-item-shelves` |
| Fulfillment | `store-fulfillment-capabilities`, `store-pickup-configurations`, `store-service-regions` |

References between records are **codes** in requests and views (`storeCode`, `areaCode`, `shelfCode`,
`departmentCode`, `clusterCode`). Codes owned by other services are stored as codes (`*_ref` columns) and checked with
their owner: the store's facility, its organization and supply-source facilities (enterprise), items, their case packs
and assortments (item), countries (reference data).

### Rules worth reading (`catalog/handlers/`, `catalog/handlers/Rules`)

- **A store is a STORE facility**: the facility must be ACTIVE in enterprise-service and of type STORE
  (`FACILITY_NOT_A_STORE`); one facility is one store (`FACILITY_TAKEN`); the store's time zone is the facility's
  (`TIME_ZONE_MISMATCH`; empty = taken from the facility). The facility never changes (`FIELD_IMMUTABLE`).
- **Trading status** (PLANNED, OPEN, TEMP_CLOSED, CLOSED) is separate from the record's life cycle. OPEN and
  TEMP_CLOSED need an opening date, CLOSED a closing date. An OPEN store is approved only with customer hours and a
  supply source, drafts included (`STORE_NOT_READY`); it cannot be deactivated while capabilities or regions are ACTIVE.
- **Hours** are local wall-clock windows `[opens, closes)` per weekday and type (CUSTOMER, FULFILLMENT, RECEIVING); one
  type's windows on a day never overlap (`WINDOW_OVERLAP`). **Calendar exceptions** replace one date's hours of a type:
  closed (no times, `TIMES_NOT_ALLOWED`) or other hours (`TIMES_REQUIRED`); coming days only (`DATE_IN_PAST`).
- **Supply**: a source is never the store itself (`SOURCE_IS_STORE_ITSELF`); sources of a store never share a priority
  in overlapping periods (`PRIORITY_TAKEN`). A **delivery slot** comes from a live supply source (`SOURCE_NOT_SUPPLYING`),
  lies inside the store's RECEIVING hours that weekday (`OUTSIDE_RECEIVING_HOURS`) and does not overlap another truck
  (`DELIVERY_OVERLAP`: one back door). Receiving hours cannot shrink under a slot (`DELIVERIES_OUTSIDE_WINDOW`).
- **Receiving limits**: without a dock the truck is unloaded at the kerb - liftgate required and at most 28 ft
  (`LIFTGATE_REQUIRED_WITHOUT_DOCK`, `TRAILER_TOO_LONG_WITHOUT_DOCK`).
- **Stock levels**: min ≤ reorder point < max (`INVALID_STOCK_LEVELS`, `REORDER_POINT_OUTSIDE_RANGE`), presentation ≤
  max (`PRESENTATION_ABOVE_MAX`). A case-only item orders whole cases: the multiple is a multiple of the item's ACTIVE
  CASE packaging in item-service (`CASE_PACK_MISMATCH`, `NO_CASE_PACK`).
- **Shelf space**: shelves stand in SALES_FLOOR, BACKROOM or COLD areas (`AREA_NOT_FOR_SHELVES`); placements on a shelf
  never hold more **at once** than its capacity (`SHELF_OVER_CAPACITY` - loads only add up on days they share), and a
  shelf cannot shrink below that peak (`CAPACITY_BELOW_PLACEMENTS`).
- **Fulfillment**: a capability is switched on only when the store can do it - BOPIS and CURBSIDE need a pickup setup
  (CURBSIDE with spaces), SHIP_FROM_STORE and SAME_DAY fulfillment hours, BORIS a RETURNS area; SAME_DAY needs a cut-off.
  Orders wait in a PICKUP area (`STAGING_AREA_NOT_PICKUP`). A **service region** is approved only while its capability
  is on (`CAPABILITY_NOT_ENABLED`); a capability cannot be switched off under ACTIVE regions
  (`REGIONS_DEPEND_ON_CAPABILITY`); two stores never share a priority on the same prefix and service.
- **Clusters**: a store is in at most one cluster of each type at a time (`CLUSTER_TYPE_TAKEN`); a cluster's type never
  changes. **POS codes**: one per system per store (`POS_SYSTEM_EXISTS`), one store per code (`POS_CODE_TAKEN`).
- Contact names, e-mails and phones are redacted in history and events.

### Governed life cycle (`change/MasterDataService`)

- DRAFT → approve by a second person → ACTIVE. Reject needs a comment.
- Records can be deactivated, reactivated and archived; `409 IN_USE` while ACTIVE records depend on them.
- `If-Match` is required on every change, and `Idempotency-Key` on every create.
- Each change writes `business_audit` and `outbox_event` in the same transaction.

The outbox relay publishes the domain event (`RetailStoreApproved`, `StoreServiceRegionApproved`, …) and an audit
envelope: category BUSINESS for record changes, CONFIGURATION for `StoreTemplateApplied`.

### Tenants and the template (`tenant/`)

**The template** (pseudo-tenant PLATFORM) holds 6 **store formats** (hypermarket, supermarket, convenience, express,
dark store, outlet). They are copied into each tenant when it becomes ACTIVE (`TenantActivated` on Kafka, deduplicated
through `inbox_event`); a reconciler covers tenants without them; `POST /api/v1/tenants/{id}/apply-template` (platform
admin) pushes later additions. Stores, clusters and everything configured per store are the tenant's own
(`NOT_A_TEMPLATE_TYPE`).

**Local demo data** (`db/seed-dev`, local profile only, re-runnable, never overwrites). The STORE facilities come from
enterprise-service's dev seed (STORE-CHI-001, and STORE-EVN-002, STORE-EDI-003, STORE-NAP-004, STORE-MAN-001 added for
this service):
- **ACME** (clusters MIDWEST, EAST, PZ-URBAN, PZ-SUBURBAN):
  - `S-CHI-001` Chicago Loop, SUPERMARKET, OPEN: 4 departments, 5 areas, 5 shelves; customers Mon-Sat 07-22, Sun
    09-20, fulfillment daily 08-20, receiving Mon-Sat 05-11; Christmas Eve 07-16, Christmas Day closed; DC-CHI (1, next
    day; Mon/Wed/Fri 06-08) and DC-NJ (2, 3 days; Tue 08-10); no dock (liftgate, 28 ft); STORE-CORE-2026 with 7 stock
    levels and placements; BOPIS, CURBSIDE (4 spaces), SAME_DAY (cut-off 14:00), BORIS on; regions 606 (same-day, BOPIS),
    6060 (curbside), 602 (same-day, priority 2); POS 0001;
  - `S-EVN-002` Evanston, CONVENIENCE, OPEN: open 06-23, short hours on Christmas Day, same-day and BOPIS for 602;
  - `S-EDI-003` Edison NJ, HYPERMARKET, TEMP_CLOSED (renovation): its BOPIS region 088 is not eligible;
  - `S-NAP-004` Naperville, PLANNED and still a DRAFT, with drafted hours and supply.
- **GLOBEX**: `S-MAN-001` Manchester Arndale, EXPRESS, OPEN, Europe/London, DC-MAN Mon/Thu, WHOLESALE-UK assortment,
  click & collect for M1 and M4.

### Read models other services call (`functions/StoreFunctions`, `api/FunctionsController`)

| Call | Answer |
|---|---|
| `GET /stores/{code}/profile` | clusters, contacts, POS codes, departments, areas with shelves, hours, coming exceptions, receiving limits, supply sources, delivery schedules, assortments, stock levels, placements, capabilities, pickup, regions, readiness, open-now |
| `GET /store-overview` | every live store: trading status, local time, open now, capabilities on, ready |
| `GET /stores/{code}/hours?from=&days=` | customer, fulfillment and receiving hours per date, exceptions applied, and where they came from |
| `GET /stores/{code}/open-now` | open, fulfilling, receiving right now in the store's time zone; next opening |
| `GET /stores/{code}/readiness` | can it trade today: blockers and warnings, ACTIVE records only |
| `GET /stores/{code}/delivery-slots?from=&days=` | the weekly schedule as dated slots, CANCELLED where the store does not receive |
| `GET /stores/{code}/replenishment?item=&onHand=&on=` | order quantity up to max in order multiples once at the reorder point, first-priority source, earliest arrival after its lead time and the delivery slot it comes on |
| `GET /stores/{code}/item-locations?item=` | the shelves an item is on today, with facings, and its stock levels |
| `GET /fulfillment-stores?country=&postalCode=&service=` | which store serves a postal code for SAME_DAY, SHIP_FROM_STORE, BOPIS or CURBSIDE: longest prefix, then priority; eligible when trading with the capability on; past the cut-off it goes out the next day |
| `GET /stores/resolve-pos?system=&code=` | which store a POS (or other system's) code means |
| `GET /store-clusters/{code}/stores?on=` | the stores in a cluster on a day |
| `POST /validate` | are these ACTIVE here (`STORE`, `STORE_FORMAT`, `STORE_CLUSTER` by code) |
| `/external-identifiers` | link a record to its id in an ERP, POS or e-commerce system, resolve, unlink |

## Roles

| Caller | Own tenant | Platform template | Other tenants |
|---|---|---|---|
| `mdm-data-steward` | create, edit, deactivate, archive | same (store formats) | platform stewards: read |
| `mdm-approver` | approve, reject, reactivate | same | platform approvers: read |
| `tenant-admin` | steward **and** approver (never on their own change) | - | - |
| `platform-admin` | - | steward and approver; apply template | read |
| `platform-support` | - | read | read |
| `tenant-viewer` | read | - | - |

## POC shortcuts (documented on purpose)

- **Seeded demo rows** have no history or events: they stand for data that existed before the service.
- **Stock on hand** is passed by the caller: inventory is not this service's. Replenishment does not net open orders.
- **Windows end on the day they start**: no overnight store hours (enterprise-service's facility hours can do that).
- **Facility changes are not followed**: a store's facility type and time zone are checked when it is created; later
  changes in enterprise-service are not pulled. **Remote checks are not cached**: each create or edit that changes a
  facility, organization, item, assortment or country makes one call.
- **Daily order limits and cut-offs** are master data: counting orders against them is order management's job.
- **Postal prefixes** are plain prefixes of the normalised postal code (no ranges, no geo radius).

## Code map

```
catalog/      MasterType, FieldSpec, Requests, Lookups, TypeHandler/CodedHandler/DetailHandler, handlers/ (one per type,
              Rules, StoreRefs), HandlerRegistry
change/       MasterDataService (life cycle, readiness, redaction), ChangeRecorder (business_audit + outbox)
functions/    StoreFunctions (profile, overview, hours, open-now, readiness, delivery slots, replenishment, item locations,
              fulfillment stores, POS, clusters), StoreCalendar, ValidationService, ExternalIdService
remote/       OwnerServices (client-credentials calls to reference-data-, enterprise- and item-service, fail closed)
tenant/       TenantContext (scope + role rules), TenantSyncListener, TemplateProvisioner, TemplateReconciler, TenantRegistry
outbox/       OutboxRelay (domain event + audit envelope), AuditEnvelopes
api/          MasterDataController (generic), FunctionsController, PlatformController (catalog, me, approvals, tenants)
ui/           StoreUiController + templates/ui/* (list / detail / form, store profile, store desk, approvals, tenants, guide)
db/migration  V1 schema (= database/scm_store_db.sql), V2 template store formats · db/seed-dev: ACME and GLOBEX demo stores
```
