# Rollingstone SCM SaaS — Schema baselines 09–13

Target: MySQL 8.0.16+ / 8.4 LTS, InnoDB, utf8mb4, UTC sessions. These are non-destructive, run-once baseline migrations for empty service databases. Apply with a privileged migration principal; give each runtime principal access only to its own database. No seed data or passwords are included.

| Sequence | Database | Tables | Ownership |
|---|---|---:|---|
| 09 | scm_customer_db | 25 | Customer, account, address, preferences and privacy metadata |
| 10 | scm_store_db | 26 | Retail store operational configuration, replenishment and fulfillment capabilities |
| 11 | scm_carrier_db | 28 | Carriers, service levels, lanes, rates, contracts and capacity commitments |
| 12 | scm_trading_partner_db | 26 | Partner identity, connectivity, document agreements, mappings and onboarding |
| 13 | scm_purchase_order_db | 30 | Requisitions, purchase orders, schedules, acknowledgments, receipt projections and blanket agreements |

Run in sequence (each command prompts for a password):

```bash
mysql -u root -p < scm_customer_db.sql
mysql -u root -p < scm_store_db.sql
mysql -u root -p < scm_carrier_db.sql
mysql -u root -p < scm_trading_partner_db.sql
mysql -u root -p < scm_purchase_order_db.sql
```

## Consistency and integration

The schemas reuse the exact common tables and tenant identifier convention from the available 04–08 supplier schema: ASCII binary VARCHAR(64) tenant IDs, BIGINT UNSIGNED domain IDs, tenant-scoped composite foreign keys, global unique ID index for auto-increment, optimistic row versions, UTC DATETIME(6), lifecycle and actor metadata. Each database has tenant_registry, external_identifier, business_audit, outbox_event, inbox_event and idempotency_request. Populate tenant_registry through verified platform provisioning/events before inserting tenant data. No cross-database foreign keys. External numeric references must be resolved with tenant context against authoritative service APIs or event projections. Validate the original platform ID contract before rollout.

Enterprise Master owns facility identity/address. Store Master owns store operating configuration, not physical inventory. Carrier Master owns rates/configuration, not active loads. Trading Partner owns integration agreements and endpoints, not supplier legal identity or message delivery logs. Existing supplier/carrier integration profiles are discovery references; designate Trading Partner as authoritative for connection configuration, with projections in source domains. PO owns purchasing commitments; future inbound/inventory services own physical receipts and balances. PO receipt events are a deduplicated projection, not a physical inventory ledger.

## Required application-layer invariants

- Authenticate and authorize tenant, organization, facility and partner scope on every request. MySQL composite keys prevent many cross-tenant relationships but do not provide row-level authorization for SELECT or arbitrary writes. Never trust tenant IDs supplied by callers.
- Customer: enforce account/address ownership, one effective default per address role, consent history and lawful retention; mask and restrict PII in API, audit and event payloads. Detect customer hierarchy cycles.
- Store: validate referenced facility is a store, one active item profile per effective interval, source priorities, shelf allocations, capacity and overlapping windows. Split overnight windows or model them explicitly before use. Store inventory and actual order reservations are separate domains.
- Carrier: enforce rate tier non-overlap, contractual validity, rate currency and measurement units; use documented tariff-specific rating and rounding. Carrier capacity is a commitment, not a live equipment availability ledger.
- Trading partner: enforce allowed endpoint schemes, SSRF protection, approved hosts, TLS, secret vault references, certificate validity, matching mapping/document types and effective periods. Allocate control numbers under a row lock, prevent premature reuse and handle rollover according to partner agreements. Reject unsafe authentication configurations before production activation.
- Purchase orders: lock aggregate or use optimistic version checks, enforce state transitions, approval separation, revision consistency, quantity conservation across line and schedule, receipt/reversal limits, over-receipt tolerance, UOM conversion and currency rounding. Reconcile totals with lines, charges and tax details. Acknowledgment and receipt references must be validated against the appropriate order revision. Blanket releases must not exceed contract limits. Apply receipt projections and inbox/outbox/audit in one local transaction. Cancellation cannot invalidate already received quantities. Never directly adjust WMS inventory here.
- Effective date ranges are inclusive in this baseline; enforce non-overlap with serialized writes or an equivalent concurrency control. Preserve historical commercial snapshots; no hard deletion of referenced or legally retained records. Explicitly implement archival and privacy workflows.
- Write audit and outbox with domain mutations; protect append-only records with restricted grants. Dispatch using bounded leases and retry; expect duplicate delivery, deduplicate consumers, and reconcile. Idempotency state and domain mutation should be coordinated transactionally; expire only after the retry contract allows it.

## Testing and deployment

Static validation checked table counts, referenced columns, type equality and unique parent keys; see VALIDATION.txt. No live MySQL server was available, so execution, query plans, concurrency, load, migration rollback strategy and security tests remain required. Use Flyway versioned migrations (split CREATE DATABASE/USE from service-level migration if provisioning separately), Testcontainers with the exact production MySQL release, and validate strict SQL mode. Establish backup/restore, encryption, monitoring, retention, least-privilege grants and secret rotation before production. No seed fixtures, grants, triggers, stored procedures or application code are supplied.
