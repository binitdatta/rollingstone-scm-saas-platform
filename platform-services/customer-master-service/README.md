# customer-master-service

Port **7108** · database **scm_customer_db** · Kafka **scm.customer.events.v1** (owner), consumes **scm.platform.events.v1**,
publishes audit envelopes to **scm.audit.events.v1** · calls **reference-data-service** (7103), **enterprise-service** (7104)
and **item-service** (7105).

Who the tenant sells to: **customers** (people, businesses, public bodies) in **customer groups**, with their **addresses**,
**contacts**, **channel identities**, **documents** and **hierarchy**; **accounts** with the selling legal entity, currency,
payment term, **credit reviews** and **holds**; per account the **ship-to / bill-to** addresses, **delivery windows**,
**service level**, **shipping preference**, **tax profile** and **return policy**, and the customer's **own item codes**;
and **consent** and **privacy requests**. Order capture, customer service and invoicing store a customer **code**
(`C-MIDWEST-GROCERS`) or **account number** (`MW-100045`) and ask this service whether the account may order now, when
an order would arrive, and what the customer's item code means.

## What it does

### One contract for 19 types (`catalog/`)

Every type is served by the same REST contract, `/api/v1/{collection}`, with list, read, create, update, approve,
reject, deactivate, reactivate, archive and history. `GET /api/v1/catalog` describes each type's fields, which fields
are fixed or locked while ACTIVE, and how a record is addressed (by code for customers and groups, by id for the rest).

| Group | Types |
|---|---|
| Customers | customer groups (template), customers, addresses, contacts, relationships, channel identities, documents |
| Accounts & credit | accounts, ship-to / bill-to, credit reviews, holds, tax profiles |
| Service & delivery | service levels, delivery windows, shipping preferences, return policies, customer item codes |
| Privacy | consents, privacy requests |

