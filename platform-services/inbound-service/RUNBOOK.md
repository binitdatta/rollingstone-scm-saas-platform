# inbound-service - runbook

**Local stack**
- MySQL on 3306 and Keycloak on 8080 (standalone).
- Kafka in Docker (`localhost:9094`).
- platform-management-service on 7101 and audit-service on 7102 (tenant events and the audit trail).
- enterprise-service on 7104: facilities.
- warehouse-config-service on 7107: docks and locations (receiving locations, putaway destinations).
- inventory-service on 7111 **with the trusted service path**: receives the stock and confirms putaway moves.
- purchase-order-service on 7112 **with the trusted service path**: the orders that ASNs and inbound orders point at,
  and the receipts recorded against them.
- For the API tests also item-service (7105) and supplier-service (7106), because the tests buy their own purchase orders.

Both `scm_inbound_db` and `scm_asn_db` must be on the **same MySQL server**: one transaction spans both.

## 1. One-time: add the inbound clients to Keycloak

New realm role **scm-integration**: the trusted service path. inventory- and purchase-order-service let a client with
this role record receipts and moves for the tenant it names (see the README).

New clients:
- `scm-inbound-service`: the audience of this API, and this service's own identity when it calls enterprise-,
  warehouse-config-, inventory- and purchase-order-service (client credentials; role scm-integration).
- `scm-inbound-web`: the UI login, for ports 7113 and 17113.
- 16 test clients `scm-test-inb-*`, one per role used by the API tests.

No new people: the UI uses the existing ACME users (`acme.buyer`, `acme.associate`, `acme.supervisor`, `acme.manager`,
`acme.controller`, `acme.viewer`) and `platform.support`, password `SCM_DEMO_USER_PASSWORD`.

The secrets were generated into `infrastructure/.env` by `tools/codegen/gen-inbound-realm-additions.py`.

```bash
python3 infrastructure/keycloak/render-realm.py
```

To import:
1. Open the Keycloak admin console, realm **rollingstone-scm**.
2. Go to **Realm settings** → **Action** → **Partial import**.
3. Browse to `infrastructure/keycloak/generated/rollingstone-scm-inbound-additions.json`.
4. Set *If a resource exists* to **Skip**, then click **Import**.

Expect 1 realm role, 18 clients and 17 service-account users to be added. Keycloak refuses a client description
longer than 255 characters.

## 2. Start

inventory- and purchase-order-service must run a build that has the trusted service path (commit 2242031 or later).
Rebuild them only while they are stopped: rebuilding a jar a running service uses breaks it.

```bash
tools/scm-services.sh start inbound
```

or by hand:

```bash
cd platform-services/inbound-service
mvn -q -DskipTests package
java -jar target/inbound-service-1.0.0-SNAPSHOT.jar
```

Start it from its folder, because it reads `../../infrastructure/.env`. The first start creates both databases and logs:
- Flyway on `scm_asn_db`: 2 migrations (schema, append-only triggers on ASN status history and the receipt projection).
- Flyway on `scm_inbound_db`: 4 migrations (schema, template order types STANDARD / ASN_REQUIRED / DIRECT, append-only
  receipt history, stock units) and the dev seed (ACME and GLOBEX registered in both databases, with the order types).
- For every ACTIVE tenant found on `scm.platform.events.v1`: the tenant becomes ACTIVE here (and in `scm_asn_db`) and
  the template is applied.
- `Started InboundApplication`.

To point it at other ports (a smoke run): `SCM_INVENTORY_URL`, `SCM_PURCHASE_ORDER_URL`, `SCM_ENTERPRISE_URL`,
`SCM_WAREHOUSE_URL`. `SCM_DISPATCH_ENABLED=false` stops the background resend job (commands are still sent once at
confirm).

**Check**
- <http://localhost:7113/actuator/health> returns `UP`.
- `GET /api/v1/inbound-order-types` as an ACME user lists STANDARD, ASN_REQUIRED and DIRECT.

## 3. Use it

Open <http://localhost:7113> and sign in.

- **Overview**: ASNs, inbound orders, open receipts, putaway tasks and open discrepancies by status, and commands or
  moves that FAILED.
- **ASNs**: the list, *New ASN* (supplier, facility, purchase order lines, packages), one ASN with its revisions,
  arrive and cancel.
- **Inbound orders**: the list, *plan* from an ASN or a purchase order, one order with open receipt, close and cancel.
- **Receipts**: count lines, remove a line, confirm, cancel; after confirm, each line's INVENTORY_RECEIPT and PO_RECEIPT
  command with its status, attempts and last error; *Resend* for a supervisor.
- **Putaway**: the tasks (WAITING_STOCK until inventory confirms), confirm to a destination, resend failed moves.
- **Discrepancies**: DAMAGE, OVERAGE and SHORTAGE; investigate, resolve or waive.
- **Failed commands**: everything a supervisor must look at.
- **Setup**: inbound order types (governed, *Approvals*).
- **Intern guide**: five exercises (announce the shipment, plan and count at the dock, confirm and follow the
  commands, put it away, close and settle).

## 4. API tests

```bash
cd tools/api-testing && ./run-inbound-service.sh
```

Against a smoke instance: `./run-inbound-service.sh --env-var baseUrl=http://localhost:17113 --env-var poUrl=http://localhost:17112`
(`inventoryUrl` likewise). The collection is generated: edit
`tools/api-testing/builders/build-inbound-service-collection.py`, not the JSON.

**Coverage** (152 requests, `postman/inbound-service`):
- tokens for 16 test clients, two purchase-order buyers, an inventory associate and the audit reader;
- tenant scope and roles: no token, `me`, wrong roles refused, platform users read-only, other tenants, INITECH not
  provisioned, `Idempotency-Key` required;
