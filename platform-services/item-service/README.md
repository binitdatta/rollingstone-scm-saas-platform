# item-service

Port **7105** · database **scm_item_db** · Kafka **scm.item.events.v1** (owner), consumes **scm.platform.events.v1**,
publishes audit envelopes to **scm.audit.events.v1** · calls **reference-data-service** (7103) and **enterprise-service** (7104).

What the customer sells, stores and ships (spec MDM-016 to MDM-035): the **merchandise hierarchy**, **brands** and
**products**, every **item** (SKU) with its **packaging ladder** and **barcodes**, variant attributes, substitutes, kit
components, per-facility settings, documents (safety data sheets, certificates), **tariff codes** per country and
period, **assortments**, and the reusable **handling, temperature and hazmat profiles**. Warehouse, inventory, order and
transport services store an item **code** (`COLA-330-CAN`) and ask this service about it: what a scanned barcode is,
how many eaches are in a case, what a kit consists of.

## What it does

### One contract for 17 types (`catalog/`)

`MasterType` lists the types. Each has a handler with its request body, fields, rules, parents and dependents.
`/api/v1/{collection}` serves them all: list, get (ETag), create, update, `approve|reject|deactivate|reactivate|archive`, history.
`/api/v1/catalog` describes every type, and the UI is built from it.

| Group | Types (REST collection) | Key |
|---|---|---|
| Merchandising | `merchandise-categories`, `brands`, `products`, `assortments` | code |
| Items | `items` | code |
| Item details | `item-packagings`, `item-barcodes`, `item-variant-attributes`, `item-substitutions`, `kit-components`, `item-facility-profiles`, `item-documents`, `item-trade-classifications`, `assortment-items` | id |
| Profiles (template) | `handling-profiles`, `temperature-profiles`, `hazmat-profiles` | code |

### Rules worth reading (`catalog/handlers/`, `catalog/handlers/Rules`)

**The hierarchy**
- Categories may not loop (`HIERARCHY_CYCLE`) and go at most 4 levels deep (`CATEGORY_TOO_DEEP`).
- Products hang only on leaf categories (`CATEGORY_NOT_LEAF`), and a category that holds products gets no sub-categories (`CATEGORY_HAS_PRODUCTS`).

**Items**
- FEFO rotation needs lot control and a shelf life; the minimum remaining days at receipt cannot exceed the shelf life.
- Product, base unit, lot, serial and catch-weight control are locked while ACTIVE: stock already counted would change meaning.
- **Readiness** (`readyToActivate`, checked on approve and reactivate): an item goes live only with an EACH packaging level,
  and a dangerous good (hazmat profile) only with a safety data sheet that has not expired (`ITEM_NOT_READY`).

**The packaging ladder** (`ItemPackagingHandler.ladder`)
- One EACH per item, holding exactly one base unit.
- Every bigger level holds a whole number of each smaller level (`PACKAGING_LADDER`): a pallet of 100 is refused next to a case of 6.
- A bigger level cannot weigh less than its contents, nor be smaller in volume (`PACKAGING_LIGHTER_THAN_CONTENTS`, `PACKAGING_SMALLER_THAN_CONTENTS`).
- Dimensions come in threes; net weight never exceeds gross weight.

**Barcodes**
- GTIN-8/12/13/14 must have the right length and a correct GS1 mod-10 check digit (`INVALID_BARCODE`).
- A barcode belongs to one item and package of the tenant (`409 BARCODE_IN_USE`, names the owner).
- A barcode is a fact: it is not updatable. Deactivate it and create another one.

**Kits and substitutes**
- A kit may not contain itself, directly or through sub-kits (`KIT_CYCLE`); components counted in EA come in whole numbers.
- A substitute is another item, with a unique priority per item.

**Periods** (tariff codes, assortment listings)
- Half-open `[validFrom, validTo)`: periods of the same item and country (or assortment) may touch, never overlap (`PERIOD_OVERLAP`).
- Dates are calendar days stored exactly as written (`model/CalendarDateConverter`). Hibernate's UTC setting would otherwise shift a `DATE` column by the server's offset.

**Codes owned by other services** (`remote/OwnerServices`)

| Field | Owner | Type in its catalog |
|---|---|---|
| `baseUomCode`, `preferredPickUomCode` | reference-data-service | `UNIT_OF_MEASURE` |
| `countryCode`, `originCountryCode` | reference-data-service | `COUNTRY` |
| `documentType` | reference-data-service | `DOCUMENT_TYPE` |
| `facilityCode` | enterprise-service | `FACILITY` |
| `inventoryOwnerCode` (the legal entity that owns the stock) | enterprise-service | `LEGAL_ENTITY` |

- Before such a code is stored, this service calls `POST /api/v1/validate` on its owner with `X-Tenant-Id`. It uses its own
  client-credentials token: client `scm-item-service`, audiences `scm-reference-service` and `scm-enterprise-service`, role platform-support.
- The check fails closed: `503 REFERENCE_SERVICE_UNAVAILABLE` / `ENTERPRISE_SERVICE_UNAVAILABLE`. An unknown code gives `422 INVALID_REFERENCE` naming the field.
- Only codes that change are checked, so editing a name never needs the other services.
- The codes are stored as codes (`VARCHAR(64)`), not as ids of another database.
- Display names (facility names on the item profile) are fetched best effort; if enterprise-service is down the page still renders.

**Profiles**
- Temperature: minimum ≤ maximum, −80..60 °C. A frozen item cannot be stored AMBIENT or CHILLED (`TEMPERATURE_STORAGE_MISMATCH`).
- Hazmat: UN number of 4 digits, a known hazard class; classes 3, 4.x, 5.1, 6.1 and 8 need a packing group, explosives, gases, 5.2, 6.2 and 7 have none, class 9 may have one.
- Handling: a non-stackable profile has no stack limit.

