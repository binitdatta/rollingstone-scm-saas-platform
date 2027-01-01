# shipping-service - runbook

**Local stack**
- MySQL on 3306 and Keycloak on 8080 (standalone).
- Kafka in Docker (`localhost:9094`).
- platform-management-service on 7101 and audit-service on 7102 (tenant events and the audit trail).
- carrier-master-service on 7109: carriers and their services (checked on every carrier choice and booking).
- warehouse-outbound-service on 7115: stages the orders that become shipments, and follows what this service reports.
  Without it nothing arrives (the service itself still starts).
- For a whole order: enterprise-service 7104, warehouse-config-service 7107, inventory-service 7111 and
  order-management-service 7114 as well.

## 1. One-time: add the shipping clients to Keycloak

New clients:
- `scm-shipping-service`: the audience of this API, and this service's own identity when it reads carrier-master
  (client credentials; realm roles platform-support and scm-integration; audience `scm-carrier-master-service`).
- `scm-shipping-web`: the UI login, for ports 7116 and 17116.
- 10 test clients `scm-test-ship-*`, one per role used by the API tests (including an order manager and an INITECH viewer).

No new people: the UI uses the existing ACME users (`acme.associate`, `acme.supervisor`, `acme.manager`, `acme.viewer`)
and `platform.support`, password `SCM_DEMO_USER_PASSWORD`.

The secrets were generated into `infrastructure/.env` by `tools/codegen/gen-shipping-realm-additions.py`.

```bash
python3 infrastructure/keycloak/render-realm.py
```

To import:
1. Open the Keycloak admin console, realm **rollingstone-scm**.
2. Go to **Realm settings** → **Action** → **Partial import**.
3. Browse to `infrastructure/keycloak/generated/rollingstone-scm-shipping-additions.json`.
4. Set *If a resource exists* to **Skip**, then click **Import**.

## 2. Start

warehouse-outbound-service must run a build that publishes `OutboundStaged` and follows `scm.shipping.events.v1`
(`engine/ShipmentFeedback`). Rebuild a service only while it is stopped: rebuilding a jar a running service uses breaks it.

```bash
tools/scm-services.sh start platform audit enterprise warehouse carrier inventory order-management warehouse-outbound shipping
```

or by hand:

```bash
cd platform-services/shipping-service
mvn -q -DskipTests package
java -jar target/shipping-service-1.0.0-SNAPSHOT.jar
```

Start it from its folder, because it reads `../../infrastructure/.env`. The first start creates the database and logs:
- Flyway on `scm_shipping_db`: V1 schema, V2 platform tenant, V3 append-only history and ship confirmations, then the dev
  seed (ACME and GLOBEX registered); before it, Flyway on `scm_transportation_execution_db`: V1 schema, V2 append-only history.
- `partitions assigned` for `shipping-outbound-events` and `shipping-tenant-sync`.
- `OutboundStaged` events already on `scm.warehouse-outbound.events.v1` are read once and become shipments.
- `Started ShippingApplication`.

To point it at another carrier-master: `SCM_CARRIER_URL`. `SCM_OUTBOUND_EVENTS_ENABLED=false` stops the intake (a smoke
instance next to the real one should not take the same orders); `SCM_REMOTE_VALIDATION_ENABLED=false` takes any carrier
on trust (a parcel service without a weight limit), for tests without carrier-master.

**Check**
- <http://localhost:7116/actuator/health> returns `UP`.
- `GET /api/v1/carriers/SBX/services` as an ACME user lists GROUND and EXPRESS, bookable.

## 3. Use it

<http://localhost:7116> - sign in with Keycloak.

- **Overview**: shipments to weigh and book, to manifest, open manifests, open exceptions; shipments by status; recent
  changes; the outbox (platform staff).