- buy: three purchase orders created, approved with four eyes and issued in purchase-order-service;
- ASNs: wrong supplier, a line the order does not have, more than open + 5 %, another unit, arriving before it
  shipped, pallets holding more than shipped, unknown order; replay, number taken, revision 2 with If-Match (stale one
  refused), cancel with a reason code, GLOBEX cannot see it;
- receive against the ASN: a source required, the ASN planned once (then neither revised nor cancelled), one open
  receipt per order, over-receipt, unknown location / package / line, more rejected than counted, a buyer cannot
  count; 400 cases with 10 crushed, confirm, both commands CONFIRMED (polled), 400 received in purchase-order-service;
- putaway: 9360 EA in inventory at the receiving location, wrong roles, same location, more than open; a pallet-rack
  slot holding another lot is refused by inventory (the move FAILED, the task stays open); a partial move
  (IN_PROGRESS), a replayed scan, the rest by a second associate (COMPLETED);
- a second receipt (order and ASN RECEIVED, 600 received in purchase-order-service), close (closes the ASN),
  discrepancies (investigate, resolve with a note);
- straight from a purchase order (ASN_REQUIRED refused), a line removed, a receipt cancelled, close short with a
  SHORTAGE of 40 cases;
- DIRECT type (no putaway task), cancel an order nothing was received against, nothing to resend, the failed list and
  the dashboard;
- an inbound order type under four eyes; the audit trail (polls audit-service).

The report is `tools/api-testing/reports/inbound-service.html`. To list only the failing requests and their response
bodies, run newman with a JSON reporter as well (`./run-inbound-service.sh --reporters cli,htmlextra,json --reporter-json-export reports/inbound-service.json`: the last `--reporters` wins, so keep htmlextra in it)
and then `python3 tools/api-testing/newman-failures.py tools/api-testing/reports/inbound-service.json`.

**Re-runnable**: every run carries its own id. Each run buys three purchase orders (`PI-<run>-A..C`, 750 CS24 cola in
all), receives 710 cases into DC-CHI stock (owner ACME-US) and leaves a template type `IB<run>`.

## 5. UI check

```bash
python3 tools/ui-testing/crawl-inbound-ui.py                              # acme.supervisor on :7113, every page
python3 tools/ui-testing/crawl-inbound-ui.py --user acme.viewer
python3 tools/ui-testing/crawl-inbound-ui.py --user platform.support --tenant ACME
python3 tools/ui-testing/crawl-inbound-ui.py --forms --po-url http://localhost:7112
```

A page passes when it answers 200 without an error text. Record numbers are looked up through the API, so run the API
tests once first. `--forms` **changes data**: it buys purchase order `UI-<time>` and receives it through the forms
(announce, plan, count with damage, confirm, put away, close short, resolve). It leaves `PO-DEMO-0002` alone for the
intern guide.

## 6. Troubleshooting

| Symptom | Cause / fix |
|---|---|
| `401 AUTHENTICATION_REQUIRED` with a valid token | the token lacks audience `scm-inbound-service`: import step 1, use an `scm-test-inb-*` client |
| `503 *_SERVICE_UNAVAILABLE` | enterprise-, warehouse-config- or purchase-order-service is down, or `scm-inbound-service` is not in Keycloak; the log says which |
| Command FAILED with `403 INTEGRATION_NOT_ALLOWED` | inventory or purchase-order runs a build without the trusted service path, or the operation is not on its allowlist |
| Command FAILED with `401` / `403 ..._ROLE_REQUIRED` from a target | `scm-inbound-service` lacks realm role `scm-integration` (import step 1), or the target does not treat it as a writer |
| Command FAILED with `UOM_NOT_BASE` | inventory keeps stock in the base unit; the order line's `base_units_per_uom` is wrong (it comes from the PO line) |
| Command FAILED, location refused by inventory | the location is blocked or a pallet-rack slot already holds another lot; fix it, then *Resend* on the receipt or task |
| Commands stay PENDING | the target is down (retried with back-off) or `SCM_DISPATCH_ENABLED=false`; see `attempts` and `last_error` |
| `422 PUTAWAY_WAITING_FOR_STOCK` | inventory has not confirmed the receipt yet; look at the receipt's INVENTORY_RECEIPT command |
| `422 OVER_RECEIPT_NOT_ALLOWED` | more than expected + the purchase order's over-receipt tolerance |
| `422 ASN_REQUIRED` | the order type receives only against an ASN; give `asnNumber` |
| `422 SOURCE_REQUIRED` | give exactly one of `asnNumber` or `poNumber` |
| `422 ASN_HAS_INBOUND_ORDER` | an inbound order is open for the ASN: cancel that first |
| `403 <PERMISSION>_ROLE_REQUIRED` | the role table in the README; `GET /api/v1/me` lists your capabilities |
| `428 IDEMPOTENCY_KEY_REQUIRED` / `422 IDEMPOTENCY_KEY_REUSED` | creates, counts and putaway scans need a fresh key; a key is bound to its first body |
| `403 TENANT_NOT_PROVISIONED` | the tenant is not ACTIVE on the platform yet (INITECH is PENDING) |
| `SIGNAL 45000 ... append-only` in the log | something tried to UPDATE or DELETE status history or the ASN receipt projection |
| Hibernate `Schema-validation` error at start | a database differs from its migrations; this service owns `scm_inbound_db` and `scm_asn_db` - never edit them by hand |
| Events not in the audit UI | outbox counts on the *Overview* page (platform users); `FAILED` rows carry `last_error` |
