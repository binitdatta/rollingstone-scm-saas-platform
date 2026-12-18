# inventory-service - runbook

**Local stack**
- MySQL on 3306 and Keycloak on 8080 (standalone).
- Kafka in Docker (`localhost:9094`).
- platform-management-service on 7101 and audit-service on 7102 (tenant events and the audit trail).
- reference-data-service on 7103: the origin country of a lot is checked there.
- enterprise-service on 7104: facilities (DC-CHI, DC-NJ, DC-MAN) and the legal entities behind owners.
- item-service on 7105: base unit, lot and serial control, rotation (FEFO / FIFO) and shelf life.
- warehouse-config-service on 7107: every location, whether it is usable and reservable, and its mixing rules.

## 1. One-time: add the inventory clients and people to Keycloak

New clients:
- `scm-inventory-service`: the audience of this API, and also this service's own identity when it calls
  reference-data-, enterprise-, item- and warehouse-config-service. It uses client credentials; its token carries
  audiences `scm-reference-service`, `scm-enterprise-service`, `scm-item-service` and `scm-warehouse-config-service`;
  its role is platform-support.
- `scm-inventory-web`: the UI login, for ports 7111 and 17111.
- 16 test clients `scm-test-inventory-*`, one per role used by the API tests.

New people (tenant ACME, password `SCM_DEMO_USER_PASSWORD`): `acme.associate` (warehouse-associate), `acme.supervisor`
(warehouse-supervisor), `acme.manager` (warehouse-manager), `acme.quality` (quality-inspector), `acme.orders`
(order-manager), `acme.controller` (inventory-controller).

The secrets were generated into `infrastructure/.env`.

```bash
python3 infrastructure/keycloak/render-realm.py
```

To import:
1. Open the Keycloak admin console, realm **rollingstone-scm**.
2. Go to **Realm settings** → **Action** → **Partial import**.
3. Browse to `infrastructure/keycloak/generated/rollingstone-scm-inventory-additions.json`.
4. Set *If a resource exists* to **Skip**, then click **Import**.

Expect 18 clients and 23 users (17 service accounts, 6 people) to be added.

## 2. Start

```bash
tools/scm-services.sh start inventory
```

or by hand:

```bash
cd platform-services/inventory-service
mvn -q -DskipTests package
java -jar target/inventory-service-1.0.0-SNAPSHOT.jar
```

Start it from its folder, because it reads `../../infrastructure/.env`. The first start creates `scm_inventory_db` and logs:
- Flyway: 3 migrations (schema, template stock statuses, append-only ledger triggers) and the dev seed (ACME and GLOBEX
  owners, lots, pallets, opening stock).
- For every ACTIVE tenant found on `scm.platform.events.v1`: the tenant becomes ACTIVE here and the template is applied
  (0 rows for ACME and GLOBEX, which the seed already gave them).
- `Started InventoryApplication`.

**Check**
- <http://localhost:7111/actuator/health> returns `UP`.
- `GET /api/v1/transactions/TX-OPENING-ACME` shows 8 lines.

## 3. Use it

Open <http://localhost:7111> and sign in.

- **Overview**: on hand, allocated and held, and the open work: movements, allocations, holds, adjustments waiting for
  approval, counts and recalls. Then the setup types and the latest changes.
- **Stock**: balances (filters, receive form), a balance with its ledger and forms (move, adjust, hold, re-grade),
  availability (ATP) by status, what is at a location, ledger transactions (reverse).
- **Operations**: movements, allocations (issue, release), holds, adjustments (approve, reject), counts (observe, close,
  decide variances), recalls (lift, close), snapshots and reconciliation.
- **Setup**: owners and stock statuses (governed, *Approvals*), lots (with their trace) and handling units (with what is
  on them, and a form to move them).
- **Intern guide**: six exercises (receive, move, reserve and ship, block and re-grade, count and correct, recall,
  reverse and reconcile).

## 4. API tests

```bash
cd tools/api-testing && ./run-inventory-service.sh
```