- **Shipments**: the list (status, carrier, search) and one shipment with the outbound order (linked to warehouse-outbound),
  ship-to, carrier-master's services of the chosen carrier (weight limit, bookable), packages with contents, weight,
  tracking number and labels, lines, bookings, the ship confirmation, exceptions and history; choose the carrier
  service, weigh, book, void, put on the manifest, resolve an exception - each shown only to the roles that may use it.
- **Manifests**: the list and one manifest with its shipments and packages; *Close and ship* (supervisor).
- **Transport**: plan a load of weighed shipments, compare the contract prices, offer it, load it, let it leave, record the delivery, enter and
  decide the carrier's invoice; lists of late loads, delivery problems and invoices to decide. `acme.finance` decides invoices.
- **Exceptions**: open carrier refusals.
- **Intern guide**: six exercises (a staged order becomes a shipment, choose a parcel carrier service, weigh and book -
  the carrier refuses, void and book again, manifest and ship, a truck load).

## 4. API tests

```bash
cd tools/api-testing && ./run-shipping-service.sh
```

The collection drives order-management (7114), warehouse-outbound (7115) and carrier-master (7109) too: all must be up.
Truck loads have their own: `./run-transportation.sh`, `test-transport.py`, `test-transport-failures.py` (stops services) and, in Chrome,
`tools/ui-testing/chrome-transport.py`.

It is generated: edit `tools/api-testing/builders/build-shipping-service-collection.py`, not the JSON.

**Coverage** (111 requests in the collection, about 123 executed with polls and the pick loop, 316 assertions,
`postman/shipping-service`; run on 2026-12-21: 123 executed, 316 assertions, 0 failed):
- tokens for the 10 test clients, order management's order manager, warehouse-outbound's supervisor and associate, and the
  audit reader;
- scope and roles: no token, `me` per role, tenants (platform support; refused to a tenant user), the dashboard, platform
  support with and without `X-Tenant-Id`, platform staff cannot ship;
- carriers: SBX's GROUND and EXPRESS bookable (68 kg), PRF and the DRAFT LSC not bookable, an unknown carrier;
- a staged order: order S (10 EA) released in order management, released and picked in warehouse-outbound (1 EA into
  tote 2, the rest into tote 1), both totes handed off; no shipment before; the shipment arrives with both packages,
  ship-to and the line; warehouse-outbound shows it and refuses a hold; GLOBEX and an unknown number get 404;
- carrier and weights: a viewer and an order manager refused, GLOBEX 404, no booking without a carrier, missing service,
  PRF/FTL-REEFER (`MODE_NOT_PARCEL`), LSC (`CARRIER_NOT_ACTIVE`), SBX/OVERNIGHT (`SERVICE_NOT_OFFERED`), an unknown carrier,
  sbx/ground upper-cased, no booking before weighing, unknown package, zero weight, OZ, 70 kg and 2.5 lb (1.134 kg);
- booking: refused at 70 kg (`CARRIER_REFUSED`, OVER_WEIGHT_LIMIT) and kept with an exception, listed, wrong role,
  resolved by a supervisor, resolved twice; refused again, repacked at 12.5 kg, booked (BK-SBX-, SBX tracking numbers,
  stand-in labels, the second exception resolved); warehouse-outbound shows BOOKED; booked twice, carrier and weight
  fixed once booked, void refused to an associate, voided by the supervisor (OPEN in warehouse-outbound again), booked
  again with label version 2 and a new tracking number;
- manifest and ship: a viewer refused, MF-SBX- manifest, manifested twice, no void once manifested, warehouse-outbound
  shows MANIFESTED, the manifest (2 packages, total kg), the OPEN SBX list, GLOBEX 404, wrong role, unknown manifest,
  closed by the supervisor, closed twice; the shipment SHIPPED with its confirmation and history; warehouse-outbound
  SHIPPED with the first package's tracking number and 10 EA; order management SHIPPED, the order closed;
- lists and isolation: SHIPPED and carrier filters, unknown filters, GLOBEX sees no ACME shipment, INITECH is not
  provisioned, the dashboard;
