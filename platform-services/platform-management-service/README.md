# platform-management-service

The SaaS **control plane** of Rollingstone SCM. Every other service uses the tenant public UUID published here
as its tenant key.

| | |
|---|---|
| Capabilities | SaaS-001..012 (tenant registry, lifecycle, plans, subscriptions, entitlements, configuration, feature flags, identity providers, data placement), MDM-001..005 (enterprise / legal entity / division hierarchy, business units, principal access) |
| Port | `7101` (UI + REST) |
| Database | `scm_platform_db` on MySQL 8.x (standalone, `localhost:3306`). Flyway uses `scm_platform_owner` (DDL); the app uses `scm_platform_app` (DML only) over TLS. |
| Events | Kafka topic `scm.platform.events.v1` (6 partitions, key = aggregate id), published through a transactional outbox |
| Security | Keycloak 26.2.5 (standalone, `localhost:8080`) realm `rollingstone-scm`: JWT resource server for `/api/**`; OIDC login (code + PKCE) for the UI |
| Stack | Java 21, Spring Boot 4.2.0, Spring Security 7.2, Hibernate 7.4, Flyway 12, Thymeleaf 3.1 + Layout Dialect, Jackson 3 |

## Run it locally

```bash
# 1. One-time setup (see infrastructure/README.md): secrets in infrastructure/.env, then
cd infrastructure
./mysql/setup-standalone.sh            # databases + accounts on your MySQL (localhost:3306)
python3 keycloak/render-realm.py       # then import keycloak/generated/rollingstone-scm-realm.json at localhost:8080/admin
docker compose up -d                   # Kafka only (localhost:9094)
cd ..

# 2. The service (profile 'local' loads the demo seed: ACME, GLOBEX, INITECH)
cd platform-services/platform-management-service
mvn -DskipTests package && java -jar target/platform-management-service-1.0.0-SNAPSHOT.jar
```

| Open | What you get |
|---|---|
| http://localhost:7101/ | Public landing page, then **Sign in with Keycloak** |
| http://localhost:7101/ui/guide | Step-by-step demo exercises for interns |
| http://localhost:7101/swagger-ui.html | OpenAPI. Use **Authorize** with a bearer token. |
| http://localhost:8080/admin/rollingstone-scm/console/ | Keycloak admin console for the realm |

Demo users (password = `SCM_DEMO_USER_PASSWORD` in `infrastructure/.env`):

| User | Role | Tenant |
|---|---|---|
| `platform.admin` | `platform-admin` | none |
| `platform.support` | `platform-support` | none |
| `acme.admin` | `tenant-admin` | ACME |
| `acme.viewer` | `tenant-viewer` | ACME |
| `globex.admin` | `tenant-admin` | GLOBEX |

The service starts only if MySQL is reachable and the `rollingstone-scm` realm exists in Keycloak, because Flyway and OIDC discovery both run at startup. Other hosts or ports can be set with `SCM_MYSQL_HOST`, `SCM_MYSQL_PORT`, `SCM_KEYCLOAK_ISSUER` and `SCM_KAFKA_BOOTSTRAP`.

## Tests

```bash
mvn verify                                        # 63 tests: unit + integration on throwaway MySQL 8.4 + Kafka containers (Testcontainers, needs Docker)
../../tools/api-testing/run-platform-management.sh  # Postman collection via newman against the running service
```

| Suite | What it proves |
|---|---|
| `DomainRulesTest` | Tenant state machine, lifecycle rules, outbox back-off, If-Match parsing |
| `SchemaValidationIT` | Flyway applies the DBA schema; Hibernate `validate` accepts every entity; the seed loads and is safe to re-run |
| `TenantApiIT` | 401/403/404 behaviour, tenant isolation, authorization before validation, idempotency replay and misuse, 428/412 optimistic locking, correlation id |
| `TenantLifecycleIT` | PROVISION fails without a subscription, then succeeds; suspend / resume / decommission; 409 for concurrent commands; read-only after decommission |
| `TenantDataApiIT` | Organization hierarchy rules and cycle detection, settings upserts, subscription overlap, trusted issuers, catalog, placement, outbox re-drive |
| `OutboxRelayIT` | Committed events reach a real Kafka broker with envelope, key and headers; rolled-back ones never do |
| `UiIT` | Every page renders per role; CSRF, CSP and frame headers; idempotent form submit; field errors |

The Postman collection (`postman/platform-management-service/`) has 68 requests and 187 assertions. It covers:
- Keycloak client_credentials tokens for 5 test clients, plus a wrong secret
- the security negatives
- the full tenant lifecycle, with job polling
- hierarchy rules, settings and the outbox

Secrets are injected from `.env` at run time and never stored in the collection.