**In use**
- Deactivation is refused while ACTIVE records depend on the record (`409 IN_USE`).
- For an item: kits it is part of, substitutions where it is the substitute, assortment listings. Its own packaging and barcodes do not block it.

### Governed life cycle (`change/MasterDataService`)

Every record follows the same life cycle as reference data:
- DRAFT → approve by a second person → ACTIVE.
- Reject needs a comment.
- Records can be deactivated, reactivated and archived.
- `If-Match` is required on every change, and `Idempotency-Key` on every create.
- Each change writes `business_audit` and `outbox_event` in the same transaction.

The outbox relay publishes the domain event (`ItemApproved`, …) and an audit envelope:
- category BUSINESS for record changes;
- category CONFIGURATION for `ItemTemplateApplied`.

A record becomes ACTIVE only when the records it refers to are ACTIVE (`PARENT_NOT_ACTIVE`).

### Tenants and the template (`tenant/`)

**The template** (pseudo-tenant PLATFORM) holds only the profiles:
- 5 handling, 4 temperature and 5 hazmat profiles;
- they are copied into each tenant when the tenant becomes ACTIVE on the platform (`TenantActivated` on Kafka, deduplicated through `inbox_event`, ordered by version);
- a reconciler covers tenants that have no profiles yet;
- `POST /api/v1/tenants/{id}/apply-template` (platform admin) pushes later additions;
- a tenant's catalog is never in the template (`NOT_A_TEMPLATE_TYPE`).

**Local demo data** (`db/seed-dev`, local profile only, re-runnable, never overwrites):
- **ACME**: 16 categories (grocery, home, electronics), 6 brands, 8 products, 14 items (chilled milk, cola, frozen ice
  cream, flammable paint, a lithium-ion power bank, two kits, two DRAFT items), 26 packaging levels with 23 barcodes,
  facility settings at 5 sites, safety data sheets, tariff codes, 3 assortments.
- **GLOBEX**: industrial fasteners and lubricants, 2 items.

### Read models other services call (`functions/ItemFunctions`, `api/FunctionsController`)

| Call | Answer |
|---|---|
| `GET /items/{code}/profile` | product, category path, packaging ladder with barcodes and volumes, readiness, attributes, substitutes, kit, facility settings, documents, tariff codes, assortments |
| `GET /barcodes/{barcode}` | item, package level and quantity, and whether it may be used (both ACTIVE); a mis-read says when the check digit is wrong |
| `GET /items/{code}/convert?quantity=&from=&to=` | quantity between package codes or levels, with the remainder in base units |
| `GET /items/{code}/kit?quantity=` | kit lines and the leaf components to pick, sub-kits exploded |
| `GET /items/{code}/substitutes?quantity=` | substitutes in priority order with the quantity needed |
| `GET /items/{code}/tariff?country=&on=` | the tariff code valid that day |
| `GET /assortments/{code}/items?on=` | the items listed that day |
| `GET /merchandise-categories/tree` | the hierarchy with product counts |
| `GET /item-documents/expiring?days=` | ACTIVE documents expiring soon, soonest first |
| `POST /validate` | are these codes ACTIVE here (e.g. `ITEM COLA-330-CAN`), for services before they store a reference |
| `/external-identifiers` | link a record to its id in SAP/Oracle, resolve, unlink |

## Roles

The roles are the same as in reference-data-service:

| Caller | Own tenant | Platform template | Other tenants |
|---|---|---|---|
| `mdm-data-steward` | create, edit, deactivate, archive | same (profiles) | platform stewards: read |
| `mdm-approver` | approve, reject, reactivate | same | platform approvers: read |
| `tenant-admin` | steward **and** approver (never on their own change) | - | - |
| `platform-admin` | - | steward and approver; apply template | read |
| `platform-support` | - | read | read |
| `tenant-viewer` | read | - | - |

## POC shortcuts (documented on purpose)

- **Seeded demo rows** are ACTIVE and have no history or events: they stand for data that existed before the service.
- **Documents** store an object key and a SHA-256 checksum; the file itself would live in object storage, which this POC does not run.
- **Remote checks are not cached**: each create or update that changes a code makes one call. Production would cache them and invalidate on the owners' event topics.
- **Units**: conversions use the item's own packaging ladder. Conversions between units of different dimensions (KG to L) are not modelled.
- **GS1**: check digits and lengths are verified, company prefixes are not checked against a GS1 registry.

## Code map

```
catalog/      MasterType, FieldSpec, Requests, Lookups, TypeHandler/CodedHandler/DetailHandler, handlers/ (one per type, Rules), HandlerRegistry
change/       MasterDataService (life cycle, readiness), ChangeRecorder (business_audit + outbox), BusinessAudit
functions/    ItemFunctions (profile, scan, convert, kit, substitutes, tariff, assortment, tree, expiring), ValidationService, ExternalIdService
remote/       OwnerServices (client-credentials calls to reference-data-service and enterprise-service /validate, fail closed)
tenant/       TenantContext (scope + role rules), TenantSyncListener, TemplateProvisioner, TemplateReconciler, TenantRegistry
outbox/       OutboxRelay (domain event + audit envelope), AuditEnvelopes
api/          MasterDataController (generic), FunctionsController, PlatformController (catalog, me, approvals, tenants)
ui/           ItemUiController + templates/ui/* (list / detail / form, item, categories, tools, approvals, tenants, guide)
db/migration  V1 schema (= database/scm_item_db.sql), V2 template profiles · db/seed-dev: ACME and GLOBEX demo catalog
```