**Coverage** (198 requests, `postman/inventory-service`):
- tokens for 16 inventory test clients and the audit reader;
- tenant scope and roles: no token, `me` and capabilities, every permission refused to the wrong role, the template
  without stock, platform users read-only, other tenants, INITECH not provisioned, `Idempotency-Key` required and
  well-formed, bean validation;
- the seeded stock (read only): the opening transactions, where is it, a serial, ATP by status, lot trace, a pallet's
  contents, the dashboard;
- setup: a stock status under four eyes (locked fields, AVAILABLE protected, IN_USE once stock is in it), owner rules,
  lots and pallets;
- a run in DC-NJ: receipts (replay, key reuse, lot, shelf-life, unit, owner, status, location, mixing, serial and pallet
  rules); movements with partial confirmation, cancel, and a whole pallet (refused while stock on it is held); FEFO
  allocation across two lots with replay and key conflict, partial allocation, issue and release; holds with four
  eyes and re-grading; adjustments with four eyes and rejection; reversal; snapshot; reconciliation; a recall closed
  with SCRAP; a blind count that brings DC-NJ back to zero (accept every variance, approve every adjustment);
- template propagation to GLOBEX; the audit trail (polls audit-service).

reference-data-, enterprise-, item-, warehouse-config- and audit-service must be running. The report is
`tools/api-testing/reports/inventory-service.html`.

**Re-runnable**: each run uses its own codes (lots, pallets and totes, so its balances are its own), works in DC-NJ
(empty in the seed) and leaves it empty again. Before its closing count it releases open DC-NJ allocations and holds and
rejects pending DC-NJ adjustments that an interrupted run (or your own clicking in DC-NJ) left behind, then counts both
shelves to zero. The DC-CHI demo stock is only read.

**Changing the tests**: the collection is generated. Edit
`tools/api-testing/builders/build-inventory-service-collection.py`, then run it (no arguments) to rewrite
`postman/inventory-service/`. When requests fail, list them with their responses:

```bash
cd tools/api-testing
./run-inventory-service.sh --reporters cli,json --reporter-json-export reports/inventory-service.json
python3 failed-requests.py reports/inventory-service.json
```

**UI check**: `python3 tools/ui-testing/crawl-inventory-ui.py` signs in through Keycloak as `acme.controller` and opens
every page (`--user`, `--base` and `--pages` to change that). `--forms` also posts the receive, move and adjust forms,
which changes stock in DC-NJ.

## 5. Troubleshooting

| Symptom | Cause / fix |
|---|---|
| `401 AUTHENTICATION_REQUIRED` with a valid token | the token lacks audience `scm-inventory-service`: import step 1, use an `scm-test-inventory-*` client |
| `503 *_SERVICE_UNAVAILABLE` | that owner service is down, or `scm-inventory-service` is not in Keycloak (step 1); the log says which. Locally you may set `SCM_REMOTE_VALIDATION_ENABLED=false` |
| `422 NO_STOCK_IN_TEMPLATE` | you are signed in without a tenant; stock lives in a tenant |
| `403 <PERMISSION>_ROLE_REQUIRED` | the role table in the README; `GET /api/v1/me` lists your capabilities |
| `403 FOUR_EYES_REQUIRED` | you requested the adjustment, placed the quality hold or opened the recall yourself; someone else decides |
| `422 INSUFFICIENT_AVAILABLE` | the stock is there but allocated or held; release it first |
| `422 LOCATION_*` | warehouse-config-service says the location is elsewhere, blocked, or holds another item or lot |
| `428 IDEMPOTENCY_KEY_REQUIRED` / `422 IDEMPOTENCY_KEY_REUSED` | every stock command needs a fresh key; a key is bound to its first body |
| `SIGNAL 45000 ... append-only` in the log | something tried to UPDATE or DELETE a ledger row; reverse instead |
| `403 TENANT_NOT_PROVISIONED` | the tenant is not ACTIVE on the platform yet (INITECH is PENDING) |
| Hibernate `Schema-validation` error at start | the DB differs from `V1`; this service owns only `scm_inventory_db` - never edit it by hand |
| Events not in the audit UI | outbox counts on the *Overview* page (platform users); `FAILED` rows carry `last_error` |
