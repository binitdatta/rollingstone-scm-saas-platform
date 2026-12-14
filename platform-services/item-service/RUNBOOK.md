# item-service - runbook

**Local stack**
- MySQL on 3306 and Keycloak on 8080 (standalone).
- Kafka in Docker (`localhost:9094`).
- platform-management-service on 7101 and audit-service on 7102 (tenant events and the audit trail).
- reference-data-service on 7103: units of measure, countries and document types are checked there.
- enterprise-service on 7104: facilities and stock owners (legal entities) are checked there.

## 1. One-time: add the item clients to Keycloak

New clients:
- `scm-item-service`: the audience of this API, and also this service's own identity when it calls reference-data-service
  and enterprise-service. It uses client credentials, its token carries audiences `scm-reference-service` and
  `scm-enterprise-service`, and its role is platform-support.
- `scm-item-web`: the UI login, for ports 7105 and 17105.
- 10 test clients `scm-test-item-*`.

No new users or roles: `acme.steward`, `acme.approver`, `mdm.steward` and the others from reference data are used.
The secrets were generated into `infrastructure/.env`.

```bash
python3 infrastructure/keycloak/render-realm.py
```

To import:
1. Open the Keycloak admin console, realm **rollingstone-scm**.
2. Go to **Realm settings** → **Action** → **Partial import**.
3. Browse to `infrastructure/keycloak/generated/rollingstone-scm-item-additions.json`.
4. Set *If a resource exists* to **Skip**, then click **Import**.

Expect 12 clients and 11 users (all service accounts) to be added.

## 2. Start

```bash
cd platform-services/item-service
mvn -q -DskipTests package
java -jar target/item-service-1.0.0-SNAPSHOT.jar
```

Start it from this folder, because it reads `../../infrastructure/.env`. The first start creates `scm_item_db` and logs, in order:
- Flyway: `Successfully applied 3 migrations to schema scm_item_db` (schema, template profiles, demo catalog for ACME and GLOBEX).
- For every ACTIVE tenant found on `scm.platform.events.v1`:
  - `Tenant … item status null -> ACTIVE (TenantActivated)`;
  - `Item template applied to tenant … : 14 rows added {handling_profile=5, temperature_profile=4, hazmat_profile=5}`.
- `Started ItemApplication`.

**Check**
- <http://localhost:7105/actuator/health> returns `UP`.
- In the audit UI, source `item-service`, category CONFIGURATION shows `ItemTemplateApplied`.

## 3. Use it

Open <http://localhost:7105> and sign in. Every demo user's password is `SCM_DEMO_USER_PASSWORD` in `infrastructure/.env`.

- **Items**: click an item for its profile: packaging ladder with barcodes, readiness, substitutes, kit, facility settings,
  documents, tariff codes and assortments.
- **Hierarchy**: departments down to the categories that hold products.
- **Scan & convert**: scan a barcode, convert quantities between package levels, explode a kit, look up a tariff code or
  an assortment on a given day. Also lists documents that expire within 90 days.
- **Edit and approve**: `acme.steward` edits and `acme.approver` approves (*Approvals*). The "+ add" links on an item
  profile open a form with the item already filled in.
- **Intern guide**: six exercises (readiness, the packaging ladder, barcodes, kits and substitutes, codes owned by two other services, dates and dangerous goods).

## 4. API tests

```bash
cd tools/api-testing && ./run-item-service.sh
```

**Coverage** (151 requests):
- tokens, including the service's own token for reference-data-service and enterprise-service;
- tenant scope and roles;
- the read models (profile, scan, convert, kit, substitutes, tariff, assortment, hierarchy, expiring documents, validate);
- a new SKU through its whole life cycle (hierarchy depth, readiness, packaging ladder, GS1 barcodes, codes checked with
  reference data and enterprise data, periods, kits, in use);
- template propagation;
- polling audit-service for the events.

reference-data-service (7103) and enterprise-service (7104) must be running. The report is `tools/api-testing/reports/item-service.html`.

**Re-runnable**: each run uses its own codes. It leaves behind:
- an INACTIVE item `I-<run>` with its packaging, an in-store barcode starting with `2`, and its details;
- its class `C-<run>` and product `P-<run>`, an assortment `A-<run>`, an ARCHIVED brand `B-<run>`;
- a template handling profile `HP-<run>` (copied to GLOBEX).

## 5. Troubleshooting

| Symptom | Cause / fix |
|---|---|
| `401 AUTHENTICATION_REQUIRED` with a valid token | token lacks audience `scm-item-service`: import step 1, use an `scm-test-item-*` client |
| `503 REFERENCE_SERVICE_UNAVAILABLE` / `ENTERPRISE_SERVICE_UNAVAILABLE` | that service is down, or `scm-item-service` is not in Keycloak (step 1); the log says which. Locally you may set `SCM_REMOTE_VALIDATION_ENABLED=false` |
| `422 INVALID_REFERENCE` | the unit, country, document type, facility or legal entity does not exist or is not ACTIVE for the tenant in its owner service |
| `422 PARENT_NOT_ACTIVE` on approve | approve what it refers to first (category before product, product before item, item before its packaging) |
| `422 ITEM_NOT_READY` on approve | the item needs an EACH packaging level, and a dangerous good also a safety data sheet (SDS) that has not expired |
| `422 PACKAGING_LADDER` | a bigger level must hold a whole number of each smaller level of the item |
| `422 INVALID_BARCODE` | wrong length for the symbology, or the GS1 check digit is wrong |
| `409 BARCODE_IN_USE` | another item or package of the tenant already carries that barcode |
| `409 IN_USE` on deactivate | ACTIVE records depend on it (kits, substitutions, assortment listings) |
| `403 TENANT_NOT_PROVISIONED` | the tenant is not ACTIVE on the platform yet (INITECH is PENDING) |
| Hibernate `Schema-validation` error at start | the DB differs from `V1`; this service owns only `scm_item_db` - never edit it by hand |
| Events not in the audit UI | outbox counts on the *Overview* page (platform users); `FAILED` rows carry `last_error` |
