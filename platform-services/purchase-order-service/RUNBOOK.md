# purchase-order-service - runbook

**Local stack**
- MySQL on 3306 and Keycloak on 8080 (standalone).
- Kafka in Docker (`localhost:9094`).
- platform-management-service on 7101 and audit-service on 7102 (tenant events and the audit trail).
- reference-data-service on 7103: currencies, payment terms, incoterms, countries.
- enterprise-service on 7104: buying organizations, legal entities, facilities (delivery destinations).
- item-service on 7105: items.
- supplier-service on 7106: suppliers, sites, sourcing (SKU, purchase unit, minimum, multiple), contract prices,
  payment terms and whether the supplier may be ordered from today.

## 1. One-time: add the purchase-order clients and people to Keycloak

New clients:
- `scm-purchase-order-service`: the audience of this API, and this service's own identity when it calls reference-data-,
  enterprise-, item- and supplier-service (client credentials; audiences `scm-reference-service`,
  `scm-enterprise-service`, `scm-item-service`, `scm-supplier-service`; role platform-support).
- `scm-purchase-order-web`: the UI login, for ports 7112 and 17112.
- 16 test clients `scm-test-po-*`, one per role used by the API tests.

New people (tenant ACME, password `SCM_DEMO_USER_PASSWORD`): `acme.buyer`, `acme.buyer2` (procurement-buyer),
`acme.procurement`, `acme.procurement2` (procurement-manager), `acme.finance` (finance-analyst). Receiving and quality
use the existing `acme.associate` and `acme.quality`.

The secrets were generated into `infrastructure/.env`.

```bash
python3 infrastructure/keycloak/render-realm.py
```

To import:
1. Open the Keycloak admin console, realm **rollingstone-scm**.
2. Go to **Realm settings** → **Action** → **Partial import**.
3. Browse to `infrastructure/keycloak/generated/rollingstone-scm-purchase-order-additions.json`.
4. Set *If a resource exists* to **Skip**, then click **Import**.

Expect 18 clients and 22 users (17 service accounts, 5 people) to be added.

## 2. Start

```bash
tools/scm-services.sh start purchase-order
```

or by hand:

```bash
cd platform-services/purchase-order-service
mvn -q -DskipTests package
java -jar target/purchase-order-service-1.0.0-SNAPSHOT.jar
```

Start it from its folder, because it reads `../../infrastructure/.env`. The first start creates `scm_purchase_order_db` and logs:
- Flyway: 3 migrations (schema, template order types, append-only triggers on history, revisions and receipts) and the
  dev seed (order types for ACME and GLOBEX, demo orders `PO-DEMO-0001` and `PO-DEMO-0002` for ACME).
- For every ACTIVE tenant found on `scm.platform.events.v1`: the tenant becomes ACTIVE here and the template is applied.
- `Started PurchaseOrderApplication`.

**Check**
- <http://localhost:7112/actuator/health> returns `UP`.
- `GET /api/v1/purchase-orders/PO-DEMO-0002/revisions/1` shows `"sha256Verified": true`.

## 3. Use it

Open <http://localhost:7112> and sign in.

- **Overview**: orders by status, value waiting for approval and open, what waits for my approval, overdue deliveries,
  open discrepancies, holds and cancellation requests; then the setup type and the latest changes.
- **Orders**: the list (filters), a new-order form, one order with every action its state and your roles allow
  (submit, approve / reject, issue, acknowledge, change, receive, ask for a cancellation, hold, cancel, close), its
  revisions, receipts and history; *Awaiting my approval*.
- **Follow-up**: expected receipts by facility and date, cancellation requests (approve / reject), receipt
  discrepancies (investigate, resolve, waive).
- **Setup**: purchase order types (governed, *Approvals*).
- **Intern guide**: five exercises (create, approve with four eyes, issue and acknowledge, receive, change and cancel).

## 4. API tests

```bash
cd tools/api-testing && ./run-purchase-order-service.sh
```

