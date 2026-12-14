# enterprise-service

Port **7104** · database **scm_enterprise_db** · Kafka **scm.enterprise.events.v1** (owner), consumes
**scm.platform.events.v1**, publishes audit envelopes to **scm.audit.events.v1** · calls **reference-data-service** (7103).

Who the customer is and where it operates (spec MDM-002 to MDM-006): the **enterprise** and its **legal entities**, the
**organization** hierarchy with **business units** and **cost centers**, **geographic regions**, and every **facility**
with its addresses, contacts, opening hours, capabilities, the flows between facilities (supplies, returns, backup),
the **distribution networks** they form and which organization is responsible for what. Warehouse, inventory, order
and transport services store a facility **code** (`DC-CHI`) and ask this service about it.

## What it does

### One contract for 18 types (`catalog/`)

`MasterType` lists the types. Each has a handler with its request body, fields, rules, parents and dependents.
`/api/v1/{collection}` serves them all: list, get (ETag), create, update, `approve|reject|deactivate|reactivate|archive`, history.
`/api/v1/catalog` describes every type, and the UI is built from it.

| Group | Types (REST collection) | Key |
|---|---|---|
| Corporate structure | `enterprises`, `legal-entities`, `organizations`, `business-units`, `cost-centers` | code |
| Facilities | `facilities`, `geographic-regions` | code |
| Facility details | `facility-addresses`, `facility-contacts`, `facility-operating-hours`, `facility-capabilities` | id |
| Network | `distribution-networks` (code), `network-facilities`, `facility-relationships`, `organization-facilities` | id |
| Vocabularies (template) | `organization-types`, `facility-types`, `capabilities` | code |

### Rules worth reading (`catalog/handlers/`)

**Trees stay trees**
- Organizations and regions may not loop (`HIERARCHY_CYCLE`).
- An organization's parent and legal entity must belong to its enterprise.
- A region inside a country cannot hold a sub-region in another country.

**Facilities**
- The time zone must be an IANA region id (`America/Chicago`). Fixed offsets are refused because they ignore daylight saving time.
- Latitude and longitude come together or not at all.
- Organization and type are locked while ACTIVE.
- The code never changes: other services store it.

**Opening hours** (`functions/OpeningWindow`)
- Windows are minutes on the ISO week, treated as a circle.
- A night shift (`nextDay`) runs past midnight, and Sunday night wraps into Monday.
- Windows of a site may not overlap; windows that only touch end to start are allowed (two shifts).
- Times are the site's wall clock and are stored exactly as written (`model/WallClockTimeConverter`). Hibernate's UTC setting would otherwise shift a `TIME` column by the server's offset.

**Flows**
- `SUPPLIES` links may not form a loop, directly or through other sites (`SUPPLY_CYCLE`).
- A flow has nothing to edit: deactivate it and create another one.

**Codes owned by reference-data-service** (`reference/ReferenceDataClient`)
- These are base currency, country, and subdivision (state).
- Before such a code is stored, this service calls `POST /api/v1/validate` on reference-data-service. It uses its own client-credentials token: client `scm-enterprise-service`, audience `scm-reference-service`, role platform-support.
- The check fails closed. If reference-data-service cannot answer, the change is refused with `503 REFERENCE_SERVICE_UNAVAILABLE`.
- Only codes that change are checked, so editing a name never needs the other service.

**In use**
- Deactivation is refused while ACTIVE records depend on the record (`409 IN_USE`).
- For a facility, its flows, network memberships and responsibilities block deactivation. Its own addresses and hours do not.

### Governed life cycle (`change/MasterDataService`)

Every record follows the same life cycle as reference data:
- DRAFT → approve by a second person → ACTIVE.
- Reject needs a comment.
- Records can be deactivated, reactivated and archived.
- `If-Match` is required on every change, and `Idempotency-Key` on every create.
- Each change writes `business_audit` and `outbox_event` in the same transaction.

The outbox relay publishes the domain event (`FacilityApproved`, …) and an audit envelope:
- category BUSINESS for record changes;
- category CONFIGURATION for `EnterpriseTemplateApplied`.

A record becomes ACTIVE only when the records it refers to are ACTIVE (`PARENT_NOT_ACTIVE`).

