# api-gateway - runbook

Port **7100**. Database **scm_gateway_db** (created on first start). Needs MySQL 3306, Keycloak 8080, Kafka 9094.
platform-management-service (7101) and audit-service (7102) are the services behind it.

## 1. One-time: add the gateway clients and users to Keycloak

The gateway needs new clients (`scm-api-gateway`, `scm-gateway-web`, demo caller apps, test clients), the group
`integration-administrators` and one demo user (`integration.admin`). Your existing realm is not changed otherwise.

```bash
python3 infrastructure/keycloak/render-realm.py
```

This writes `infrastructure/keycloak/generated/rollingstone-scm-gateway-additions.json` (secrets from `infrastructure/.env`).

Keycloak admin console → realm **rollingstone-scm** → **Realm settings** → **Action** (top right) → **Partial import**
→ Browse the file above → *If a resource exists*: **Skip** → **Import**. Expect: 13 clients, 12 users, 1 group added.

## 2. Start

```bash
cd platform-services/api-gateway
mvn -q -DskipTests package
java -jar target/api-gateway-1.0.0-SNAPSHOT.jar
```

Start it from this folder (it reads `../../infrastructure/.env`). A healthy first start logs:

- Flyway: `Successfully applied 3 migrations to schema scm_gateway_db` (schema, PLATFORM scope, local demo configuration)
- `Local profile: published the seeded gateway configuration of PLATFORM / ACME / GLOBEX as revision 1`
- `Tenant ACME now enforces gateway revision 1` (and PLATFORM, GLOBEX)
- `gateway-tenant-sync: partitions assigned` then one `Tenant ... gateway status ...` line per tenant event on Kafka
- `Started ApiGatewayApplication`

## 3. Use it

- UI: http://localhost:7100 - sign in as `integration.admin`, `security.admin` or `platform.admin`
  (password `SCM_DEMO_USER_PASSWORD` in `infrastructure/.env`)
- Intern guide: http://localhost:7100/ui/guide
- Management API docs: http://localhost:7100/swagger-ui.html
- Proxied APIs: `http://localhost:7100/api/platform/...` → platform-management-service `/api/...`,
  `http://localhost:7100/api/audit/...` → audit-service `/api/...` (bearer token with audience `scm-api-gateway`)
- Browser calls with your login session: http://localhost:7100/bff/platform/v1/me

## 4. API tests

```bash
tools/api-testing/run-api-gateway.sh
```

Report: `tools/api-testing/reports/api-gateway.html`. The run changes ACME's configuration and rolls it back; it
leaves one extra route (`platform-plans`) in ACME's working copy and one rejected GLOBEX revision - both harmless.

## 5. Troubleshooting

| Symptom | Cause / fix |
|---|---|
| Token request for `scm-gateway-*` / `scm-test-gateway-*` returns 401 `invalid_client` | Step 1 not done, or `.env` changed after the import |
| UI login: `Invalid parameter: redirect_uri` | `scm-gateway-web` missing in Keycloak (step 1) |
| `401 UNTRUSTED_ISSUER` | The token lacks audience `scm-api-gateway`, or comes from an issuer the tenant does not trust |
| `403 TENANT_NOT_ONBOARDED` | The tenant has no published revision yet: add routes and consumers, propose, approve, publish |
| `403 UNKNOWN_CONSUMER` / `ROUTE_NOT_GRANTED` | Register the client (`azp`) as an API consumer of the tenant and grant the route - then publish |
| A change in the UI has no effect | It is in the working copy only. Propose a revision, have a second person approve it, publish it |
| `409 REVISION_PENDING` | A DRAFT or APPROVED revision exists: publish or reject it first |
| `502 UPSTREAM_UNAVAILABLE` | The service behind the route is down (check 7101 / 7102) |
| `503 CIRCUIT_OPEN` | Repeated upstream failures; the breaker closes again by itself after 30 s once calls succeed |
| `Port 7100 was already in use` | Another copy is running: `lsof -nP -iTCP:7100 -sTCP:LISTEN` |
