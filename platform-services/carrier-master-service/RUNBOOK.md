# carrier-master-service - runbook

**Local stack**
- MySQL on 3306 and Keycloak on 8080 (standalone).
- Kafka in Docker (`localhost:9094`).
- platform-management-service on 7101 and audit-service on 7102 (tenant events and the audit trail).
- reference-data-service on 7103: countries (carrier registration, sites, zones) and currencies (contracts, rates,
  insurance) are checked there.
- enterprise-service on 7104: the facility a carrier site serves (`DC-CHI`) is checked there.

## 1. One-time: add the carrier clients to Keycloak

New clients:
- `scm-carrier-master-service`: the audience of this API, and also this service's own identity when it calls
  reference-data- and enterprise-service. It uses client credentials; its token carries audiences
  `scm-reference-service` and `scm-enterprise-service`; its role is platform-support.
- `scm-carrier-master-web`: the UI login, for ports 7109 and 17109.
- 10 test clients `scm-test-carrier-*`.

No new people or roles: `acme.steward`, `acme.approver`, `mdm.steward` and the others are used.
The secrets were generated into `infrastructure/.env`.

```bash
python3 infrastructure/keycloak/render-realm.py
```

To import:
1. Open the Keycloak admin console, realm **rollingstone-scm**.
2. Go to **Realm settings** → **Action** → **Partial import**.
3. Browse to `infrastructure/keycloak/generated/rollingstone-scm-carrier-additions.json`.
4. Set *If a resource exists* to **Skip**, then click **Import**.

Expect 12 clients and 11 users (all service accounts) to be added.

## 2. Start

```bash
tools/scm-services.sh start carrier
```

or by hand:

```bash
cd platform-services/carrier-master-service
mvn -q -DskipTests package
java -jar target/carrier-master-service-1.0.0-SNAPSHOT.jar
```

Start it from its folder, because it reads `../../infrastructure/.env`. The first start creates `scm_carrier_db` and logs, in order:
- Flyway: `Successfully applied 3 migrations to schema scm_carrier_db` (schema, template equipment and accessorial
  types, demo carriers for ACME and GLOBEX).
- For every ACTIVE tenant found on `scm.platform.events.v1`:
  - `Tenant … carrier status null -> ACTIVE (TenantActivated)`;
  - `Carrier template applied to tenant … (…): 14 rows added {carrier_equipment_type=6, accessorial_type=8}` (0 for ACME
    and GLOBEX, which the seed already gave them).
- `Started CarrierMasterApplication`.

**Check**
- <http://localhost:7109/actuator/health> returns `UP`.
- In the audit UI, source `carrier-master-service`, category CONFIGURATION shows `CarrierTemplateApplied`.

## 3. Use it

Open <http://localhost:7109> and sign in. Every demo user's password is `SCM_DEMO_USER_PASSWORD` in `infrastructure/.env`.

- **Overview**: counts per type, carriers per qualification status, ACTIVE carriers that cannot be tendered to today,
  policies and documents ending within 30 days.
- **Carrier data**: every type, grouped as carriers, services & network, contracts & rates and compliance. A carrier's
  record links to its **profile**: sites, contacts, fleet, integrations, services with limits, lanes with rate cards,
  contracts with rates, accessorials and fuel surcharge, insurance and documents with days left, and whether freight
  can be tendered today. The "+ add" links open a form with the carrier filled in.
- **Shipping desk**: rate shopping between two postal codes (weight, pallets, hazmat, cold chain, fuel index,
  accessorials), which zone a postal code falls in, a carrier's readiness on a day, compliance ending within 60 days.
- **Edit and approve**: `acme.steward` edits and `acme.approver` approves (*Approvals*).
- **Intern guide**: six exercises (onboard and qualify a carrier, rate shopping, a carrier loses its insurance,
  contracts and rate cards, zones and lanes, capacity, hazmat and integrations).

## 4. API tests

```bash
cd tools/api-testing && ./run-carrier-master-service.sh
```

