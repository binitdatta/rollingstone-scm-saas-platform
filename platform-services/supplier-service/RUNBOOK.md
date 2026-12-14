# supplier-service - runbook

**Local stack**
- MySQL on 3306 and Keycloak on 8080 (standalone).
- Kafka in Docker (`localhost:9094`).
- platform-management-service on 7101 and audit-service on 7102 (tenant events and the audit trail).
- reference-data-service on 7103: countries, subdivisions, currencies, payment terms, incoterms and units are checked there.
- enterprise-service on 7104: legal entities (buyers) and facilities (lane destinations) are checked there.
- item-service on 7105: items and their packaging levels are checked there.

## 1. One-time: add the supplier clients to Keycloak

New clients:
- `scm-supplier-service`: the audience of this API, and also this service's own identity when it calls
  reference-data-, enterprise- and item-service. It uses client credentials; its token carries audiences
  `scm-reference-service`, `scm-enterprise-service` and `scm-item-service`; its role is platform-support.
- `scm-supplier-web`: the UI login, for ports 7106 and 17106.
- 10 test clients `scm-test-supplier-*`.

No new users or roles: `acme.steward`, `acme.approver`, `mdm.steward` and the others are used.
The secrets were generated into `infrastructure/.env`.

```bash
python3 infrastructure/keycloak/render-realm.py
```

To import:
1. Open the Keycloak admin console, realm **rollingstone-scm**.
2. Go to **Realm settings** → **Action** → **Partial import**.
3. Browse to `infrastructure/keycloak/generated/rollingstone-scm-supplier-additions.json`.
4. Set *If a resource exists* to **Skip**, then click **Import**.

Expect 12 clients and 11 users (all service accounts) to be added.

## 2. Start

```bash
cd platform-services/supplier-service
mvn -q -DskipTests package
java -jar target/supplier-service-1.0.0-SNAPSHOT.jar
```

Start it from this folder, because it reads `../../infrastructure/.env`. The first start creates `scm_supplier_db` and logs, in order:
- Flyway: `Successfully applied 3 migrations to schema scm_supplier_db` (schema, template categories, demo suppliers for ACME and GLOBEX).
- For every ACTIVE tenant found on `scm.platform.events.v1`:
  - `Tenant … supplier status null -> ACTIVE (TenantActivated)`;
  - `Supplier template applied to tenant … : 6 rows added {supplier_category=6}` (0 for ACME and GLOBEX, which the seed already gave them).
- `Started SupplierApplication`.

**Check**
- <http://localhost:7106/actuator/health> returns `UP`.
- In the audit UI, source `supplier-service`, category CONFIGURATION shows `SupplierTemplateApplied`.

## 3. Use it

Open <http://localhost:7106> and sign in. Every demo user's password is `SCM_DEMO_USER_PASSWORD` in `infrastructure/.env`.

- **Overview**: counts per type and suppliers per qualification status.
- **Supplier data**: every type, grouped as suppliers, compliance & risk, commercial and sourcing. A supplier's record
  links to its **profile**: readiness (may we order? may we pay?), compliance, contracts, bank details and every sourced
  item with its sites, lanes, capacity and prices. The "+ add" links open a form with the supplier filled in.
- **Sourcing**: who can deliver a quantity of an item to a facility, and how fast and at what price; the price of a
  quantity; certifications expiring within 90 days.
- **Edit and approve**: `acme.steward` edits and `acme.approver` approves (*Approvals*), including qualifications and bank details.
- **Intern guide**: six exercises (onboarding, qualification, money, sources checked against the item master, the sourcing question, a CRITICAL finding).

## 4. API tests

```bash
cd tools/api-testing && ./run-supplier-service.sh
```

**Coverage** (156 requests):
- tokens, including the service's own token for the three owner services;
- tenant scope and roles;
- the read models (profile, sourcing options with rounding, breaks, lead times and capacity, price, expiring certifications, validate);
- a new supplier through its whole life cycle: readiness, vault references, addresses and contacts with redacted history,
  qualification with certification and risk, contract, payment term, bank details (verified, a second account rejected),
  EDI profile, a sourced item checked against item-service's packaging, item site, lane, capacity, price breaks, the
  supplier as a sourcing option, locked fields, a CRITICAL assessment that suspends it;
- four eyes and archive, template propagation, polling audit-service for the events.

reference-data-service (7103), enterprise-service (7104) and item-service (7105) must be running. The report is
`tools/api-testing/reports/supplier-service.html`.

**Re-runnable**: each run uses its own codes. It leaves behind a SUSPENDED supplier `SUP-<run>` with its site, contract
`K-<run>`, sourced item `S-<run>`, lane, capacity and prices; an ARCHIVED category `C-<run>`; and a template supplier
category `TPL-<run>` (copied to GLOBEX).

## 5. Troubleshooting

| Symptom | Cause / fix |
|---|---|
| `401 AUTHENTICATION_REQUIRED` with a valid token | token lacks audience `scm-supplier-service`: import step 1, use an `scm-test-supplier-*` client |
| `503 REFERENCE_SERVICE_UNAVAILABLE` / `ENTERPRISE_SERVICE_UNAVAILABLE` / `ITEM_SERVICE_UNAVAILABLE` | that service is down, or `scm-supplier-service` is not in Keycloak (step 1); the log says which. Locally you may set `SCM_REMOTE_VALIDATION_ENABLED=false` |
| `422 INVALID_REFERENCE` | the country, currency, payment term, incoterm, unit, legal entity, facility or item does not exist or is not ACTIVE for the tenant in its owner service |
| `422 SUPPLIER_NOT_READY` | the supplier needs a REGISTERED address and a contact |
| `422 SUPPLIER_NOT_QUALIFIED` | approve a qualification request first (it needs a valid certification and no CRITICAL risk) |
| `422 PURCHASE_UNIT_MISMATCH` | the base units per purchase unit differ from the item's packaging level in item-service |
| `409 BANK_DETAILS_ACTIVE_EXISTS` | deactivate the current account in that currency before verifying a new one |
| `422 PRICE_OUTSIDE_CONTRACT` | the price window must lie inside the contract's dates; under a contract with an end date give `validTo` |
| `409 IN_USE` on deactivate | ACTIVE records depend on it (contracts, sourced items, item sites, lanes, prices) |
| `403 TENANT_NOT_PROVISIONED` | the tenant is not ACTIVE on the platform yet (INITECH is PENDING) |
| Hibernate `Schema-validation` error at start | the DB differs from `V1`; this service owns only `scm_supplier_db` - never edit it by hand |
| Events not in the audit UI | outbox counts on the *Overview* page (platform users); `FAILED` rows carry `last_error` |
