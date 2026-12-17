# store-master-service - runbook

**Local stack**
- MySQL on 3306 and Keycloak on 8080 (standalone).
- Kafka in Docker (`localhost:9094`).
- platform-management-service on 7101 and audit-service on 7102 (tenant events and the audit trail).
- reference-data-service on 7103: countries of service regions are checked there.
- enterprise-service on 7104: the store's facility (ACTIVE, type STORE, its time zone), organization and supply-source
  facilities are checked there. Its dev seed holds the STORE facilities of the demo stores.
- item-service on 7105: items, their case packs and assortments are checked there.

## 1. One-time: add the store clients to Keycloak

New clients:
- `scm-store-master-service`: the audience of this API, and also this service's own identity when it calls
  reference-data-, enterprise- and item-service. It uses client credentials; its token carries audiences
  `scm-reference-service`, `scm-enterprise-service` and `scm-item-service`; its role is platform-support.
- `scm-store-master-web`: the UI login, for ports 7110 and 17110.
- 10 test clients `scm-test-store-*`.

No new people or roles: `acme.steward`, `acme.approver`, `mdm.steward` and the others are used.
The secrets were generated into `infrastructure/.env`.

```bash
python3 infrastructure/keycloak/render-realm.py
```

To import:
1. Open the Keycloak admin console, realm **rollingstone-scm**.
2. Go to **Realm settings** → **Action** → **Partial import**.
3. Browse to `infrastructure/keycloak/generated/rollingstone-scm-store-additions.json`.
4. Set *If a resource exists* to **Skip**, then click **Import**.

Expect 12 clients and 11 users (all service accounts) to be added.

## 2. One-time: restart enterprise-service for the store facilities

enterprise-service's dev seed now also holds the STORE facilities STORE-EVN-002, STORE-EDI-003, STORE-NAP-004 (ACME) and
STORE-MAN-001 (GLOBEX). Flyway runs the seed when enterprise-service starts, from its jar:

```bash
tools/scm-services.sh stop enterprise
tools/scm-services.sh build enterprise
tools/scm-services.sh start enterprise
```

## 3. Start

```bash
tools/scm-services.sh start store
```

or by hand:

```bash
cd platform-services/store-master-service
mvn -q -DskipTests package
java -jar target/store-master-service-1.0.0-SNAPSHOT.jar
```

Start it from its folder, because it reads `../../infrastructure/.env`. The first start creates `scm_store_db` and logs, in order:
- Flyway: `Successfully applied 3 migrations to schema scm_store_db` (schema, template store formats, demo stores for
  ACME and GLOBEX).
- For every ACTIVE tenant found on `scm.platform.events.v1`:
  - `Tenant … store status null -> ACTIVE (TenantActivated)`;
  - `Store template applied to tenant … (…): 6 rows added {store_format=6}` (0 for ACME and GLOBEX, which the seed already
    gave them).
- `Started StoreMasterApplication`.

**Check**
- <http://localhost:7110/actuator/health> returns `UP`.
- In the audit UI, source `store-master-service`, category CONFIGURATION shows `StoreTemplateApplied`.

## 4. Use it

Open <http://localhost:7110> and sign in. Every demo user's password is `SCM_DEMO_USER_PASSWORD` in `infrastructure/.env`.

- **Overview**: counts per type, stores by trading status, OPEN stores that are not ready, and every store right now
  (local time, open or closed, capabilities on, ready).
- **Store data**: every type, grouped as stores, layout, hours & supply, range & stock and fulfillment. A store's record
  links to its **profile**: hours and coming exceptions, supply and delivery slots, receiving limits, layout with
  shelves, stock levels with placements, fulfillment setup, clusters, contacts and POS codes, readiness. The "+ add"
  links open a form with the store filled in.
- **Store desk**: hours for coming days, delivery slots, what to order, where an item is, which store serves a postal
  code, which store a POS code means, which stores are in a cluster, readiness.
- **Edit and approve**: `acme.steward` edits and `acme.approver` approves (*Approvals*).
- **Intern guide**: six exercises (open a store, Christmas hours and trucks, replenishment in whole cases, layout and
  shelf space, which store serves an online order, clusters and POS codes).

