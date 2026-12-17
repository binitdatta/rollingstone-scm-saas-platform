# warehouse-config-service - runbook

**Local stack**
- MySQL on 3306 and Keycloak on 8080 (standalone).
- Kafka in Docker (`localhost:9094`).
- platform-management-service on 7101 and audit-service on 7102 (tenant events and the audit trail).
- reference-data-service on 7103: business calendars are checked there.
- enterprise-service on 7104: facilities are checked there.
- item-service on 7105: temperature profiles and handling classes are checked there.

## 1. One-time: add the warehouse clients to Keycloak

New clients:
- `scm-warehouse-config-service`: the audience of this API, and also this service's own identity when it calls
  reference-data-, enterprise- and item-service. It uses client credentials; its token carries audiences
  `scm-reference-service`, `scm-enterprise-service` and `scm-item-service`; its role is platform-support.
- `scm-warehouse-config-web`: the UI login, for ports 7107 and 17107.
- 10 test clients `scm-test-warehouse-*`.

No new users or roles: `acme.steward`, `acme.approver`, `mdm.steward` and the others are used.
The secrets were generated into `infrastructure/.env` (`SCM_WAREHOUSE_*`, `SCM_TEST_WAREHOUSE_*`).

```bash
python3 infrastructure/keycloak/render-realm.py
```

To import:
1. Open the Keycloak admin console, realm **rollingstone-scm**.
2. Go to **Realm settings** → **Action** → **Partial import**.
3. Browse to `infrastructure/keycloak/generated/rollingstone-scm-warehouse-additions.json`.
4. Set *If a resource exists* to **Skip**, then click **Import**.

Expect 12 clients and 11 users (all service accounts) to be added.

## 2. Start

```bash
tools/scm-services.sh build warehouse     # refuses while 7107 is in use
tools/scm-services.sh start warehouse     # log: logs/warehouse.log
```

or, from `platform-services/warehouse-config-service` (it reads `../../infrastructure/.env`):

```bash
mvn -q -DskipTests package
java -jar target/warehouse-config-service-1.0.0-SNAPSHOT.jar
```

The first start creates `scm_warehouse_config_db` and logs, in order:
- Flyway: `Successfully applied 3 migrations to schema scm_warehouse_config_db` (schema, template types, demo warehouses
  for ACME and GLOBEX).
- For every ACTIVE tenant found on `scm.platform.events.v1`: the tenant is registered and the template types are copied
  (`WarehouseTemplateApplied`; 0 rows for ACME and GLOBEX, which the seed already gave them).
- `Started WarehouseConfigApplication`.

**Check**
- <http://localhost:7107/actuator/health> returns `UP`.
- In the audit UI, source `warehouse-config-service`, category CONFIGURATION shows `WarehouseTemplateApplied`.

## 3. Use it

Open <http://localhost:7107> and sign in. Every demo user's password is `SCM_DEMO_USER_PASSWORD` in `infrastructure/.env`.

- **Overview**: the tenant's warehouses (each with a *Layout* button) and counts per type.
- **Warehouse configuration**: every type, grouped as site & layout, locations, dock & yard, equipment & work areas and
  operating rules. A warehouse's record links to its **layout** and to "+ zone / dock door / work area / pick path /
  strategy" forms with the warehouse filled in; a zone to "+ aisle / location"; a pick path to "walk the route".
- **Floor tools**: scan a location label, putaway candidates, strategies in force, walk a pick path. Each form shows the
  REST call behind it.
- **Edit and approve**: `acme.steward` edits and `acme.approver` approves (*Approvals*).
- **Intern guide**: six exercises (a warehouse for a facility, layout and locations, segregation and putaway, docks and
  work areas, paths / strategies / waves / labels, what the floor asks).

## 4. API tests

```bash
cd tools/api-testing && ./run-warehouse-config-service.sh
```

**Coverage**:
- tokens, including the service's own token for the three owner services;
- tenant scope and roles;
- the read models on the seeded `WH-CHI` (layout, barcode, putaway with segregation, temperature and weight, strategies
  in force, route, validate);
- a new zone in `WH-NJ` through the whole life cycle: aisle, rack, locations (default barcode, duplicate barcode, locked
  and fixed fields, a BLOCKED location dropping out of the route), capacity, a run-scoped location type with a FRAGILE
  rule, dock door, yard position (deactivate / reactivate), equipment, work areas, packing station, pick path, strategy
  in a 2-second window, wave, label revisions with supersession;
- four eyes, parents first, archive, template propagation, polling audit-service for the events.

reference-data-service (7103), enterprise-service (7104) and item-service (7105) must be running. The report is
`tools/api-testing/reports/warehouse-config-service.html`.

**Re-runnable**: each run uses its own codes (see the header of the run script for what it leaves in `WH-NJ`). The first
run on a fresh database also creates the DRAFT warehouse `WH-IND` for facility `RC-IND`; later runs expect `409` there.

## 5. Troubleshooting

| Symptom | Cause / fix |
|---|---|
| `401 AUTHENTICATION_REQUIRED` with a valid token | token lacks audience `scm-warehouse-config-service`: import step 1, use an `scm-test-warehouse-*` client |
| `503 REFERENCE_SERVICE_UNAVAILABLE` / `ENTERPRISE_SERVICE_UNAVAILABLE` / `ITEM_SERVICE_UNAVAILABLE` | that service is down, or `scm-warehouse-config-service` is not in Keycloak (step 1); the log says which. Locally you may set `SCM_REMOTE_VALIDATION_ENABLED=false` |
| `422 INVALID_REFERENCE` | the facility, calendar, temperature profile or handling class does not exist or is not ACTIVE for the tenant in its owner service |
| `422 UNKNOWN_REFERENCE` | a code of this service (zone, aisle, rack, location type, …) does not exist in that warehouse or tenant |
| `409 FACILITY_HAS_WAREHOUSE` | the facility already has a warehouse (also an ARCHIVED one: the database keeps one per facility) |
| `422 PARENT_NOT_ACTIVE` | approve the warehouse / zone / aisle / work area / pick path it hangs under first |
| `422 PATH_TOO_SHORT` | add a second step before approving the pick path |
| `409 IN_USE` on deactivate | ACTIVE records depend on it (zones of a warehouse, locations of a zone, doors staging in a zone, …) |
| `403 TENANT_NOT_PROVISIONED` | the tenant is not ACTIVE on the platform yet (INITECH is PENDING) |
| Hibernate `Schema-validation` error at start | the DB differs from `V1`; this service owns only `scm_warehouse_config_db` - never edit it by hand |
| Events not in the audit UI | outbox counts on the *Overview* page (platform users); `FAILED` rows carry `last_error` |
