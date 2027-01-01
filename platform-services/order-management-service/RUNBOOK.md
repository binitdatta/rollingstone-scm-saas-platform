# order-management-service - runbook

**Local stack**
- MySQL on 3306 and Keycloak on 8080 (standalone).
- Kafka in Docker (`localhost:9094`).
- platform-management-service on 7101 and audit-service on 7102 (tenant events and the audit trail).
- reference-data-service on 7103: currencies, countries.
- enterprise-service on 7104: legal entities, facilities.
- item-service on 7105: items and their units.
- customer-master-service on 7108: customer accounts and order readiness.
- inventory-service on 7111 **with the trusted service path for allocate / release / issue**: reserves, gives back and
  issues the stock.
- warehouse-config-service on 7107: inventory checks facility codes there. Without it every reservation answers 503 and
  waits in the command log.
- warehouse-outbound-service on 7115: picks and ships released fulfillment orders and reports back. Without it hand-offs
  stay WAITING; they are picked up when it starts (or send them again from the fulfillment page).

## 1. One-time: add the order-management clients to Keycloak

The realm role **scm-integration** already exists (added with inbound). The service account gets it, so inventory lets
it allocate, release and issue for the tenant it names (see the README).

New clients:
- `scm-order-management-service`: the audience of this API, and this service's own identity when it calls reference-,
  enterprise-, item-, customer-master- and inventory-service (client credentials; roles platform-support and
  scm-integration).
- `scm-order-management-web`: the UI login, for ports 7114 and 17114.
- 15 test clients `scm-test-om-*`, one per role used by the API tests.

One new person: `acme.agent` (customer-service-agent). The UI also uses the existing ACME users (`acme.orders`,
`acme.finance`, `acme.associate`, `acme.steward`, `acme.approver`, `acme.viewer`) and `platform.support`, password
`SCM_DEMO_USER_PASSWORD`.

The secrets were generated into `infrastructure/.env` by `tools/codegen/gen-order-management-realm-additions.py`.

```bash
python3 infrastructure/keycloak/render-realm.py
```

To import:
1. Open the Keycloak admin console, realm **rollingstone-scm**.
2. Go to **Realm settings** → **Action** → **Partial import**.
3. Browse to `infrastructure/keycloak/generated/rollingstone-scm-order-management-additions.json`.
4. Set *If a resource exists* to **Skip**, then click **Import**.

Expect 17 clients and 17 users (16 service accounts and `acme.agent`) to be added.

## 2. Start

inventory-service must run a build whose `tenant/TenantContext` allows `allocate`, `release:` and `issue:` for
scm-integration clients. Rebuild it only while it is stopped: rebuilding a jar a running service uses breaks it.

```bash
tools/scm-services.sh start platform audit reference enterprise item warehouse customer inventory order-management
```

or by hand:

```bash
cd platform-services/order-management-service
mvn -q -DskipTests package
java -jar target/order-management-service-1.0.0-SNAPSHOT.jar
```

