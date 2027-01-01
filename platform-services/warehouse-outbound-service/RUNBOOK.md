# warehouse-outbound-service - runbook

**Local stack**
- MySQL on 3306 and Keycloak on 8080 (standalone).
- Kafka in Docker (`localhost:9094`).
- platform-management-service on 7101 and audit-service on 7102 (tenant events and the audit trail).
- enterprise-service on 7104: facilities.
- warehouse-config-service on 7107: staging locations (pick strategies, hand-off).
- inventory-service on 7111 **with the trusted service path for issue / release and `balanceId` on release**: what an
  allocation holds, issues at pick, gives back short picks and cancellations.
- order-management-service on 7114: releases the fulfillment orders that arrive here and follows what this service
  reports. Without it nothing arrives (the service itself still starts).
- shipping-service on 7116 (with carrier-master-service on 7109): ships the staged orders. Without it a staged order
  stays STAGED.

## 1. One-time: add the warehouse-outbound clients to Keycloak

New clients:
- `scm-warehouse-outbound-service`: the audience of this API, and this service's own identity when it calls
  enterprise-, warehouse-config- and inventory-service (client credentials; realm roles platform-support and
  scm-integration).
- `scm-warehouse-outbound-web`: the UI login, for ports 7115 and 17115.
- 14 test clients `scm-test-wo-*`, one per role used by the API tests.

One new person: `acme.picker2` (warehouse-associate, the second picker). The UI also uses the existing ACME users
(`acme.associate`, `acme.supervisor`, `acme.manager`, `acme.orders`, `acme.steward`, `acme.approver`, `acme.viewer`)
and `platform.support`, password `SCM_DEMO_USER_PASSWORD`.

The secrets were generated into `infrastructure/.env` by `tools/codegen/gen-warehouse-outbound-realm-additions.py`.

```bash
python3 infrastructure/keycloak/render-realm.py
```

To import:
1. Open the Keycloak admin console, realm **rollingstone-scm**.
2. Go to **Realm settings** → **Action** → **Partial import**.
3. Browse to `infrastructure/keycloak/generated/rollingstone-scm-warehouse-outbound-additions.json`.
4. Set *If a resource exists* to **Skip**, then click **Import**.

## 2. Start

inventory-service must run a build whose `release` takes an optional `balanceId`, and order-management-service one that
sends the enriched `FulfillmentReleased` and follows `scm.warehouse-outbound.events.v1`. Rebuild a service only while it
is stopped: rebuilding a jar a running service uses breaks it.

```bash
tools/scm-services.sh start platform audit enterprise warehouse inventory order-management warehouse-outbound
```

or by hand:

```bash
cd platform-services/warehouse-outbound-service
mvn -q -DskipTests package
java -jar target/warehouse-outbound-service-1.0.0-SNAPSHOT.jar
```

Start it from its folder, because it reads `../../infrastructure/.env`. The first start creates both databases and logs:
- Flyway on `scm_picking_db` first (V1 schema, V2 template pick strategy DISCRETE, V3 append-only history), then on
  `scm_warehouse_outbound_order_db` (V1-V3) and the dev seed (ACME and GLOBEX registered in both; ACME's
  `DC-CHI-DISCRETE` stages totes at `WH-CHI-STG-OUT-STG-01`).
- For every ACTIVE tenant found on `scm.platform.events.v1`: the tenant becomes ACTIVE here and the template is applied.
- `FulfillmentReleased` events already on `scm.order.events.v1` are read once: those released before the hand-off
  carried the owner and lines are skipped with a warning; newer ones become outbound orders.
- `Started WarehouseOutboundApplication`.

To point it at other ports (a smoke run): `SCM_INVENTORY_URL`, `SCM_WAREHOUSE_URL`, `SCM_ENTERPRISE_URL`.
`SCM_DISPATCH_ENABLED=false` stops the background resend job; `SCM_ORDER_EVENTS_ENABLED=false` stops the intake (a smoke
instance next to the real one should not take the same orders).

**Check**
- <http://localhost:7115/actuator/health> returns `UP`.
- `GET /api/v1/pick-strategies` as an ACME user lists DISCRETE and DC-CHI-DISCRETE.

## 3. Use it

Open <http://localhost:7115> and sign in.

- **Overview**: outbound orders and pick work by status, active holds, open pick exceptions, inventory commands.
- **Outbound**: the list (status, facility, search) and one order with its lines (and what inventory holds for each),
  holds, cancellations, shortages, pick runs with work and containers, inventory commands, shipments and history; hold,
  lift, cancel a line, cancel, release to picking, hand off a container, resend - each shown only to the roles that
  may use it. A STAGED or SHIPPED order links to its shipment in shipping-service.