- the audit trail (polls audit-service): every shipping event type, and warehouse-outbound's OutboundStaged and
  OutboundShipped.

The report is `tools/api-testing/reports/shipping-service.html`. The warehouse-outbound collection ships its order through
this service as well (run on 2026-12-21: 139 executed, 359 assertions, 0 failed).

**Re-runnable**: every run carries its own id. Each run issues 10 EA of COLA-330-CAN at DC-CHI and closes the OPEN SBX
manifest of DC-CHI, with whatever else is on it.

## 5. UI check

```bash
python3 tools/ui-testing/crawl-shipping-ui.py                              # acme.supervisor on :7116, every page
python3 tools/ui-testing/crawl-shipping-ui.py --user acme.viewer
python3 tools/ui-testing/crawl-shipping-ui.py --user platform.support --tenant ACME
python3 tools/ui-testing/crawl-shipping-ui.py --user platform.support --pages /ui/tenants
python3 tools/ui-testing/crawl-shipping-ui.py --forms
```

A page passes when it answers 200 without an error text. Record numbers are looked up through the API, so run the API
tests once first. `--forms` **changes data**: order management releases `UIS-<time>` (5 EA cola) and warehouse-outbound
picks and stages it (APIs); then by the UI acme.associate is refused PRF/FTL-REEFER, chooses SBX/GROUND, sees the
services table and no usable *Book* before weighing, weighs 80 kg and is refused (an exception, on the exceptions page),
weighs 6 kg and books; acme.associate gets no void form, acme.supervisor voids, acme.associate books again and
manifests; acme.associate gets no close form, acme.supervisor closes the manifest: SHIPPED here, in warehouse-outbound
(same tracking number) and in order management, which the crawl closes; acme.viewer sees no forms.

## 6. Troubleshooting

| Symptom | Cause / fix |
|---|---|
| `401 AUTHENTICATION_REQUIRED` with a valid token | the token lacks audience `scm-shipping-service`: import step 1, use an `scm-test-ship-*` client |
| A staged order never becomes a shipment | intake off (`SCM_OUTBOUND_EVENTS_ENABLED`), tenant not ACTIVE here, warehouse-outbound runs a build without `OutboundStaged`, or the event was skipped (log: "skipped": no containers or nothing picked) |
| `503 CARRIER_SERVICE_UNAVAILABLE` | carrier-master is down, or `scm-shipping-service` is not in Keycloak |
| `422 UNKNOWN_CARRIER` / `CARRIER_NOT_ACTIVE` / `SERVICE_NOT_OFFERED` / `SERVICE_NOT_ACTIVE` / `MODE_NOT_PARCEL` | what carrier-master holds for the tenant; only an ACTIVE PARCEL service of an ACTIVE carrier is booked |
| `422 CARRIER_REFUSED` | the simulator refused (reason in brackets, e.g. OVER_WEIGHT_LIMIT): reweigh / repack or choose another service; the refusal and its exception stay on the shipment |
| `422 PACKAGE_NOT_WEIGHED` / `NO_CARRIER` / `NO_SHIP_TO` | weigh every package, choose a carrier service; a shipment without a ship-to cannot be booked |
| `409 INVALID_TRANSITION` | the shipment or manifest is past that step (e.g. no void once manifested, no reweigh once booked) |
| `409 MANIFEST_EMPTY` | nothing on that manifest |
| warehouse-outbound stays STAGED after the close | warehouse-outbound is down or `SCM_SHIPPING_EVENTS_ENABLED=false` there; it applies `ShipmentShipped` when it is back |
| `403 TENANT_NOT_PROVISIONED` | the tenant is not registered here (platform-management events) |
| `403 <PERMISSION>_ROLE_REQUIRED` | the role table in the README; `GET /api/v1/me` lists your capabilities |
| `SIGNAL 45000 ... append-only` in the log | something tried to UPDATE or DELETE status history or a ship confirmation |
| Hibernate `Schema-validation` error at start | the database differs from its migrations; never edit it by hand |