## API (all under `/api/v1`, JSON, errors as RFC 9457 `application/problem+json`)

| Resource | Methods | Who |
|---|---|---|
| `/me` | GET | anyone authenticated |
| `/modules`, `/plans`, `/plans/{plan}/modules/{module}` | GET; POST / PUT / DELETE | read: any role; write: platform-admin |
| `/tenants` | GET (paged, `status`, `q`); POST (**Idempotency-Key**) | read: any role, tenant users see only their tenant; create: platform-admin |
| `/tenants/{id}` | GET (ETag); PUT (**If-Match**) | platform-admin writes |
| `/tenants/{id}/lifecycle-jobs` | POST `{"operation": PROVISION\|SUSPEND\|RESUME\|DECOMMISSION}`, returns **202** (Idempotency-Key); GET; GET `/{jobId}` | platform-admin |
| `/tenants/{id}/organizations[/{orgId}[/business-units]]`, `/business-units[/{buId}]` | GET, POST, PUT (If-Match) | write: platform-admin, tenant-admin |
| `/tenants/{id}/subscriptions[/{id}]`, `/entitlements[/{module}]` | GET, POST, PUT | write: platform-admin |
| `/tenants/{id}/configurations/{key}`, `/feature-flags/{code}` | GET; PUT = upsert (201 create, 200 update with If-Match) | write: platform-admin, tenant-admin |
| `/tenants/{id}/identity-providers[/{id}]` | GET, POST, PUT | write: platform-admin |
| `/tenants/{id}/principals[/{id}[/organization-access/{orgId}]]` | GET, POST, PUT, DELETE | write: platform-admin, tenant-admin |
| `/tenants/{id}/data-placements[/{service}]` | GET, PUT | platform staff only |
| `/outbox/events`, `/outbox/stats`, `/outbox/events/{id}/retry` | GET; POST | platform staff; retry: platform-admin |

### Status codes clients must handle

| Code | Meaning |
|---|---|
| 400 | `VALIDATION_FAILED` (with `violations[]`) or `MALFORMED_REQUEST` |
| 401 | No token, or an invalid one |
| 403 | Authenticated, but the role is missing |
| 404 | Missing **or belongs to another tenant** (never revealed) |
| 409 | Conflict, e.g. `TENANT_CODE_EXISTS`, `JOB_ALREADY_RUNNING`, `SUBSCRIPTION_OVERLAP` |
| 412 | `VERSION_MISMATCH`: stale If-Match |
| 422 | Business rule, e.g. `OPERATION_NOT_ALLOWED`, `ORGANIZATION_CYCLE`, `IDEMPOTENCY_KEY_REUSED` |
| 428 | `IF_MATCH_REQUIRED`, `IDEMPOTENCY_KEY_REQUIRED` |

Every response carries `X-Correlation-Id`. Send your own to trace a request across services.

## Patterns worth studying

- **Three layers of authorization.**
  1. URL rules in the filter chain refuse platform-only calls before the body is even parsed.
  2. `@PreAuthorize` on every service method, shared by the API and the UI.
  3. `TenantAccessPolicy`: the tenant comes from the `tenant_id` token claim. A foreign tenant is a 404.
- **Durable lifecycle jobs.**
  - `ProvisioningWorker` claims jobs with `FOR UPDATE SKIP LOCKED`, so replicas never double-run one.
  - Each step's work and its status commit together.
  - Steps are idempotent, transient errors are retried, and business failures stop the job with the reason.
  - Stale RUNNING jobs are re-queued.
- **Transactional outbox.** Business rows and their events commit in one MySQL transaction. `OutboxRelay` publishes them with exponential back-off, delivering at least once. Consumers must deduplicate on `eventId` (the `processed_event` table exists for that).
- **Idempotency keys.**
  - The key is reserved in its own transaction, then the command runs and the key is completed atomically.
  - A replay returns the original result.
  - The same key with a different body is a 422.
  - The UI generates a hidden key per form, so a double submit is harmless.
- **Optimistic locking.** `row_version` maps to `@Version`, exposed as a strong ETag, and updates require `If-Match`.

## Note on `organization` self-parent CHECK

The original `database/scm_platform_db.sql` had
`CHECK(parent_organization_id IS NULL OR parent_organization_id <> organization_id)`. MySQL 8.0.16+ rejects that with
**error 3818** ("Check constraint cannot refer to an auto-increment column").

That CHECK was removed from both `database/scm_platform_db.sql` and `V1__baseline_platform_schema.sql`, and both files carry
a comment explaining why. `OrganizationService` enforces the rule, plus full cycle detection, which a CHECK can't express.
`TenantDataApiIT` covers it. On a fresh MySQL 8.4 the fixed SQL file produces exactly the same schema as Flyway:
`mysqldump --no-data` of both is identical.