Codes owned by other services are stored as **codes** (VARCHAR) and checked with their owner when they change
(`POST /api/v1/validate` there, with this service's own client-credentials token, fail closed):

| Code | Owner |
|---|---|
| countries, subdivisions, currencies, payment terms, tax classifications, reason codes | reference-data-service |
| legal entities (the selling company of an account) | enterprise-service |
| items, and their ACTIVE packaging levels (`GET /items/{code}/profile`) | item-service |

Carrier and service codes of a shipping preference are stored as given: no carrier master exists yet.

### Rules worth reading (`catalog/handlers/`, `catalog/handlers/Rules`)

**Customers and addresses**
- A customer becomes ACTIVE only with an address: `CUSTOMER_NOT_READY`. A BUSINESS or GOVERNMENT customer needs a legal
  name (`LEGAL_NAME_REQUIRED`): invoices go to it.
- Lifecycle (DRAFT/ACTIVE/…) is the record; **customer status** is commercial: `PENDING` until approved, `ACTIVE`,
  `BLOCKED` while a FRAUD or COMPLIANCE hold is placed on any of its accounts, `CLOSED` when deactivated
  (`CustomerStatus`, recorded as `CustomerStatusChanged`).
- Approving an address **is** its validation (`VALID`); rejecting marks it `INVALID`; moving a draft resets it to
  `UNVERIFIED`. Subdivision must belong to the country (`SUBDIVISION_COUNTRY_MISMATCH`), coordinates come in pairs.
- Relationships (corporate parent, bill-to parent, buying group, franchise) may not loop (`RELATIONSHIP_CYCLE`); a
  customer has one corporate parent at a time.

**Accounts and credit**
- Account numbers are unique per tenant. WHOLESALE and 3PL accounts need a payment term; RETAIL and MARKETPLACE accounts
  are paid up front: credit `NOT_APPLICABLE`. Others start in credit `REVIEW`.
- **Nobody types a credit limit.** Only an approved **credit review** changes the account: APPROVED sets the limit,
  HOLD puts credit on hold, DECLINED sets HOLD with limit 0 (`CustomerAccountCreditStatusChanged`). A review is a fact:
  never edited, never reactivated; one may wait at a time (`CREDIT_REVIEW_PENDING`); HOLD and DECLINED need a reason.
- A **hold** (CREDIT, COMPLIANCE, FRAUD, OPERATIONAL, with a reason code from reference data) is placed when approved and
  released when deactivated (`releasedAt`, `releasedBy`). A released hold is never re-placed (`HOLD_RELEASED`).
- One default address per role and account; delivery windows only at a SHIP_TO, in one IANA time zone per ship-to,
  never overlapping.

**Tax**
- The tax class must belong to the jurisdiction's country (`TAX_CLASS_JURISDICTION_MISMATCH`). An **exempt** class needs
  the id of a live TAX_EXEMPTION_CERTIFICATE of the same customer, and may not outlast it
  (`EXEMPTION_OUTLASTS_CERTIFICATE`). A certificate in use cannot be deactivated (`IN_USE`).
- Documents are a storage key plus the file's SHA-256: the file itself is never stored here.

**Consent and privacy**
- A consent is recorded as given: ACTIVE at once, never edited. The **latest** decision per purpose counts; never asked
  means no consent. GRANTED needs evidence (`EVIDENCE_REQUIRED`).
- A privacy request is due 30 days after receipt by default, at most 90. Approving an **ERASURE** request erases and
  archives the contacts and, for a person, the name, street and coordinates (city and country stay for tax records);
  every changed record carries `PersonalDataErased`.
- Names, streets, coordinates, e-mails and phones are **redacted** (`[redacted]`) in `business_audit`, the history API
  and the Kafka events (`TypeHandler.redactedFields`). The API itself returns them to the tenant.

### Governed life cycle (`change/MasterDataService`)

Every record follows the same life cycle as the other master data services:
- DRAFT → approve by a second person → ACTIVE. Reject needs a comment.
- Records can be deactivated, reactivated and archived; `409 IN_USE` while ACTIVE records depend on them.
- `If-Match` is required on every change, and `Idempotency-Key` on every create.
- Each change writes `business_audit` and `outbox_event` in the same transaction.
- Types can react to the decision (`TypeHandler.onActivated / onRejected / onDeactivated`): that is how a credit review
  sets the account's credit, a hold blocks the customer and an erasure request erases. Those follow-on changes are
  recorded too.

The outbox relay publishes the domain event (`CustomerApproved`, …) and an audit envelope: category BUSINESS for
record changes, CONFIGURATION for `CustomerTemplateApplied`.

### Tenants and the template (`tenant/`)

**The template** (pseudo-tenant PLATFORM) holds only the 6 standard **customer groups** (retail consumer, key account,
wholesale, marketplace, public sector, employee). They are copied into each tenant when it becomes ACTIVE on the
platform (`TenantActivated` on Kafka, deduplicated through `inbox_event`); a reconciler covers tenants without groups;
`POST /api/v1/tenants/{id}/apply-template` (platform admin) pushes later additions. A tenant's customers are never in
the template (`NOT_A_TEMPLATE_TYPE`).

**Local demo data** (`db/seed-dev`, local profile only, re-runnable, never overwrites):
- **ACME** (seller `ACME-US`):
  - `C-MIDWEST-GROCERS` (wholesale, account `MW-100045`): credit APPROVED 250000, NET30; ships to `DC-JOLIET`
    Mon-Fri 06:00-14:00 Chicago, 2 days (KEY_ACCOUNT); tax-exempt for resale with a certificate on file; their item
    codes `88231`, `88232`, `40017`; EDI identity; buying group of QuickMart;
  - `C-JANE-DOE` (person, `WEB-000981`, retail): withdrew marketing e-mail consent; an ACCESS request is open;
  - `C-LAKEVIEW-SD61` (school district, `SD61-0001`): credit review waiting for approval;
  - `C-QUICKMART` (`QM-2001`): on CREDIT hold, credit HOLD - cannot order;
  - `C-HARBOR-CAFE`: a draft with an unverified address.
- **GLOBEX** (seller `GLX-UK`): `C-NORTHERN-DIY` (`ND-7001`, GBP, NET60, deliveries to `DC-LEEDS`).

### Read models other services call (`functions/CustomerFunctions`, `api/FunctionsController`)

| Call | Answer |
|---|---|
| `GET /customers/{code}/profile` | addresses, contacts, channels, documents, hierarchy, current consents, privacy requests; every account with its addresses, windows, service, shipping, tax, returns, credit reviews, holds, item codes and order readiness |
| `GET /customer-accounts/by-number/{n}/order-readiness?shipTo=` | may the account order now, every blocker (customer or account not ACTIVE, BLOCKED, on hold, credit not approved, no ship-to / bill-to) and warning (no tax or service profile); the ship-to, bill-to, credit, tax and service in force |
| `GET /customer-accounts/by-number/{n}/return-terms` | the return policy agreed with the account that is in force today, for returns in order-management; `policyCode` null when nothing is agreed |
| `GET /customer-accounts/by-number/{n}/delivery-promise?shipTo=&from=` | delivery days counted in working days (Mon-Fri) in the ship-to's time zone, then the first delivery window on or after that day, in local time and UTC |
| `GET /customer-accounts/by-number/{n}/items/{customerItemCode}` | our item and the unit the customer orders in |
| `GET /customers/{code}/consents/{purpose}` | GRANTED, WITHDRAWN or NONE, with when and under which policy |
| `GET /customer-privacy-requests/due?days=` | open requests due soon (overdue first) |
| `POST /validate` | are these codes ACTIVE here (`CUSTOMER C-MIDWEST-GROCERS`, `CUSTOMER_ACCOUNT MW-100045`), for services before they store a reference |
| `/external-identifiers` | link a record to its id in a CRM or ERP, resolve, unlink |

## Roles

| Caller | Own tenant | Platform template | Other tenants |
|---|---|---|---|
| `mdm-data-steward` | create, edit, deactivate (release a hold), archive | same (customer groups) | platform stewards: read |
| `mdm-approver` | approve, reject, reactivate (credit reviews, holds, erasure) | same | platform approvers: read |
| `tenant-admin` | steward **and** approver (never on their own change) | - | - |
| `platform-admin` | - | steward and approver; apply template | read |
| `platform-support` | - | read | read |
| `tenant-viewer` | read | - | - |

## POC shortcuts (documented on purpose)

- **Seeded demo rows** have no history or events: they stand for data that existed before the service.
- **Address validation** is the approver's judgement; no address-verification service is called. Documents are
  object-storage keys; no storage is running.
- **Remote checks are not cached**: each create or update that changes a code makes one call. Production would cache
  them and invalidate on the owners' event topics. If item-service is down, item codes cannot be added (`503`).
- **Delivery promise** counts Monday to Friday as working days; it does not read the business calendars of
  reference-data-service, the warehouse's cut-off times or carrier transit times. Credit exposure (open orders and
  invoices against the limit) belongs to order and finance services.
- **Erasure** covers this service only; other services holding the customer's personal data would act on the event.

## Code map

```
catalog/      MasterType, FieldSpec, Requests, Lookups, TypeHandler/CodedHandler/DetailHandler, handlers/ (one per type,
              Rules, CustomerRefs, CustomerStatus), HandlerRegistry
change/       MasterDataService (life cycle, readiness, decision hooks, redaction), ChangeRecorder (business_audit + outbox)
functions/    CustomerFunctions (profile, readiness, promise, item, consent, privacy due), Promise, ValidationService, ExternalIdService
remote/       OwnerServices (client-credentials calls to reference-data-, enterprise- and item-service, fail closed)
tenant/       TenantContext (scope + role rules), TenantSyncListener, TemplateProvisioner, TemplateReconciler, TenantRegistry
outbox/       OutboxRelay (domain event + audit envelope), AuditEnvelopes
api/          MasterDataController (generic), FunctionsController, PlatformController (catalog, me, approvals, tenants)
ui/           CustomerUiController + templates/ui/* (list / detail / form, customer profile, order desk, approvals, tenants, guide)
db/migration  V1 schema (= database/scm_customer_db.sql), V2 template customer groups · db/seed-dev: ACME and GLOBEX demo customers
```