**Coverage** (134 requests, `postman/purchase-order-service`):
- tokens for 16 test clients and the audit reader;
- tenant scope and roles: no token, `me` and capabilities, wrong roles refused, the template without orders, platform
  users read-only, other tenants, INITECH not provisioned, `Idempotency-Key` required, bean validation;
- the seeded orders (read only): revision hash, expected receipts, contract price, order types, dashboard;
- a draft: unknown supplier, foreign site, foreign SKU, wrong unit, delivery before order, unknown currency, duplicate
  line; contract price and supplier payment term defaulted; replay, key reuse, number taken; ETag-guarded edit with tax;
- one-stage approval: four eyes, wrong roles, *awaiting my approval*, rejection with comment, re-submission (new
  revision), issue with hash, acknowledgment (replay, too much), expected receipts on the confirmed date;
- receipts: role, unit, partial, replay, ref reuse, over-receipt refused, damage discrepancy, reversal (too large /
  ok), close refused, FINANCE hold blocks receipts, release, discrepancy resolution, close short;
- two-stage approval (same manager refused, buyer refused), change → re-approval → re-issue, line cancellation request
  (too much, wrong role) approved by a manager, cancel the rest;
- a SAMPLE order without approval, a supplier that may not be ordered from, minimum and multiple on submit;
- template type under four eyes propagated to GLOBEX; the audit trail (polls audit-service).

reference-data-, enterprise-, item-, supplier- and audit-service must be running. The report is
`tools/api-testing/reports/purchase-order-service.html`.

**Re-runnable**: each run uses its own order numbers (`PM-<run>-A..E`) and type (`PM<run>`); it leaves one CLOSED and
four CANCELLED orders and an ACTIVE template type. The demo orders are only read.

## 5. Troubleshooting

| Symptom | Cause / fix |
|---|---|
| `401 AUTHENTICATION_REQUIRED` with a valid token | the token lacks audience `scm-purchase-order-service`: import step 1, use an `scm-test-po-*` client |
| `503 *_SERVICE_UNAVAILABLE` | that owner service is down, or `scm-purchase-order-service` is not in Keycloak (step 1); the log says which. Locally you may set `SCM_REMOTE_VALIDATION_ENABLED=false` |
| `422 NO_ORDERS_IN_TEMPLATE` | you are signed in without a tenant; orders live in a tenant |
| `403 <PERMISSION>_ROLE_REQUIRED` | the role table in the README; `GET /api/v1/me` lists your capabilities |
| `403 FOUR_EYES_REQUIRED` | you bought, submitted or approved the earlier stage of this order (or asked for the cancellation); someone else decides |
| `403 HIGH_VALUE_APPROVER_REQUIRED` | the order is above its type's threshold: stage 2 needs a procurement manager |
| `422 SUPPLIER_CANNOT_ORDER` | supplier-service says the supplier is not qualified or has no contract in force today |
| `422 ORDER_ON_HOLD` | release every active hold first |
| `422 OVER_RECEIPT_NOT_ALLOWED` | more than ordered + tolerance on a type that refuses over-receipts |
| `422 ORDER_NOT_FULLY_RECEIVED` | more is open than the under-receipt tolerance; ask for a cancellation of the rest, then close |
| `428 IDEMPOTENCY_KEY_REQUIRED` / `422 IDEMPOTENCY_KEY_REUSED` | create and cancellation requests need a fresh key; a key is bound to its first body |
| `SIGNAL 45000 ... append-only` in the log | something tried to UPDATE or DELETE status history, a revision or a receipt |
| `403 TENANT_NOT_PROVISIONED` | the tenant is not ACTIVE on the platform yet (INITECH is PENDING) |
| Hibernate `Schema-validation` error at start | the DB differs from `V1`; this service owns only `scm_purchase_order_db` - never edit it by hand |
| Events not in the audit UI | outbox counts on the *Overview* page (platform users); `FAILED` rows carry `last_error` |