**Coverage** (170 requests):
- tokens, including the service's own token for the two owner services;
- tenant scope and roles; the template equipment types;
- the read models on the seeded carriers: profile, readiness (SUSPENDED, DRAFT, no contract in 2028, insurance ending),
  zone lookup, rate shopping (fuel and liftgate, cold chain, a parcel by weight bracket, hazmat, a distance minimum in
  GBP, input errors), compliance ending, qualification overview, validate;
- a new carrier through its whole life cycle: readiness, contact with redacted history, idempotent replay, service and
  its mode, a site checked against enterprise-service, insurance and operating authority that make it APPROVED, a
  contract that cannot be approved before that, zones with postal prefixes, a lane and carrier lane, a rate card with
  tiers, liftgate and fuel surcharge, its own rate shop (780.00), fleet and capacity, limits with hazmat, an integration
  profile with vault references, locked and immutable fields, a contract that cannot be deactivated under its rates, a
  cancelled cargo policy that suspends it and takes it out of rate shopping, and its reactivation;
- template propagation, polling audit-service for the events.

reference-data-service (7103) and enterprise-service (7104) must be running. The report is
`tools/api-testing/reports/carrier-master-service.html`. Rate-shop tests use ship date 2026-12-18 and the 2026-2027
seeded contracts: they hold until those end.

**Re-runnable**: each run uses its own codes and leaves behind carrier `PM<run>` with zones `ZO-<run>` / `ZD-<run>`,
lane `L-<run>` and contract `PM<run>-26`, and a template equipment type `TPL-<run>` (copied to GLOBEX). The seeded
carriers are only read.

## 5. Troubleshooting

| Symptom | Cause / fix |
|---|---|
| `401 AUTHENTICATION_REQUIRED` with a valid token | token lacks audience `scm-carrier-master-service`: import step 1, use an `scm-test-carrier-*` client |
| `503 REFERENCE_SERVICE_UNAVAILABLE` / `ENTERPRISE_SERVICE_UNAVAILABLE` | that service is down, or `scm-carrier-master-service` is not in Keycloak (step 1); the log says which. Locally you may set `SCM_REMOTE_VALIDATION_ENABLED=false` |
| `422 INVALID_REFERENCE` | the country, currency or facility does not exist or is not ACTIVE for the tenant in its owner service |
| `422 CARRIER_NOT_READY` | the carrier needs a contact and a service before it is approved |
| `422 CARRIER_NOT_QUALIFIED` on a contract | approve CARGO and AUTO_LIABILITY insurance in force and an OPERATING_AUTHORITY first |
| Qualification `SUSPENDED` | a required policy or the authority was deactivated; approve a new one (or reactivate) |
| Readiness `QUALIFICATION_GAP` while APPROVED | a policy or document ran out on its own; add the renewal |
| Rate shop `NO_RATE` | no ACTIVE rate card valid on the ship date under an ACTIVE contract in force |
| Rate shop `NO_TIER` | no band of the rate card covers the weight (kg), distance (km) or pallets |
| `409 POSTAL_PREFIX_TAKEN` | another live zone of the country has that prefix; a code belongs to the longest matching prefix |
| `409 *_OVERLAP` | another record of the same kind covers part of the period or band; end it first |
| `422 EXCEEDS_FLEET` / `FLEET_BELOW_COMMITMENTS` | committed loads of a day exceed the ACTIVE fleet of that equipment type |
| `409 IN_USE` on deactivate | ACTIVE records depend on it (contracts and lanes of a carrier, rates of a contract, carrier lanes of a lane) |
| `403 TENANT_NOT_PROVISIONED` | the tenant is not ACTIVE on the platform yet (INITECH is PENDING) |
| Hibernate `Schema-validation` error at start | the DB differs from `V1`; this service owns only `scm_carrier_db` - never edit it by hand |
| Events not in the audit UI | outbox counts on the *Overview* page (platform users); `FAILED` rows carry `last_error` |