- **Waves** (under Outbound): what waits per facility; plan a wave from the waiting orders, take one out, release or cancel; one
  wave with its orders, why one was refused, and how far picking is.
- **Picking**: open pick work, *My work*, one work with its pick lines (location, lot, LPN); take, pick into a container,
  report short, unassign. Work assigned to someone else shows no forms.
- **Failed commands**: the supervisor's work list.
- **Setup**: pick strategies (governed, *Approvals*).
- **Intern guide**: five exercises (an order arrives, hold and release, pick into a tote, the shelf is short, stage and ship through shipping-service).

## 4. API tests

```bash
cd tools/api-testing && ./run-warehouse-outbound-service.sh
```

The collection drives order-management-service (7114) and shipping-service (7116, with carrier-master 7109): all must be up. The collection is generated: edit
`tools/api-testing/builders/build-warehouse-outbound-service-collection.py`, not the JSON, then run
`tools/api-testing/builders/add-waves-to-warehouse-outbound-collection.py`, which writes folder 7b.

**Coverage** (`postman/warehouse-outbound-service`; run on 2027-01-01 with shipping-service: 215 requests executed with polls
and the pick loop, 505 assertions, 0 failed):
- tokens for 14 test clients, the order-management order manager, an inventory associate, shipping's associate and
  supervisor, and the audit reader;
- scope and roles: no token, `me` per role, the dashboard, GLOBEX sees none of ACME's orders;
- pick strategies: the template and DC-CHI-DISCRETE, wrong role, unknown method and container type, staging without a
  facility, an unknown staging location, a draft, four eyes, rejected, no facility in a template;
- intake: order A released in order management arrives (owner, customer, channel, ship-to, base units, allocation keys),
  the hand-off ACCEPTED there with the outbound order's id, GLOBEX cannot open it;
- holds and release: wrong roles, a viewer, one hold per type, unknown type, release refused on hold, lift, nothing to
  lift, release to one run on DC-CHI-DISCRETE with every line held in full, released twice, no cancel after release;
- picking (the picks are found at run time): claim, the second associate refused, assigning someone else refused,
  over-pick, wrong lot, wrong LPN (when the line has one), unknown short reason, short more than open, a short of 2 EA,
  the rest picked into one tote (barcode upper-cased) and replayed by key, nothing left, then every other pick line;
  every ISSUE and the RELEASE confirmed; inventory issued 24 + 4 and released 2; order management mirrors issued and
  released and backorders 2 EA; a finished work cannot be unassigned;
- hand-off and shipping: unknown container, unknown location, handed off at the strategy's staging location (STAGED),
  handed off twice, no hold on a STAGED order (`ALREADY_STAGED`), the stand-in ship endpoint gone; shipping-service makes
  the shipment (OutboundStaged) and the order shows it OPEN, BOOKED with the tracking number after SBX/GROUND, a weight and
  a booking there, then SHIPPED here once the manifest is closed (ShipmentShipped: carrier, tracking, shipped quantities);
  order management PARTIALLY_SHIPPED with the fulfillment order SHIPPED, the 2 backordered EA cancelled there, SHIPPED, closed;
- cancel before picking (order B, 3 EA): wrong role, more than open, 1 EA cancelled (RELEASE confirmed, order management
  backorders 1 EA), the rest cancelled, a cancelled order not released, inventory released all 3, the fulfillment order
  CANCELLED there, order B cancelled there;
- waves (orders C, D and E): what waits, limits, wrong roles, unknown order, facility and template, one open wave per order, an
  order taken out, a held order refused while the other goes, cancelled, planned and released in one step, the same request twice;
- lists: my work (what is still to do stands above what is finished), failed commands, nothing to resend, wrong role, this run's orders, an unknown filter, the dashboard;
- the audit trail (polls audit-service): every outbound event type, inventory naming `scm-warehouse-outbound-service`,
  order management's FulfillmentAccepted / Picked / Shorted / Shipped.

The report is `tools/api-testing/reports/warehouse-outbound-service.html`; for the failing requests only, add
`--reporters cli,htmlextra,json --reporter-json-export reports/warehouse-outbound-service.json` and run
`python3 tools/api-testing/newman-failures.py tools/api-testing/reports/warehouse-outbound-service.json`.

