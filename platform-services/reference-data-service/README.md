# reference-data-service

Port **7103** · database **scm_reference_db** · Kafka **scm.reference.events.v1** (owner), consumes
**scm.platform.events.v1**, publishes audit envelopes to **scm.audit.events.v1**.

The codes every other service stores and relies on: countries and subdivisions, tax classifications, languages,
currencies and exchange rates, payment terms, Incoterms 2020, units of measure, their dimensions and conversions,
business calendars, reason categories and codes, document types. Each tenant owns its **own copy** of a governed
**platform template**; every change follows a four-eyes life cycle and is published as an event.

## What it does

### One contract for 15 types (`catalog/`)

`RefType` lists the types; one `ReferenceHandler` per type knows its fields (`FieldSpec`), validation, parents,
dependents and which fields are locked while ACTIVE. `ReferenceService` and `ReferenceController` are generic, so every
type gets the same REST API and the UI renders every type from the same metadata (`GET /api/v1/catalog`).

| Call | Meaning |
|---|---|
| `GET /api/v1/{collection}?status=&q=&page=&size=` | list (coded types by code/name, exchange rates by currency) |
| `GET /api/v1/{collection}/{key}` | one record; `ETag` = its version |
| `POST /api/v1/{collection}` + `Idempotency-Key` | create → DRAFT (exchange rates: ACTIVE, immutable) |
| `PUT /api/v1/{collection}/{key}` + `If-Match` | change content (full body) |
| `POST /api/v1/{collection}/{key}/{approve\|reject\|deactivate\|reactivate\|archive}` + `If-Match` | life cycle, body `{"comment": ...}` |
| `GET /api/v1/{collection}/{key}/history` | business_audit, newest first |

### Governed life cycle

```
create ──► DRAFT ──approve (approver ≠ last editor)──► ACTIVE ──deactivate──► INACTIVE ──reactivate (approver)──► ACTIVE
             │  └─reject (comment required, stays DRAFT)        (409 IN_USE while ACTIVE dependents exist)
             └────────────archive (DRAFT or INACTIVE) ──► ARCHIVED (final, read-only)
```

- **Four eyes:** whoever made the last change cannot approve or reactivate it (`422 SECOND_PERSON_REQUIRED`).
- **Lost updates:** `If-Match` is required (`428`); a stale version gives `412 VERSION_MISMATCH`.
- **Locked fields:** fields others depend on (ISO codes, currency minor units, conversion factors, a unit's dimension)
  cannot change while ACTIVE (`422 FIELD_LOCKED_WHEN_ACTIVE`); codes never change (`CODE_IMMUTABLE`).
- **Exactly one record per retry:** `Idempotency-Key` on create; a retry returns the same record with `Idempotent-Replayed: true`.
- **Evidence:** every change writes a `business_audit` row and an `outbox_event` in the same transaction. The relay
  publishes the domain event to `scm.reference.events.v1` and an audit envelope (category BUSINESS; template
  propagation: CONFIGURATION) to `scm.audit.events.v1`.

### Tenants and the platform template (`tenant/`)

- Template rows belong to the pseudo-tenant `00000000-0000-0000-0000-000000000000` (seeded by Flyway `V2`).
- `TenantSyncListener` follows platform-management-service: `ACTIVE` registers the tenant and **applies the template in
  the same transaction**; `SUSPENDED` closes it to its users; `DECOMMISSIONED` → `OFFBOARDED`. Out-of-order events are
  ignored by aggregate version, duplicates by `inbox_event`.
- `TemplateProvisioner` copies with `INSERT … SELECT … WHERE NOT EXISTS`, re-pointing references by code. It is
  **additive and idempotent**: it never overwrites, re-activates or duplicates what a tenant changed, deactivated or
  archived. `TemplateReconciler` provisions ACTIVE tenants that have no data (safety net, every 5 minutes).
- A platform admin can re-apply the template on demand (`POST /api/v1/tenants/{id}/apply-template`), e.g. after the
  template gained a new record.

### Functions other services call (`functions/`)

| Call | What |
|---|---|
| `GET /api/v1/units-of-measure/convert?from=LB&to=KG&quantity=5` | shortest path over ACTIVE conversions, exact fractions, rounded once (HALF_UP) to the target unit's decimals |
| `GET /api/v1/exchange-rates/convert?from=EUR&to=GBP&amount=100[&at=][&rateType=]` | rate in force at `at`: direct, inverse, else triangulated via USD/EUR; HALF_EVEN to the currency's minor units |
| `GET /api/v1/business-calendars/{code}/working-days?from=&to=` | working days in a range (≤ 366 days) |
| `GET /api/v1/business-calendars/{code}/add-working-days?date=&days=` | N working days later (negative: earlier) |
| `PUT …/weekdays`, `POST …/exceptions`, `DELETE …/exceptions/{date}` | maintain the working week and holidays |
| `GET /api/v1/payment-terms/{code}/schedule?invoiceDate=&amount=&currency=&calendar=` | due date, discount date and amount; non-working days roll forward |
| `POST /api/v1/validate` | up to 500 `{type, code}` checked in one call (exists and ACTIVE) |
| `POST/GET/DELETE /api/v1/external-identifiers[/resolve]` | map records to ERP / carrier / customs ids |

## Roles

| Caller | Own tenant (tenant_id claim) | Platform template (no tenant) | Other tenants |
|---|---|---|---|
| `mdm-data-steward` | create, edit, deactivate, archive | same, on the template | platform stewards: read |
| `mdm-approver` | approve, reject, reactivate | same, on the template | platform approvers: read |
| `tenant-admin` | steward **and** approver (never on their own change) | - | - |
| `platform-admin` | - | steward and approver; apply template | read |
| `platform-support` | - | read | read |
| `tenant-viewer` | read | - | - |

Platform users read a tenant with the `X-Tenant-Id` header (the UI has a selector) and can **never** change a
customer's data (`403 TENANT_DATA_OWNED_BY_TENANT`). A suspended tenant is closed to its own users and read-only for staff.

## POC shortcuts (documented on purpose)

- Exchange rates in the template are static demo values (`DEMO-STATIC`), not market data; a real system loads them
  from a provider (ECB, Bloomberg) through an integration that calls `POST /api/v1/exchange-rates`.
- Holidays are generated for 2026-2027 only; a yearly job (or the stewards) adds the next year.
- Template propagation to existing tenants is on demand (`apply-template`); a production system would also offer a
  "pending template changes" review per tenant.
- Reads are not cached; other services are expected to cache and invalidate on `scm.reference.events.v1`.

## Code map

```
catalog/      RefType, FieldSpec, Requests, Lookups, ReferenceHandler/CodedHandler, handlers/ (one per type), HandlerRegistry
change/       ReferenceService (life cycle), ChangeRecorder (business_audit + outbox), BusinessAudit
functions/    UomConversionService, FxService, CalendarService, PaymentTermService, ValidationService, ExternalIdService
tenant/       TenantContext (scope + role rules), TenantSyncListener, TemplateProvisioner, TemplateReconciler, TenantRegistry
outbox/       OutboxRelay (domain event + audit envelope), AuditEnvelopes
idempotency/  IdempotencyService
api/          ReferenceController (generic), FunctionsController, PlatformController (catalog, me, approvals, tenants)
ui/           ReferenceUiController + templates/ui/* (metadata-driven list / detail / form, approvals, tools, tenants, guide)
db/migration  V1 schema (= database/scm_reference_db.sql), V2 platform template · db/seed-dev: ACME and GLOBEX registry rows
```
