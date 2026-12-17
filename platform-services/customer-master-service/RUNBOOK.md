# customer-master-service - runbook

**Local stack**
- MySQL on 3306 and Keycloak on 8080 (standalone).
- Kafka in Docker (`localhost:9094`).
- platform-management-service on 7101 and audit-service on 7102 (tenant events and the audit trail).
- reference-data-service on 7103: countries, subdivisions, currencies, payment terms, tax classifications and reason codes are checked there.
- enterprise-service on 7104: legal entities (the selling company of an account) are checked there.
- item-service on 7105: items and their packaging levels are checked there.

## 1. One-time: add the customer clients to Keycloak

New clients:
- `scm-customer-master-service`: the audience of this API, and also this service's own identity when it calls
  reference-data-, enterprise- and item-service. It uses client credentials; its token carries audiences
  `scm-reference-service`, `scm-enterprise-service` and `scm-item-service`; its role is platform-support.
- `scm-customer-master-web`: the UI login, for ports 7108 and 17108.
- 10 test clients `scm-test-customer-*`.

No new people or roles: `acme.steward`, `acme.approver`, `mdm.steward` and the others are used.
The secrets were generated into `infrastructure/.env`.

```bash
python3 infrastructure/keycloak/render-realm.py
```

To import:
1. Open the Keycloak admin console, realm **rollingstone-scm**.
2. Go to **Realm settings** → **Action** → **Partial import**.
3. Browse to `infrastructure/keycloak/generated/rollingstone-scm-customer-additions.json`.
4. Set *If a resource exists* to **Skip**, then click **Import**.

Expect 12 clients and 11 users (all service accounts) to be added.

## 2. Start

```bash
tools/scm-services.sh start customer
```

or by hand:

```bash
cd platform-services/customer-master-service
mvn -q -DskipTests package
java -jar target/customer-master-service-1.0.0-SNAPSHOT.jar
```

Start it from its folder, because it reads `../../infrastructure/.env`. The first start creates `scm_customer_db` and logs, in order:
- Flyway: `Successfully applied 3 migrations to schema scm_customer_db` (schema, template customer groups, demo customers for ACME and GLOBEX).
- For every ACTIVE tenant found on `scm.platform.events.v1`:
  - `Tenant … customer status null -> ACTIVE (TenantActivated)`;
  - `Customer template applied to tenant … : 6 rows added {customer_group=6}` (0 for ACME and GLOBEX, which the seed already gave them).
- `Started CustomerMasterApplication`.

**Check**
- <http://localhost:7108/actuator/health> returns `UP`.
- In the audit UI, source `customer-master-service`, category CONFIGURATION shows `CustomerTemplateApplied`.

## 3. Use it

Open <http://localhost:7108> and sign in. Every demo user's password is `SCM_DEMO_USER_PASSWORD` in `infrastructure/.env`.

- **Overview**: counts per type and customers per status (PENDING, ACTIVE, BLOCKED, CLOSED).
- **Customer data**: every type, grouped as customers, accounts & credit, service & delivery and privacy. A customer's
  record links to its **profile**: addresses, contacts, hierarchy, documents, consents, privacy requests, and every
  account with its ship-to, windows, service, tax, credit, holds, item codes and whether it can order now. The
  "+ add" links open a form with the customer or account filled in.
- **Order desk**: can this account order now (and why not), when would it be delivered, what does their item code
  mean, may we contact them for a purpose; ACTIVE accounts that cannot order; privacy requests due within 30 days.
- **Edit and approve**: `acme.steward` edits and `acme.approver` approves (*Approvals*), including credit reviews,
  holds and privacy requests.
- **Intern guide**: six exercises (onboarding, credit under four eyes, holds, delivery promise, tax exemptions and
  item codes, consent and privacy).

## 4. API tests

```bash
cd tools/api-testing && ./run-customer-master-service.sh
```

**Coverage** (181 requests):
- tokens, including the service's own token for the three owner services;
- tenant scope and roles;
- the read models on the seeded customers (profile, order readiness, delivery promise, item code, consent, privacy
  requests due, validate);
- a new business customer through its whole life cycle: readiness, addresses validated by approval, a contact with
  redacted history, an account checked against enterprise- and reference-data-service, ship-to and bill-to, a credit
  review that sets the limit, service level, delivery window and the promise it gives, shipping, an exemption
  certificate and the tax profile that relies on it, an item code checked against item-service's packaging, return
  policy, channel identity, buying group and loop, a FRAUD hold that blocks the customer and its release, locked fields;
- a person: consents (latest decision counts) and an erasure request that erases contact, address and name;
- template propagation, polling audit-service for the events.

reference-data-service (7103), enterprise-service (7104) and item-service (7105) must be running. The report is
`tools/api-testing/reports/customer-master-service.html`.

**Re-runnable**: each run uses its own codes and leaves behind customer `C-<run>` with account `PM-<run>`, person
`P-<run>` (erased) and a template customer group `TPL-<run>` (copied to GLOBEX). The seeded customers are only read.

## 5. Troubleshooting

| Symptom | Cause / fix |
|---|---|
| `401 AUTHENTICATION_REQUIRED` with a valid token | token lacks audience `scm-customer-master-service`: import step 1, use an `scm-test-customer-*` client |
| `503 REFERENCE_SERVICE_UNAVAILABLE` / `ENTERPRISE_SERVICE_UNAVAILABLE` / `ITEM_SERVICE_UNAVAILABLE` | that service is down, or `scm-customer-master-service` is not in Keycloak (step 1); the log says which. Locally you may set `SCM_REMOTE_VALIDATION_ENABLED=false` |
| `422 INVALID_REFERENCE` | the country, subdivision, currency, payment term, tax class, reason code, legal entity or item does not exist or is not ACTIVE for the tenant in its owner service |
| `422 CUSTOMER_NOT_READY` | the customer needs an address before it is approved |
| Order readiness `CREDIT_NOT_APPROVED` | approve a credit review for the account (the limit is never typed in) |
| Order readiness `NO_SHIP_TO` | link an ACTIVE address as default SHIP_TO to the account, and approve both |
| `422 EXEMPTION_DOCUMENT_REQUIRED` / `EXEMPTION_OUTLASTS_CERTIFICATE` | upload and approve a TAX_EXEMPTION_CERTIFICATE, give its id, end the profile before the certificate expires |
| `422 UOM_NOT_FOR_ITEM` | the unit must be the item's base unit or one of its ACTIVE packaging levels in item-service |
| `409 IN_USE` on deactivate | ACTIVE records depend on it (accounts of a customer, account addresses, a certificate used by a tax profile) |
| `403 TENANT_NOT_PROVISIONED` | the tenant is not ACTIVE on the platform yet (INITECH is PENDING) |
| Hibernate `Schema-validation` error at start | the DB differs from `V1`; this service owns only `scm_customer_db` - never edit it by hand |
| Events not in the audit UI | outbox counts on the *Overview* page (platform users); `FAILED` rows carry `last_error` |