Start it from its folder, because it reads `../../infrastructure/.env`. The first start creates the database and logs:
- Flyway on `scm_order_management_db`: 3 migrations (schema, template sales channels WEB / CALL_CENTER / B2B / STORE,
  append-only history) and the dev seed (ACME and GLOBEX registered, with the channels; ACME's WEB ships from DC-CHI).
- For every ACTIVE tenant found on `scm.platform.events.v1`: the tenant becomes ACTIVE here and the template is applied.
- `Started OrderManagementApplication`.

To point it at other ports (a smoke run): `SCM_INVENTORY_URL`, `SCM_CUSTOMER_URL`, `SCM_ITEM_URL`, `SCM_ENTERPRISE_URL`,
`SCM_REFERENCE_URL`. `SCM_DISPATCH_ENABLED=false` stops the background resend job (commands are still sent once, right
after the change that wrote them).

**Check**
- <http://localhost:7114/actuator/health> returns `UP`.
- `GET /api/v1/sales-channels` as an ACME user lists WEB, CALL_CENTER, B2B and STORE.

## 3. Use it

Open <http://localhost:7114> and sign in.

- **Overview**: orders by status, and what needs attention (holds, open backorders, FAILED commands, fulfillment orders
  waiting).
- **Orders**: the list (status, channel, customer, search), *New order* (up to 5 lines, one delivery group), one order
  with its lines, reservations, backorders, holds, commands, fulfillment orders, cancellations and history; place, hold,
  lift, release, cancel a line, cancel, reallocate, resend, close - each shown only to the roles that may use it.
- **Fulfillment**: fulfillment orders with their hand-off (WAITING / ACCEPTED, *Send hand-off again* while WAITING), and
  what warehouse-outbound picked, shorted and shipped.
- **Backorders** and **Failed commands**: the order manager's work lists.
- **Returns**: what has to be decided, is on its way, waits for grading or for its refund. *New return* (or *Return goods* on an order
  that shipped), and one return with every step it can take next, for whoever may take it.
- **Setup**: sales channels and return policies (governed, *Approvals*).
- **Intern guide**: seven exercises (take an order, place it and follow the reservations, hold and release, picked and
  shipped by warehouse-outbound then closed, order more than there is, credit, goods come back).

## 4. API tests

```bash
cd tools/api-testing && ./run-order-management-service.sh
```

Against a smoke instance: `./run-order-management-service.sh --env-var baseUrl=http://localhost:17114` (`inventoryUrl`
likewise). The collection is generated: edit `tools/api-testing/builders/build-order-management-service-collection.py`,
not the JSON.

**Coverage** (115 requests, 309-310 assertions, `postman/order-management-service`; run on 2026-12-21: 0 failed):
- tokens for 15 test clients, an inventory associate and the audit reader;
- tenant scope and roles: no token, `me` per role, a viewer, finance and a platform admin cannot take orders, other
  tenants, INITECH not provisioned, platform support reads the dashboard, GLOBEX sees none of ACME's orders;
- sales channels: the template channels, wrong role, unknown type, unknown facility, a draft channel cannot take orders,
  four eyes, no facility in a template channel;
- drafts: unknown channel, item, unit, account, currency; a negative total; no lines; a priced SAMPLE; then a draft
  with totals checked, replayed by key, number taken, If-Match required and stale, changed;
- place, hold, release: reservations of 48 + 6 EA confirmed in inventory-service, placed twice, edit after placing,
  revision 1, holds (one per type, unknown type, release refused on hold, wrong roles), release to one fulfillment
  order (hand-off WAITING), the stand-in ship endpoint gone, resend hand-off (wrong role, unknown, 200 while WAITING or
  409 NOT_WAITING once warehouse-outbound accepted it), nothing to cancel while with the warehouse, close refused, the
  history. Picking, short picks and shipping are tested by the warehouse-outbound collection, through both services;
- backorders: 5 more cloths than inventory can reserve, PARTIALLY_ALLOCATED with 5 backordered, reallocate
  (NOT_AVAILABLE), cancel more than open, cancel the backorder (no RELEASE), a comment required, cancel the rest (RELEASE
  confirmed), inventory's allocatable as before;
- credit: QM-2001 (credit HOLD) and SD61-0001 (credit REVIEW) placed on a CREDIT hold with stock reserved, release
  refused, lift, an agent cannot cancel a placed order, cancel with RELEASE confirmed in inventory; a draft cancelled by
  the agent and not placeable;
- lists, an unknown status filter, the dashboard; the audit trail (polls audit-service), and inventory naming
  `scm-order-management-service` as the caller.

Not covered by the API tests: `CUSTOMER_NOT_READY` (no seeded account is blocked; a unit test covers which readiness
answers refuse and which hold).

The report is `tools/api-testing/reports/order-management-service.html`. To list only the failing requests and their
response bodies, run newman with a JSON reporter as well
(`./run-order-management-service.sh --reporters cli,htmlextra,json --reporter-json-export reports/order-management-service.json`)
and then `python3 tools/api-testing/newman-failures.py tools/api-testing/reports/order-management-service.json`.

**Re-runnable**: every run carries its own id. Each run leaves order A (2 CS24 + 6 EA of COLA-330-CAN, 54 cans) released
to the warehouse with its stock reserved (warehouse-outbound picks it when asked), gives every other reservation back, and leaves a sales channel `CH<run>`. A run with a service down
leaves orders behind with PENDING commands: they go through once the service is back, so cancel them as an order
manager to give their stock back.

**Returns** have their own collection (48 requests, 106 assertions, `postman/returns`) and tests. They ship real orders first, so
warehouse-outbound, shipping and carrier-master must run as well:

```bash
cd tools/api-testing && ./run-returns.sh && cd ../..
python3 tools/api-testing/test-returns.py            # the whole path, every refusal, refunds to the cent, many at once
python3 tools/api-testing/test-returns-failures.py   # stops inventory, customer-master and this service on the way; expired and recalled lots
uv run --no-project --with websockets python tools/ui-testing/chrome-returns.py   # the pages by clicks in real Chrome
```

Each run scraps or repairs a few CLOTH-MICROFIBER-3PK at DC-CHI and puts the rest away again. After a run that was broken off,
`python3 tools/api-testing/shipped_orders.py --bring-back <order>` returns what it shipped.

## 5. UI check

```bash
python3 tools/ui-testing/crawl-order-management-ui.py                              # acme.orders on :7114, every page
python3 tools/ui-testing/crawl-order-management-ui.py --user acme.viewer
python3 tools/ui-testing/crawl-order-management-ui.py --user platform.support --tenant ACME
python3 tools/ui-testing/crawl-order-management-ui.py --forms
```

A page passes when it answers 200 without an error text. Record numbers are looked up through the API, so run the API
tests once first. `--forms` **changes data**: acme.agent takes order `UI-<time>` (2 CS24 + 3 EA cola), places it,
acme.finance holds and lifts it, acme.orders releases it (no shipment form on the fulfillment page; while the hand-off
is WAITING acme.orders sends it again); acme.viewer then sees no forms. Shipping it is the warehouse-outbound crawl's job.

## 6. Troubleshooting

| Symptom | Cause / fix |
|---|---|
| `401 AUTHENTICATION_REQUIRED` with a valid token | the token lacks audience `scm-order-management-service`: import step 1, use an `scm-test-om-*` client |
| `503 *_SERVICE_UNAVAILABLE` on a draft or place | reference-, enterprise-, item- or customer-master-service is down, or `scm-order-management-service` is not in Keycloak; the log says which |
| A return says "Inventory refused something" | the reason stands below it: correct the arrival, decide again, or *Send again* once the cause is gone |
| `503` when a return is requested | start customer-master-service: it knows the days agreed with the customer |
| Commands stay PENDING, `last_error` "inventory-service answered 503 ... warehouse-config-service" | start warehouse-config-service; the next try goes through |
| Commands stay PENDING | inventory is down (retried with back-off) or `SCM_DISPATCH_ENABLED=false`; see `attempts`, `last_error`, `next_attempt_at` |
| Command FAILED with `403 INTEGRATION_NOT_ALLOWED` | inventory runs a build without `allocate` / `release:` / `issue:` on its scm-integration allowlist |
| Command FAILED with `403 ..._ROLE_REQUIRED` from inventory | `scm-order-management-service` lacks realm role `scm-integration` (import step 1) |
| Command FAILED with an unknown owner or facility | inventory's owner codes are legal entity codes; the delivery group's facility must exist in inventory |
| Line BACKORDERED although stock is on hand | inventory reserves only allocatable stock (not DAMAGED, not held); *Reallocate* once stock is free |
| `409 ALLOCATION_IN_PROGRESS` on cancel | a reservation is still on its way; wait for inventory's answer |
| `409 COMMANDS_PENDING` on release | the same; release waits until every command has an answer |
| `422 ORDER_ON_HOLD` | lift the holds first (finance or order manager) |
| `422 RELEASED_TO_WAREHOUSE` / `NOTHING_TO_CANCEL` | stock with the warehouse is not cancelled here; cancel the line in warehouse-outbound before release (its give-back comes back as a backorder, cancellable here) |
| Hand-off stays WAITING | warehouse-outbound is not running, or skipped the event (its log says why); start it, or *Send hand-off again* |
| Picks / shorts / shipment not reflected | `order-management-outbound-events` listener: check the log for "skipped" (an unknown fulfillment number or allocation key) |
| `422 CUSTOMER_NOT_READY` | customer-master blocks the account (inactive, FRAUD or COMPLIANCE hold); credit alone only holds the order |
| `403 <PERMISSION>_ROLE_REQUIRED` | the role table in the README; `GET /api/v1/me` lists your capabilities |
| `428 IF_MATCH_REQUIRED` / `412 VERSION_MISMATCH` | changing a draft needs the ETag of the version you read |
| `403 TENANT_NOT_PROVISIONED` | the tenant is not ACTIVE on the platform yet (INITECH is PENDING) |
| `SIGNAL 45000 ... append-only` in the log | something tried to UPDATE or DELETE status history, revisions or reservation / fulfillment events |
| Hibernate `Schema-validation` error at start | the database differs from its migrations; this service owns `scm_order_management_db` - never edit it by hand |
| Events not in the audit UI | outbox counts on the *Overview* page (platform users); `FAILED` rows carry `last_error` |