### Tenants and the template (`tenant/`)

**The template** (pseudo-tenant PLATFORM) holds only the vocabularies:
- 8 organization types, 9 facility types and 12 capabilities;
- their codes are copied into each tenant when the tenant becomes ACTIVE on the platform (`TenantActivated` on Kafka, deduplicated through `inbox_event`, ordered by version);
- a reconciler covers tenants that have no vocabularies yet;
- `POST /api/v1/tenants/{id}/apply-template` (platform admin) pushes later additions;
- a tenant's own structure is never in the template (`NOT_A_TEMPLATE_TYPE`).

**Local demo data** (`db/seed-dev`, local profile only, re-runnable, never overwrites):
- **ACME**: USD, 2 legal entities (US, DE), 6 organizations, 3 business units, 4 cost centers, 7 regions, 6 facilities with addresses, contacts, 45 opening windows (including a night shift), 13 capabilities, 5 flows, 2 networks.
- **GLOBEX**: GBP, 1 legal entity, 2 organizations, 2 facilities.

### Read models other services call (`functions/StructureService`, `api/FunctionsController`)

| Call | Answer |
|---|---|
| `GET /enterprises/{code}/structure` | legal entities, organization tree with business units, cost centers, facilities; networks |
| `GET /facilities/{code}/profile` | addresses, contacts, hours, capabilities, flows in and out, networks, responsibilities, open now |
| `GET /facilities/{code}/open?at=` | open or closed at that moment in the site's own time zone; the next opening if closed |
| `GET /facilities/with-capability?capability=&region=` | ACTIVE sites with an ACTIVE, enabled capability, region subtree included |
| `GET /distribution-networks/{code}/graph` | members with roles, and the flows between members |
| `POST /validate` | are these codes ACTIVE here (e.g. `FACILITY DC-CHI`), for services before they store a reference |
| `/external-identifiers` | link a record to its id in SAP/Oracle, resolve, unlink |

## Roles

The roles are the same as in reference-data-service:

| Caller | Own tenant | Platform template | Other tenants |
|---|---|---|---|
| `mdm-data-steward` | create, edit, deactivate, archive | same (vocabularies) | platform stewards: read |
| `mdm-approver` | approve, reject, reactivate | same | platform approvers: read |
| `tenant-admin` | steward **and** approver (never on their own change) | - | - |
| `platform-admin` | - | steward and approver; apply template | read |
| `platform-support` | - | read | read |
| `tenant-viewer` | read | - | - |

## POC shortcuts (documented on purpose)

- **Seeded demo rows** are ACTIVE and have no history or events: they stand for data that existed before the service.
- **Opening hours** are a weekly pattern. Holidays and exceptions come from business calendars in reference-data-service, which a production version would combine with these hours.
- **No distance or geocoding**: coordinates are stored and shown, but not computed from the address.
- **Reference checks are not cached**: each create or update that changes a code makes one call. Production would cache them and invalidate on `scm.reference.events.v1`.
- **The sales and purchasing organizations** (MDM-007, MDM-008) are organization types (`SALES`, `PROCUREMENT`) in this schema, not separate tables.

## Code map

```
catalog/      MasterType, FieldSpec, Requests, Lookups, TypeHandler/CodedHandler/DetailHandler, handlers/ (one per type), HandlerRegistry
change/       MasterDataService (life cycle), ChangeRecorder (business_audit + outbox), BusinessAudit
functions/    StructureService (structure, profile, open, capability search, network), OpeningWindow, ValidationService, ExternalIdService
reference/    ReferenceDataClient (client-credentials call to reference-data-service /validate, fail closed)
tenant/       TenantContext (scope + role rules), TenantSyncListener, TemplateProvisioner, TemplateReconciler, TenantRegistry
outbox/       OutboxRelay (domain event + audit envelope), AuditEnvelopes
api/          MasterDataController (generic), FunctionsController, PlatformController (catalog, me, approvals, tenants)
ui/           EnterpriseUiController + templates/ui/* (list / detail / form, structure, facility, network, find, approvals, tenants, guide)
db/migration  V1 schema (= database/scm_enterprise_db.sql), V2 template vocabularies · db/seed-dev: ACME and GLOBEX demo structure
```