## 5. API tests

```bash
cd tools/api-testing && ./run-store-master-service.sh
```

**Coverage** (174 requests):
- tokens, including the service's own token for the three owner services and two enterprise-service test clients;
- tenant scope and roles; the template store formats;
- the read models on the seeded stores: profile, Christmas hours, open-now in Europe/London, delivery slots with a
  cancelled truck, replenishment (84 in cases of 12, the Christmas truck skipped, no order above the reorder point),
  item locations, which store serves a postal code (priority, longest prefix, TEMP_CLOSED, GB postal codes), POS code,
  cluster, readiness, overview, validate;
- a new store on a STORE facility the run creates in enterprise-service, through its whole life cycle: facility, type
  and time-zone checks, readiness, hours, supply, receiving limits, deliveries inside receiving hours, layout, the
  assortment and stock levels checked with item-service (case pack), shelf capacity, pickup, capabilities and their
  prerequisites, service regions and the lookup that finds the new store, a closed day, clusters, contact with redacted
  history, POS code, locked and dependent records, its own readiness, replenishment and profile;
- template propagation, polling audit-service for the events.

reference-data-, enterprise- and item-service must be running. The report is
`tools/api-testing/reports/store-master-service.html`. Read-model tests use fixed dates in December 2026 against the
seeded schedules and exceptions.

**Re-runnable**: each run uses its own codes and leaves behind, in enterprise-service, the STORE facility
`STORE-PM-<run>`, and here store `PM-<run>` (BOPIS for postal prefix `Q<run>`, which matches no real postal code),
clusters `PMR-<run>` / `PMR2-<run>` and a template store format `TPL-<run>` (copied to GLOBEX). The seeded stores are
only read.

## 6. Troubleshooting

| Symptom | Cause / fix |
|---|---|
| `401 AUTHENTICATION_REQUIRED` with a valid token | token lacks audience `scm-store-master-service`: import step 1, use an `scm-test-store-*` client |
| `503 REFERENCE_SERVICE_UNAVAILABLE` / `ENTERPRISE_…` / `ITEM_SERVICE_UNAVAILABLE` | that service is down, or `scm-store-master-service` is not in Keycloak (step 1); the log says which. Locally you may set `SCM_REMOTE_VALIDATION_ENABLED=false` |
| `422 INVALID_REFERENCE` | the facility, organization, item, assortment or country does not exist or is not ACTIVE for the tenant in its owner service |
| `422 FACILITY_NOT_A_STORE` / `TIME_ZONE_MISMATCH` | the facility is not of type STORE in enterprise-service, or its time zone differs; leave `timeZone` empty |
| Demo stores' facilities unknown in enterprise-service | step 2 was skipped: enterprise-service still runs a jar without the new STORE facilities |
| `422 STORE_NOT_READY` | an OPEN store needs customer hours and a supply source (drafts are enough) before it is approved |
| `422 OUTSIDE_RECEIVING_HOURS` | the slot does not fit an ACTIVE-or-draft RECEIVING window of that weekday |
| `422 CASE_PACK_MISMATCH` / `NO_CASE_PACK` | the order multiple of a case-only item is not whole cases of its ACTIVE CASE packaging |
| `422 PICKUP_NOT_CONFIGURED` / `NO_FULFILLMENT_HOURS` / `NO_RETURNS_AREA` | set up what the capability needs before switching it on |
| `422 CAPABILITY_NOT_ENABLED` on a region | switch the capability on (and approve it) first |
| `409 *_OVERLAP` / `*_TAKEN` / `*_EXISTS` | another live record covers it; end or change that one first |
| `409 IN_USE` on deactivate | ACTIVE records depend on it (delivery slots of a source, regions of a capability, shelves of an area, the capabilities and regions of a store) |
| `403 TENANT_NOT_PROVISIONED` | the tenant is not ACTIVE on the platform yet (INITECH is PENDING) |
| Hibernate `Schema-validation` error at start | the DB differs from `V1`; this service owns only `scm_store_db` - never edit it by hand |
| Events not in the audit UI | outbox counts on the *Overview* page (platform users); `FAILED` rows carry `last_error` |
