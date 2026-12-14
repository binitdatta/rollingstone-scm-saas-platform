# reference-data-service - runbook

Local stack: MySQL on 3306 and Keycloak on 8080 (standalone), Kafka in Docker (`localhost:9094`),
platform-management-service on 7101 and audit-service on 7102 (for tenant events and the audit trail).

## 1. One-time: add the reference clients and users to Keycloak

New: resource client `scm-reference-service`, UI client `scm-reference-web`, 10 test clients `scm-test-ref-*`, groups
`mdm-data-stewards` and `mdm-approvers`, users `mdm.steward`, `mdm.approver`, `acme.steward`, `acme.approver`.
The realm roles `mdm-data-steward` and `mdm-approver` already exist. Secrets were generated into `infrastructure/.env`.

```bash
python3 infrastructure/keycloak/render-realm.py
```

Keycloak admin console → realm **rollingstone-scm** → **Realm settings** → **Action** → **Partial import** → Browse
`infrastructure/keycloak/generated/rollingstone-scm-reference-additions.json` → *If a resource exists*: **Skip** →
**Import**. Expect: 12 clients, 14 users (4 people + 10 service accounts), 2 groups added.

## 2. Start

```bash
cd platform-services/reference-data-service
mvn -q -DskipTests package
java -jar target/reference-data-service-1.0.0-SNAPSHOT.jar
```

Start it from this folder (it reads `../../infrastructure/.env`). The first start creates `scm_reference_db` and logs:

- Flyway: `Successfully applied 3 migrations to schema scm_reference_db` (schema, platform template, dev tenants)
- `reference-tenant-sync: partitions assigned`, then `Tenant … reference status null -> ACTIVE (TenantActivated)` and
  `Reference template applied to tenant … : 697 rows added` for every ACTIVE tenant found on `scm.platform.events.v1`
- about 10 s after start: `Reference template applied to tenant ACME (reconciler …)` and the same for GLOBEX
- `Started ReferenceDataApplication`

Check: <http://localhost:7103/actuator/health> → `UP`; in the audit UI, source `reference-data-service`, category
CONFIGURATION shows one `ReferenceTemplateApplied` per tenant.

## 3. Use it

<http://localhost:7103> → Sign in. Password of every demo user: `SCM_DEMO_USER_PASSWORD` in `infrastructure/.env`.

- `acme.steward` creates and edits ACME data; `acme.approver` approves it (*Approvals*).
- `mdm.steward` / `mdm.approver` maintain the platform template and read every tenant (selector on each page).
- `platform.admin`: *Tenants* → *Apply template* pushes newly approved template records to a tenant.
- *Converters & calculators* runs every function on the selected tenant's data. *Intern guide* has six exercises.

## 4. API tests

```bash
cd tools/api-testing && ./run-reference-data-service.sh
```

90 requests: tokens, tenant scope and roles, the full life cycle, functions, template propagation, and polling
audit-service for the events. Report: `tools/api-testing/reports/reference-data-service.html`. Re-runnable: each run
uses its own codes (`PM_DOC_<run>`) and adds a few demo document types and one EUR/JPY rate.

## 5. Troubleshooting

| Symptom | Cause / fix |
|---|---|
| `401 AUTHENTICATION_REQUIRED` with a valid token | token lacks audience `scm-reference-service`: import step 1, use an `scm-test-ref-*` client |
| `403 TENANT_NOT_PROVISIONED` | the tenant is not ACTIVE on the platform yet (e.g. INITECH is PENDING) or provisioning failed: see log, the reconciler retries every 5 min |
| `403 TENANT_DATA_OWNED_BY_TENANT` | platform users only read customer data; sign in as the tenant's steward |
| `422 SECOND_PERSON_REQUIRED` | you made the last change; another approver must approve |
| `409 IN_USE` on deactivate | ACTIVE records depend on it (states of a country, rates of a currency, units of a dimension) |
| `412 VERSION_MISMATCH` | someone saved first: reload, re-apply your change |
| Hibernate `Schema-validation` error at start | the DB differs from `V1`; this service owns only `scm_reference_db` - never edit it by hand |
| Events not in the audit UI | outbox counts on the *Overview* page (platform users); `FAILED` rows carry `last_error` |