**Re-runnable**: every run carries its own id. Each run issues 28 EA of COLA-330-CAN at DC-CHI (order A: 24 + 4 picked;
2 EA short and given back) and gives order B's 3 EA back. Which balances hold the reservation changes as stock is used,
so the run reads the pick lines of the order instead of assuming them.

**Serial numbers** have their own test, because it ships and returns real goods (order-management, shipping, carrier-master and MySQL must run;
inventory-service is paused for some seconds):

```bash
python3 tools/api-testing/test-serial-numbers.py     # wrong scans, one unit for two pickers, inventory silent, a correction, returns
uv run --no-project --with websockets python tools/ui-testing/chrome-serial-numbers.py   # the same by clicks in real Chrome
```

## 5. UI check

```bash
python3 tools/ui-testing/crawl-warehouse-outbound-ui.py                              # acme.supervisor on :7115, every page
python3 tools/ui-testing/crawl-warehouse-outbound-ui.py --user acme.viewer
python3 tools/ui-testing/crawl-warehouse-outbound-ui.py --user platform.support --tenant ACME
python3 tools/ui-testing/crawl-warehouse-outbound-ui.py --forms
```

A page passes when it answers 200 without an error text. Record numbers are looked up through the API, so run the API
tests once first. `--forms` **changes data**: order management (API) releases `UIW-<time>` (1 CS24 + 3 EA cola);
acme.supervisor holds the outbound order, is refused a release on hold, lifts and releases it; acme.associate claims the
work (acme.picker2 then gets no form on it), reports 1 EA short, picks the rest into one tote (one form sent twice,
counted once) and hands it off: STAGED, no hold or ship form, a link to the shipment; the crawl ships it through
shipping-service's API (SBX/GROUND, weight, book, manifest, close) and the order is SHIPPED; order management counts 1 CS24 + 2 EA shipped and 1 EA backordered, which the
crawl cancels before closing the order; acme.viewer sees no forms.

## 6. Troubleshooting

| Symptom | Cause / fix |
|---|---|
| `401 AUTHENTICATION_REQUIRED` with a valid token | the token lacks audience `scm-warehouse-outbound-service`: import step 1, use an `scm-test-wo-*` client |
| Nothing arrives after a release in order management | intake off (`SCM_ORDER_EVENTS_ENABLED`), tenant not ACTIVE here, or the event was skipped (log: "skipped": an old event without owner or lines); in order management *Send hand-off again* |
| `503 *_SERVICE_UNAVAILABLE` on release or hand-off | inventory (allocations), warehouse-config (locations) or enterprise is down, or `scm-warehouse-outbound-service` is not in Keycloak |
| `422 NO_PICK_STRATEGY` | no ACTIVE strategy for the facility nor a tenant-wide one (Setup → Pick strategies) |
| Lines short `NOT_RESERVED` at release | inventory no longer holds that much for the allocation (given back or expired); order management backorders it |
| Commands stay PENDING | inventory is down (retried with back-off) or `SCM_DISPATCH_ENABLED=false`; see attempts, last error, next attempt on the order |
| Command FAILED with `403 INTEGRATION_NOT_ALLOWED` | inventory runs a build without `issue:` / `release:` on its scm-integration allowlist |
| A STAGED order never becomes SHIPPED | shipping-service is down, its shipment is not on a closed manifest yet, or `SCM_SHIPPING_EVENTS_ENABLED=false`; open its shipment from the order page |
| `409 ALREADY_STAGED` on a hold | the order is shipping-service's now: void its booking there instead |
| `409 WORK_ASSIGNED_TO_OTHER` | someone else claimed the work; a supervisor can unassign or pick on it |
| `409 CONTAINER_IN_OTHER_RUN` | that barcode is an open container of another order's run: use another tote |
| `422 WRONG_LOT` / `WRONG_LPN` | the scanned label is not the one the pick line names (lot and LPN of the reserved balance) |
| `422 SERIAL_NOT_HERE` | inventory does not have that unit at the location of the pick line: scan again; if the label is right, find it in inventory (*Where is it?*) |
| A pick FAILED with `SERIALS_REQUIRED` or another serial number reason | a supervisor opens the pick work, types the serial numbers in the tote and clicks *Correct and send* |
| `409 ON_HOLD` | lift the hold first (supervisor) |
| `403 <PERMISSION>_ROLE_REQUIRED` | the role table in the README; `GET /api/v1/me` lists your capabilities |
| `SIGNAL 45000 ... append-only` in the log | something tried to UPDATE or DELETE status history |
| Hibernate `Schema-validation` error at start | a database differs from its migrations; this service owns both schemas - never edit them by hand |
