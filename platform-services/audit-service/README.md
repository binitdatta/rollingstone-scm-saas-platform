# audit-service

Central, append-only audit trail of the Rollingstone SCM platform (catalog capabilities SEC-014 Authentication Audit,
SEC-015 Authorization Audit, SEC-016 Administrative Audit, SHR-009 Business Audit Trail, AIG-010 AI Execution Audit).
Every service records its own facts; this service aggregates, protects, searches and exports them.
How to run it: [RUNBOOK.md](RUNBOOK.md).

## Where events come from

| Source | How | Notes |
|---|---|---|
| Any service | Kafka topic `scm.audit.events.v1` (owned and created here, 6 partitions) | Canonical envelope, see `ingestion/AuditEnvelope.java` |
| platform-management-service | Kafka topic `scm.platform.events.v1` (its outbox) | Mapped to BUSINESS / CONFIGURATION / ADMINISTRATION |
| Keycloak | Admin REST API, polled every 30 s by client `scm-audit-collector` | Logins, login failures, logouts; admin changes. Session ids are hashed; admin representations are not collected |
| Producers without Kafka (e.g. Python agents) | `POST /api/v1/audit-events`, role `audit-writer` | Same contract, same idempotency |
| This service | Self-audit | Every search, read, export, governance change and access denial |

## Guarantees

- **Stored once.** Kafka receipts keyed by (cluster, topic, partition, offset) plus a unique `event_id`. Replays and producer retries are harmless.
- **Never blocks.** A message that can never be stored is parked in `audit_ingestion_failure` (coordinates, error, payload hash - never the payload) and the partition moves on. Operators retry (re-read from Kafka at the offset) or discard it with a reason.
- **Never lost.** If MySQL is down, the listener backs off (up to 1 min) and retries the same record forever; offsets are committed only after the database commit.
- **Not editable.** Triggers reject UPDATE and DELETE on every evidence table (`V2__append_only_guards.sql`), and the JPA entities are `@Immutable`.
- **Provable.** SHA-256 over a canonical JSON form of each record, stored at ingestion and recomputed on every read.
- **Redacted.** Fields named like password, secret, token, credential, api key are masked before storage.

## Who may do what

| Capability | auditor | security-admin | platform-admin | tenant-admin | platform-support | audit-writer |
|---|---|---|---|---|---|---|
| Search / read events | all, or own tenant if the token has `tenant_id` | all | all | own tenant | - | - |
| See RESTRICTED events | yes | yes | - | - | - | - |
| Evidence exports | yes | yes | yes | - | - | - |
| Retention policies, legal holds (write) | - | yes | yes | - | - | - |
| Ingestion monitor | - | yes | yes | - | read only | - |
| Write events over REST | - | - | - | - | - | yes |

Enforced three times: URL rules (`SecurityConfig`), `@PreAuthorize` (`Roles`), and data scope (`AuditAccessPolicy`).
Another tenant's event or a RESTRICTED event you may not see is a **404**, not a 403.

## API (all under `/api/v1`, bearer token with `aud` = `scm-audit-service`)

| Method | Path | Purpose |
|---|---|---|
| GET | `/audit-events` | Search: time window (default 24 h, max 92 days), filters, keyset cursor |
| GET | `/audit-events/{eventId}` | Full event, Kafka receipts, integrity verification |
| GET | `/audit-events/stats` | Counts by category, outcome, source |
| POST | `/audit-events` | Write an event (201 new, 200 already stored) |
| GET/POST/PATCH | `/retention-policies`, `/retention-policies/{code}`, `/retention-policies/preview` | Retention |
| GET/POST | `/legal-holds`, `/legal-holds/{code}/release` | Legal holds (release needs a second person) |
| GET/POST | `/exports`, `/exports/{id}`, `/exports/{id}/download` | JSONL.gz exports with SHA-256, 24 h TTL |
| GET/POST | `/ingestion/lag`, `/ingestion/failures`, `/ingestion/failures/{id}/retry`, `/ingestion/failures/{id}/discard`, `/ingestion/keycloak/poll` | Operations |
| GET | `/me` | Your identity, scope and capabilities here |

Not built yet: archiving to object storage and purging past retention. The schema (`audit_archive_manifest`) and the
retention preview are ready for it.
