# carrier-master-service

Port **7109** · database **scm_carrier_db** · Kafka **scm.carrier.events.v1** (owner), consumes **scm.platform.events.v1**,
publishes audit envelopes to **scm.audit.events.v1** · calls **reference-data-service** (7103) and **enterprise-service** (7104).

Who moves the tenant's freight: **carriers** with their **sites**, **contacts**, **fleet** and **integration profiles**;
the **services** they sell and the **limits** of each; **transport zones** (postal code prefixes), **lanes** between
zones and the **carrier lanes** (a carrier's service on a lane, with transit time and preference) and the **capacity**
committed on them; **contracts** with **rate cards** and their **tiers**, **accessorial rates** and **fuel surcharge**
schedules; and the **insurance** and **compliance documents** that decide whether a carrier may be used at all.
Order management and transport planning store a carrier **code** (`GLF`) or **carrier service** (`GLF/LTL-STD`) and ask
this service who can carry a consignment, at what price, arriving when.

## What it does

### One contract for 22 types (`catalog/`)

Every type is served by the same generic API (`/api/v1/{collection}`) and UI, driven by its `TypeHandler`: fields,
create/apply, view, parents (must be ACTIVE before a child is approved), readiness before approval, decision hooks
and active dependents. `GET /api/v1/catalog` lists them with their fields.

| Group | Types (collection) |
|---|---|
| Carriers | `carriers` (code), `carrier-sites`, `carrier-contacts`, `carrier-equipment`, `equipment-types` (code, template), `carrier-integration-profiles` |
| Services & network | `carrier-services`, `carrier-service-constraints`, `transport-zones` (code), `transport-zone-members`, `transport-lanes` (code), `carrier-lanes`, `carrier-capacity-commitments` |
| Contracts & rates | `carrier-contracts`, `freight-rate-cards`, `freight-rate-tiers`, `accessorial-types` (code, template), `carrier-accessorial-rates`, `fuel-surcharge-schedules`, `fuel-surcharge-tiers` |
| Compliance | `carrier-insurance`, `carrier-compliance-documents` |

References between records are **codes** in requests and views (`carrierCode`, `serviceCode`, `laneCode`,
`contractNumber`), ids only where a record has no code (`carrierLaneId`, `rateCardId`, `scheduleId`). Codes owned by
other services are stored as codes and checked with their owner: countries and currencies (reference data), the
facility a carrier site serves (enterprise).

### Rules worth reading (`catalog/handlers/`, `catalog/handlers/Rules`)

- **Qualification** (`CarrierQualification`): ACTIVE means the record is complete (a contact and a service:
  `CARRIER_NOT_READY`); **APPROVED** means the tenant may tender: ACTIVE CARGO and AUTO_LIABILITY insurance in force and
  a valid OPERATING_AUTHORITY. Approving or deactivating a policy or document recomputes it (APPROVED ↔ SUSPENDED,
  recorded as `CarrierQualificationChanged`). US auto liability is at least USD 750,000 (`BELOW_MINIMUM_COVERAGE`).
  Read models check the dates again on the day they answer, so a policy that simply runs out also stops tendering.
- **Carrier type → modes**: a parcel carrier sells PARCEL/COURIER, a road carrier LTL/FTL, a multimodal one anything
  (`MODE_NOT_OFFERED`). Parcel and courier services need a weight limit; hazmat needs a valid HAZMAT_PERMIT, road cold
  chain temperature-controlled equipment in the fleet - checked on approval and on edits of ACTIVE limits.
- **Zones**: a postal code belongs to the zone with the **longest** matching prefix; the same prefix in two live zones
  of one country is `POSTAL_PREFIX_TAKEN`. One lane per zone pair and direction (`LANE_EXISTS`).
- **Periods**: carrier lanes of the same carrier/service/lane, rate cards of one carrier lane, accessorial rates of one
  accessorial and contract, fuel schedules of a contract may not overlap; rates lie inside their contract
  (`RATE_OUTSIDE_CONTRACT`, and `RATES_OUTSIDE_CONTRACT` when the contract is shortened); a contract is approved only
  for an APPROVED carrier, not after it ended, without overlapping another ACTIVE contract in the same currency.
- **Bands** are half open `[lower, upper)`: 0-500 and 500-2000 touch without overlapping (`TIER_OVERLAP`,
  `INVALID_BAND`). A rate card or fuel schedule needs a tier before approval.
- **Capacity**: all commitments of a carrier for an equipment type on one day fit its ACTIVE fleet (`EXCEEDS_FLEET`);
  the fleet cannot drop below the busiest coming day (`FLEET_BELOW_COMMITMENTS`); weight fits loads × payload.
- **Integrations**: endpoints are https or `config://` references without credentials (`CREDENTIALS_IN_ENDPOINT`);
  credentials are vault references (`SECRET_NOT_REFERENCE`), required for API and SFTP. Endpoint and secret reference,
  like contact names, e-mails and phones, are redacted in history and events.
- **Documents** (contracts, certificates, permits) are object-storage keys (`INVALID_OBJECT_KEY`); no file is stored here.

### Governed life cycle (`change/MasterDataService`)

- DRAFT → approve by a second person → ACTIVE. Reject needs a comment.
- Records can be deactivated, reactivated and archived; `409 IN_USE` while ACTIVE records depend on them.
- `If-Match` is required on every change, and `Idempotency-Key` on every create.
- Each change writes `business_audit` and `outbox_event` in the same transaction.
- Decision hooks: a contract becomes APPROVED / TERMINATED with its record; insurance and documents recompute the
  carrier's qualification; a carrier rejected while PENDING becomes REJECTED.

The outbox relay publishes the domain event (`CarrierApproved`, `CarrierQualificationChanged`, …) and an audit
envelope: category BUSINESS for record changes, CONFIGURATION for `CarrierTemplateApplied`.

### Tenants and the template (`tenant/`)

**The template** (pseudo-tenant PLATFORM) holds 6 **equipment types** (53' dry van and reefer, flatbed, box truck,
40' high-cube container, parcel van, with payload and cube) and 8 **accessorial types** (liftgate, residential, inside
delivery, appointment, detention, hazmat, limited access, redelivery). They are copied into each tenant when it becomes
ACTIVE (`TenantActivated` on Kafka, deduplicated through `inbox_event`); a reconciler covers tenants without them;
`POST /api/v1/tenants/{id}/apply-template` (platform admin) pushes later additions. Carriers, zones, lanes, contracts
and rates are the tenant's own (`NOT_A_TEMPLATE_TYPE`).

**Local demo data** (`db/seed-dev`, local profile only, re-runnable, never overwrites) - all carriers are invented:
- **ACME**: zones Z-CHICAGO (606-608), Z-JOLIET (604), Z-COLUMBUS (430-432), Z-NJ (070-072, 088), Z-LA (900-901);
  lanes CHI-COL, CHI-JOL, NJ-CHI, CHI-LA.
  - `GLF` Great Lakes Freight (LTL, SCAC GLFT): LTL-STD and FTL-DRY, contract `GLF-2026`, LTL by weight
    (0-500 kg 0.42, 500-2000 0.31, 2000-9000 0.22 with minimums), FTL flat 1450, liftgate 85, residential 120,
    detention 75/h, diesel-indexed fuel surcharge 18-28 %, hazmat permit, 12 dry vans with capacity committed;
  - `PRF` Prairie Reefer Lines: reefer FTL, cold chain; its cargo policy ends 2027-01-10;
  - `SBX` SwiftBox Parcel: GROUND and EXPRESS, a price per weight bracket (ZONE), 68 kg limit;
  - `HWY` Highway One: cheapest FTL on CHI-COL but SUSPENDED (cargo policy ended 2026-11-30);
  - `LSC` Lakeshore Couriers: still a DRAFT, to onboard.
- **GLOBEX**: Z-MANCHESTER (M1-M4) → Z-LEEDS (LS), Pennine Road Haulage in GBP: FTL by distance (1.85/km, minimum
  180), pallets 38 each (minimum 60).

### Read models other services call (`functions/CarrierFunctions`, `api/FunctionsController`)

| Call | Answer |
|---|---|
| `GET /carriers/{code}/profile` | sites, contacts, fleet, integrations, services with limits, lanes with rate cards, contracts with rates and fuel schedules, insurance, documents, qualification gaps, readiness today |
| `GET /carriers/{code}/readiness?on=` | may freight be tendered on that day: blockers (not ACTIVE, not qualified, insurance or authority gap, no contract, no lane, no rate) and warnings (unpriced lane, no integration, no dispatch contact, insurance ending within 30 days) |
| `GET /shipping-options?from=US:60608&to=US:43215&weightKg=&pallets=&shipDate=&hazmat=&coldChain=&lengthCm=&girthCm=&fuelIndex=&accessorials=&carrier=` | `from` may also be `FACILITY:DC-CHI`: the postal code is then that of the facility's physical address in enterprise-service (503 when it cannot be asked). Rate shopping: zones by longest prefix, the lane, every carrier lane valid on the ship date priced (line haul by basis and tier with minimum, fuel % for the index, accessorials), delivery date in working days; cheapest eligible first, `best` and `fastest`, ineligible ones with reasons |
| `GET /transport-zones/resolve?country=&postalCode=` | the zone and the prefix that matched |
| `GET /carrier-compliance/expiring?days=` | ACTIVE policies and documents ending soon, expired ones included |
| `GET /carrier-qualification` | every carrier, its qualification and today's gaps |
| `POST /validate` | are these ACTIVE here (`CARRIER GLF`, `CARRIER_SERVICE GLF/LTL-STD`) |
| `/external-identifiers` | link a record to its id in a TMS or ERP, resolve, unlink |

Pricing by basis: **WEIGHT** unit rate × kg, **DISTANCE** × the lane's km, **PALLET** × pallets, **FLAT** and **ZONE**
the unit rate itself (ZONE picks the band by weight: a price per weight bracket); never below the tier's minimum.

## Roles

| Caller | Own tenant | Platform template | Other tenants |
|---|---|---|---|
| `mdm-data-steward` | create, edit, deactivate, archive | same (equipment and accessorial types) | platform stewards: read |
| `mdm-approver` | approve, reject, reactivate | same | platform approvers: read |
| `tenant-admin` | steward **and** approver (never on their own change) | - | - |
| `platform-admin` | - | steward and approver; apply template | read |
| `platform-support` | - | read | read |
| `tenant-viewer` | read | - | - |

## POC shortcuts (documented on purpose)

- **Seeded demo rows** have no history or events: they stand for data that existed before the service.
- **Fuel index**: the caller passes today's diesel price; no index feed is read. Without it totals exclude fuel.
- **Currencies** are not converted: options in several currencies are listed as they are.
- **Transit** counts Monday to Friday; holidays and pick-up cut-offs are not considered. Delivery windows of the
  consignee are customer-master's (its delivery promise).
- **Remote checks are not cached**: each create or update that changes a country, currency or facility makes one call.
- **Qualification** is not re-evaluated on a schedule: the stored status changes on approvals and deactivations, the
  read models check the dates every time (a lapsed policy blocks tendering even before anyone deactivates it).

## Code map

```
catalog/      MasterType, FieldSpec, Requests, Lookups, TypeHandler/CodedHandler/DetailHandler, handlers/ (one per type,
              Rules, CarrierRefs, CarrierQualification, Fleet), HandlerRegistry
change/       MasterDataService (life cycle, readiness, decision hooks, redaction), ChangeRecorder (business_audit + outbox)
functions/    CarrierFunctions (profile, readiness, zones, shipping options, expiring, qualification), Promise, ValidationService, ExternalIdService
remote/       OwnerServices (client-credentials calls to reference-data- and enterprise-service, fail closed)
tenant/       TenantContext (scope + role rules), TenantSyncListener, TemplateProvisioner, TemplateReconciler, TenantRegistry
outbox/       OutboxRelay (domain event + audit envelope), AuditEnvelopes
api/          MasterDataController (generic), FunctionsController, PlatformController (catalog, me, approvals, tenants)
ui/           CarrierUiController + templates/ui/* (list / detail / form, carrier profile, shipping desk, approvals, tenants, guide)
db/migration  V1 schema (= database/scm_carrier_db.sql), V2 template equipment and accessorial types · db/seed-dev: ACME and GLOBEX demo carriers
```
