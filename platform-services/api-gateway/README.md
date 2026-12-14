# api-gateway

The single front door of the Rollingstone SCM platform (spec: INT-001, SaaS-004, SEC-010). Built on
**Spring Cloud Gateway Server WebMVC** (Spring Boot 4.2, Spring Cloud 2026.0), with routes that are not static YAML but
per-tenant configuration stored in MySQL and changed under four-eyes control.

How to run it: [RUNBOOK.md](RUNBOOK.md).

## What it does

| Path | Who | What |
|---|---|---|
| `/api/**` | API clients with a bearer token | Proxied to a service after the checks below |
| `/bff/**` | Browsers signed in to the gateway UI | Proxied with the session's access token (cookie never forwarded) |
| `/gateway/api/v1/**` | Gateway administrators (token audience `scm-api-gateway`) | Management API |
| `/ui/**` | Same, through Keycloak login | Thymeleaf UI |

### The request pipeline (`runtime/GatewayHandler`)

1. **Token**: signature, expiry, issuer - only issuers that some tenant trusts in its *published* configuration (multi-issuer).
2. **Tenant** from the `tenant_id` claim (absent = platform staff, pseudo-tenant `PLATFORM`): must have a published revision and be ACTIVE.
3. **Issuer + audience** trusted by that tenant → else `401 UNTRUSTED_ISSUER`.
4. **Route**: first match by `route_order` on method, `PathPattern` and optional host → else `404 ROUTE_NOT_FOUND` / `405`.
5. **Consumer**: the token's `azp` is a registered, enabled API consumer of the tenant, granted the route (default deny).
6. **Network** rules (CIDR allow/deny, priority) and **browser Origin** against the tenant's CORS list.
7. **Scopes** the route requires.
8. **Rate limit** (token bucket; key TENANT, CLIENT, SUBJECT or IP) → `429` + `Retry-After`.
9. **Filters** (Spring Cloud Gateway functions): `STRIP_PREFIX`, `REWRITE_PATH`, `REMOVE_HEADER`, `REQUEST_SIZE`,
   `RETRY`, `CIRCUIT_BREAKER` (Resilience4j), then the upstream with its own connect / response timeouts.

The token is forwarded unchanged and validated again by the service (defense in depth). Every refusal in steps 2-8 is
an `AUTHORIZATION / GatewayAccessDenied` audit event (429s at most once per bucket per minute).

### Configuration as revisions

Edits change a tenant's **working copy** (the tables). `POST .../revisions` validates it and freezes it as an immutable
JSON snapshot (`DRAFT`); a **different person** approves it (`security-admin` or `platform-admin`); `platform-admin` or
`integration-admin` publishes it. Each instance polls every 5 s and swaps a tenant's compiled routes atomically.
Rollback = publish an older revision. Every step is a `CONFIGURATION` audit event, written in the same transaction
(outbox → `scm.audit.events.v1`).

### Tenant status from Kafka

`tenantsync/TenantSyncListener` consumes `scm.platform.events.v1`: a suspended or decommissioned tenant is refused at
the edge within seconds (`TENANT_SUSPENDED`, `TENANT_DISABLED`). Inbox deduplication via `processed_event`.

## Roles

| Capability | platform-admin | integration-admin | security-admin | platform-support | tenant-admin |
|---|---|---|---|---|---|
| Read configuration, revisions, runtime | all | all | all | all | own tenant |
| Edit working copy, propose | ✓ | ✓ | | | |
| Approve / reject (not own proposal) | ✓ | | ✓ | | |
| Publish / roll back | ✓ | ✓ | | | |
| Upstream registry | ✓ | | | | |

## POC shortcuts (documented on purpose)

- **Rate limits are in memory** per instance (no Redis): with N instances a client gets up to N × the rate; counters
  reset on restart. Production: a shared store, or rate / N per instance.
- **Circuit breakers are per instance** too.
- The client IP is the TCP peer (`X-Forwarded-For` is not trusted); behind a load balancer configure trusted proxies.
- `REQUEST_SIZE` checks `Content-Length`; chunked bodies are not counted.
- The local profile publishes the seeded configuration as revision 1 without four eyes (`config/DevBootstrap`).

## Code map

| Package | Contents |
|---|---|
| `runtime` | `GatewayHandler` (pipeline), `RuntimeRegistry` (live revisions), `RouteCompiler` (snapshot → SCG filters), `UpstreamRegistry` (per-service HTTP clients), `RateLimiter`, `Cidr`, `Snapshot` |
| `management` | Working copy edits, revisions (four eyes), upstream registry, tenant scope (ABAC), REST controller |
| `model` | JPA entities for `database/scm_gateway_db.sql` (Flyway V1) |
| `tenantsync` | Kafka consumer of platform tenant events |
| `audit`, `outbox` | Audit envelopes → transactional outbox → Kafka |
| `ui` | Thymeleaf UI |
