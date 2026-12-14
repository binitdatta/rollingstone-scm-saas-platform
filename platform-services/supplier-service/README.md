# supplier-service

Port **7106** · database **scm_supplier_db** · Kafka **scm.supplier.events.v1** (owner), consumes **scm.platform.events.v1**,
publishes audit envelopes to **scm.audit.events.v1** · calls **reference-data-service** (7103), **enterprise-service** (7104)
and **item-service** (7105).

Who the customer buys from (spec MDM-036 to MDM-049): **suppliers** and their categories, sites, addresses and contacts;
**qualification**, **certifications** and **risk assessments**; **contracts** (with revisions), **payment terms**, **bank
details** (a payment-provider token and a masked number) and **EDI / API integration profiles**; and what each supplier
sells: **sourced items** in a purchase unit, the **sites** they come from with lead times, **lanes** to the tenant's
facilities, **capacity** per period and **contract prices** with quantity breaks. Purchasing, replenishment and accounts
payable store a supplier **code** (`SUP-CANCO`) and ask this service who can deliver, how fast and at what price.

## What it does

### One contract for 17 types (`catalog/`)

Every type is served by the same REST contract, `/api/v1/{collection}`, with list, read, create, update, approve,
reject, deactivate, reactivate, archive and history. `GET /api/v1/catalog` describes each type's fields, which fields
are fixed or locked while ACTIVE, and how a record is addressed (by code for suppliers and categories, by id for the rest).

| Group | Types |
|---|---|
| Suppliers | supplier categories (template), suppliers, sites, addresses, contacts |
| Compliance & risk | qualifications, certifications, risk assessments |
| Commercial | contracts, payment terms, bank details, integration profiles |
| Sourcing | sourced items, item sites, lanes, capacity, prices |

