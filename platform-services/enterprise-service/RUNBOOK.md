# enterprise-service - runbook

**Local stack**
- MySQL on 3306 and Keycloak on 8080 (standalone).
- Kafka in Docker (`localhost:9094`).
- platform-management-service on 7101 and audit-service on 7102 (tenant events and the audit trail).
- reference-data-service on 7103: currencies, countries and states are checked there.

## 1. One-time: add the enterprise clients to Keycloak

New clients:
- `scm-enterprise-service`: the audience of this API, and also this service's own identity when it calls reference-data-service. It uses client credentials, its token carries audience `scm-reference-service`, and its role is platform-support.
- `scm-enterprise-web`: the UI login, for ports 7104 and 17104.
- 10 test clients `scm-test-ent-*`.

No new users or roles: `acme.steward`, `acme.approver`, `mdm.steward` and the others from reference data are used.
The secrets were generated into `infrastructure/.env`.

```bash
python3 infrastructure/keycloak/render-realm.py
```

To import:
1. Open the Keycloak admin console, realm **rollingstone-scm**.
2. Go to **Realm settings** → **Action** → **Partial import**.
3. Browse to `infrastructure/keycloak/generated/rollingstone-scm-enterprise-additions.json`.
4. Set *If a resource exists* to **Skip**, then click **Import**.

Expect 12 clients and 11 users (all service accounts) to be added.

## 2. Start

```bash
cd platform-services/enterprise-service
mvn -q -DskipTests package
java -jar target/enterprise-service-1.0.0-SNAPSHOT.jar
```

Start it from this folder, because it reads `../../infrastructure/.env`. The first start creates `scm_enterprise_db` and logs, in order:
- Flyway: `Successfully applied 3 migrations to schema scm_enterprise_db` (schema, template vocabularies, demo data for ACME and GLOBEX).
- For every ACTIVE tenant found on `scm.platform.events.v1`:
  - `Tenant … enterprise status null -> ACTIVE (TenantActivated)`;
  - `Enterprise template applied to tenant … : 29 rows added`.
- `Started EnterpriseApplication`.

**Check**
- <http://localhost:7104/actuator/health> returns `UP`.
- In the audit UI, source `enterprise-service`, category CONFIGURATION shows `EnterpriseTemplateApplied`.

## 3. Use it

Open <http://localhost:7104> and sign in. Every demo user's password is `SCM_DEMO_USER_PASSWORD` in `infrastructure/.env`.

- **Structure**: the ACME tree. Click a facility for its profile: hours, capabilities, flows, and whether it is open now.
- **Find facilities**: capability search by region, and "is it open at …".
- **Edit and approve**: `acme.steward` edits and `acme.approver` approves (*Approvals*). The "+ add" links on a facility profile open a form with the facility already filled in.
- **Intern guide**: six exercises (cycles, overlapping hours, codes checked with reference data, …).

## 4. API tests

```bash
cd tools/api-testing && ./run-enterprise-service.sh
```

**Coverage** (103 requests):
- tokens, including the service's own token for reference-data-service;
- tenant scope and roles;
- the read models;
- a new site through its whole life cycle (hierarchy and cycle rules, opening hours, capabilities, addresses checked with reference data, flows, in use);
- template propagation;
- polling audit-service for the events.

reference-data-service must be running on 7103. The report is `tools/api-testing/reports/enterprise-service.html`.

**Re-runnable**: each run uses its own codes. It leaves behind:
- an INACTIVE facility `F-<run>` and its region `R-<run>`;
- a DRAFT enterprise `E-<run>`;
- a template capability `CAP-<run>`.

## 5. Troubleshooting

| Symptom | Cause / fix |
|---|---|
| `401 AUTHENTICATION_REQUIRED` with a valid token | token lacks audience `scm-enterprise-service`: import step 1, use an `scm-test-ent-*` client |
| `503 REFERENCE_SERVICE_UNAVAILABLE` | reference-data-service is down, or `scm-enterprise-service` is not in Keycloak (step 1); the log says which. Locally you may set `SCM_REFERENCE_VALIDATION_ENABLED=false` |
| `422 INVALID_REFERENCE` | the currency, country or state does not exist or is not ACTIVE in the tenant's reference data |
| `422 PARENT_NOT_ACTIVE` on approve | approve what it refers to first (region before facility, facility before its hours) |
| `422 HIERARCHY_CYCLE` / `SUPPLY_CYCLE` | the change would make a record its own ancestor / supplier |
| `409 HOURS_OVERLAP` | another DRAFT or ACTIVE window of the site covers part of that time (night shifts count into the next day) |
| `409 IN_USE` on deactivate | ACTIVE records depend on it (a facility's flows, network memberships, responsibilities) |
| `403 TENANT_NOT_PROVISIONED` | the tenant is not ACTIVE on the platform yet (INITECH is PENDING) |
| Hibernate `Schema-validation` error at start | the DB differs from `V1`; this service owns only `scm_enterprise_db` - never edit it by hand |
| Events not in the audit UI | outbox counts on the *Overview* page (platform users); `FAILED` rows carry `last_error` |