Codes owned by other services are stored as **codes** (VARCHAR) and checked with their owner when they change
(`POST /api/v1/validate` there, with this service's own client-credentials token, fail closed):

| Code | Owner |
|---|---|
| countries, subdivisions, currencies, payment terms, incoterms, units | reference-data-service |
| legal entities (the buyer of a contract or payment term), facilities (lane destinations) | enterprise-service |
| items, and their ACTIVE packaging levels (`GET /items/{code}/profile`) | item-service |

### Rules worth reading (`catalog/handlers/`, `catalog/handlers/Rules`)

**Secrets and personal data**
- A tax id, an integration endpoint and a credential are **vault references** (`vault://…`), never values: `SECRET_NOT_REFERENCE`.
  An endpoint with `user:password@` in it: `CREDENTIALS_IN_ENDPOINT`.
- A bank account is a **payment provider token** plus a masked number (`****6789`, `DE89****3000`): `ACCOUNT_NOT_MASKED`.
- Contact e-mail and phone, tax id, provider token and vault paths are **redacted** (`[redacted]`) in `business_audit`,
  the history API and the Kafka events (`TypeHandler.redactedFields`). The API itself returns them to the tenant.

**Onboarding and qualification**
- A supplier becomes ACTIVE only with a REGISTERED address and a contact: `SUPPLIER_NOT_READY`.
- ACTIVE (the record is complete) is not QUALIFIED (we may buy from it). A **qualification** request is approved by a
  second person only when the supplier has an ACTIVE, unexpired certification and its latest ACTIVE risk assessment is
  not CRITICAL (`QUALIFICATION_INCOMPLETE`). Approve → supplier `QUALIFIED`; reject → `REJECTED` (unless already qualified).
- A risk assessment's level must match its score (under 25 LOW, under 50 MEDIUM, under 75 HIGH, else CRITICAL):
  `SCORE_LEVEL_MISMATCH`. The assessor is whoever records it. An approved **CRITICAL** assessment **suspends** a
  qualified supplier: it drops out of every sourcing answer.
- Contracts, bank details and sourced items can only be approved for a QUALIFIED supplier: `SUPPLIER_NOT_QUALIFIED`.

**Money**
- Contract revisions are numbered 1, 2, 3 … (`REVISION_NOT_NEXT`); pending or active revisions of one contract may not
  overlap in time (`PERIOD_OVERLAP`). Approve → `APPROVED`, deactivate → `TERMINATED`.
- One payment term per buyer and currency (`PAYMENT_TERM_EXISTS`).
- Bank details are not editable (`NOT_UPDATABLE`): new details are a new record. Approve = `VERIFIED`, reject = `REJECTED`.
  Only one ACTIVE account per currency (`BANK_DETAILS_ACTIVE_EXISTS`) - changing where money goes is the classic
  invoice fraud, so the old account is deactivated first, after a call-back.

**Sourcing**
- A sourced item's purchase unit is one of the item's ACTIVE packaging levels and must hold what item-service says
  (`CS24` = 24 EA, else `PURCHASE_UNIT_MISMATCH`), or the item's base unit (1), or a unit from reference data (`KG`).
- The minimum order is a whole number of order multiples (`MOQ_NOT_MULTIPLE`). Approval sets `approved`.
- Goods come from MANUFACTURING or WAREHOUSE sites, not offices (`SITE_CANNOT_SHIP`).
- Lead time to a facility = production + handling (item site) + transit (lane).
- Capacity periods are half-open and may not overlap; committed never exceeds available (`OVERCOMMITTED`).
- A price is per purchase unit from a minimum quantity (a break), in the contract's currency, inside the contract's
  validity (`PRICE_OUTSIDE_CONTRACT`), never below the minimum order (`BELOW_MINIMUM_ORDER`); windows of the same break
  may not overlap. Only the end of an ACTIVE price may change.

### Governed life cycle (`change/MasterDataService`)

Every record follows the same life cycle as the other master data services:
- DRAFT → approve by a second person → ACTIVE. Reject needs a comment.
- Records can be deactivated, reactivated and archived; `409 IN_USE` while ACTIVE records depend on them.
- `If-Match` is required on every change, and `Idempotency-Key` on every create.
- Each change writes `business_audit` and `outbox_event` in the same transaction.
- Types can react to the decision (`TypeHandler.onActivated / onRejected / onDeactivated`): that is how a qualification
  qualifies its supplier, bank details become VERIFIED and a contract APPROVED or TERMINATED. Those follow-on changes are
  recorded too (`SupplierQualificationChanged`).

The outbox relay publishes the domain event (`SupplierApproved`, …) and an audit envelope: category BUSINESS for
record changes, CONFIGURATION for `SupplierTemplateApplied`.

### Tenants and the template (`tenant/`)

**The template** (pseudo-tenant PLATFORM) holds only the 6 standard **supplier categories** (raw materials, packaging,
finished goods, contract manufacturing, MRO, logistics services). They are copied into each tenant when it becomes
ACTIVE on the platform (`TenantActivated` on Kafka, deduplicated through `inbox_event`); a reconciler covers tenants
without categories; `POST /api/v1/tenants/{id}/apply-template` (platform admin) pushes later additions. A tenant's
suppliers are never in the template (`NOT_A_TEMPLATE_TYPE`).

**Local demo data** (`db/seed-dev`, local profile only, re-runnable, never overwrites):
- **ACME** (buyer `ACME-US`, facilities `DC-CHI`, `DC-NJ`, `FC-LAX`):
  - `SUP-CANCO` (can filler, Detroit): cola and cola zero per `CS24`, 3 price breaks, lanes to DC-CHI and DC-NJ, capacity, EDI;
  - `SUP-ATLBEV` (Newark): cola per pallet `PL2400` - cheaper per can, slower to Chicago;
  - `SUP-PRAIRIE` (dairy): milk per `CS12`, almost no free capacity in December;
  - `SUP-VOLTIX` (Shenzhen): power banks, HIGH risk, 21-28 days FOB, API integration;
  - `SUP-MIDCHEM`: SUSPENDED after a CRITICAL assessment - its cleaner source is not eligible;
  - `SUP-COASTAL`: in onboarding - ACTIVE, qualification request, contract, source and bank details still DRAFT.
- **GLOBEX** (buyer `GLX-UK`, `DC-MAN`): `SUP-FASTENCO` - bolts per `BX100` and per `KG`, grease per `CS24`, prices in GBP.

### Read models other services call (`functions/SupplierFunctions`, `api/FunctionsController`)

| Call | Answer |
|---|---|
| `GET /suppliers/{code}/profile` | sites, addresses, contacts, qualifications, certifications (expired?), risk, contracts (buyer name from enterprise-service), payment terms, bank details, integrations, sourced items with sites, lanes, capacity and prices; readiness: may the tenant order and pay today |
| `GET /items/{itemCode}/sources?quantity=&destination=&on=` | every source of the item: order quantity rounded to purchase unit, multiple and minimum; the price break; fastest site with a lane to the facility; lead days and arrival; free capacity; eligible or why not. Eligible and fastest first, `best` |
| `GET /suppliers/{code}/items/{sku}/price?quantity=&on=` | the price break that applies to a quantity on a day, and all breaks |
| `GET /supplier-certifications/expiring?days=` | ACTIVE certifications expiring soon, soonest first, with the supplier's qualification |
| `POST /validate` | are these codes ACTIVE here (e.g. `SUPPLIER SUP-CANCO`), for services before they store a reference |
| `/external-identifiers` | link a record to its id in SAP/Oracle (vendor number), resolve, unlink |

## Roles

| Caller | Own tenant | Platform template | Other tenants |
|---|---|---|---|
| `mdm-data-steward` | create, edit, deactivate, archive | same (supplier categories) | platform stewards: read |
| `mdm-approver` | approve, reject, reactivate (qualify, verify bank details) | same | platform approvers: read |
| `tenant-admin` | steward **and** approver (never on their own change) | - | - |
| `platform-admin` | - | steward and approver; apply template | read |
| `platform-support` | - | read | read |
| `tenant-viewer` | read | - | - |

## POC shortcuts (documented on purpose)

- **Seeded demo rows** have no history or events: they stand for data that existed before the service.
- **Vault and payment provider** are not running: the service stores and checks the *shape* of references and tokens;
  nothing ever resolves them. Documents (certificates, contracts) are object-storage keys.
- **Remote checks are not cached**: each create or update that changes a code makes one call. Production would cache
  them and invalidate on the owners' event topics. If item-service is down, sourced items cannot be added (`503`).
- **Sourcing** compares lead time and price per base unit; it does not convert currencies, and capacity is per item site
  and period without reserving anything (orders would commit capacity in a procurement service).
- **Sanctions screening and duplicate-supplier detection** are not modelled.

## Code map

```
catalog/      MasterType, FieldSpec, Requests, Lookups, TypeHandler/CodedHandler/DetailHandler, handlers/ (one per type,
              Rules, SupplierRefs, QualificationStatus), HandlerRegistry
change/       MasterDataService (life cycle, readiness, decision hooks, redaction), ChangeRecorder (business_audit + outbox)
functions/    SupplierFunctions (profile, sources, price, expiring), ValidationService, ExternalIdService
remote/       OwnerServices (client-credentials calls to reference-data-, enterprise- and item-service, fail closed)
tenant/       TenantContext (scope + role rules), TenantSyncListener, TemplateProvisioner, TemplateReconciler, TenantRegistry
outbox/       OutboxRelay (domain event + audit envelope), AuditEnvelopes
api/          MasterDataController (generic), FunctionsController, PlatformController (catalog, me, approvals, tenants)
ui/           SupplierUiController + templates/ui/* (list / detail / form, supplier profile, sourcing, approvals, tenants, guide)
db/migration  V1 schema (= database/scm_supplier_db.sql), V2 template categories · db/seed-dev: ACME and GLOBEX demo suppliers
```
