# Rollingstone SCM — schemas 74–83
MySQL 8.0.16+ / 8.4 baseline migrations for empty databases. Shared infrastructure tables copied from schema 64. Tenant IDs use ASCII binary collation; domain IDs are unsigned BIGINT. All local business relations are tenant scoped. No cross-database foreign keys.

## Ownership and execution
These services persist domain agent cases, observations, options, recommendations, action proposals and confirmed outcomes. Agent registry, orchestration, model calls, tool contracts, approvals, budgets and audit remain owned by schemas 64–73. External references must be validated through authorized APIs; no direct writes to transactional business databases. Use fresh service identity and delegated identity where applicable. Never store raw tokens or secrets. Evidence and action payload references must point to access-controlled storage; verify hashes. Data minimization and retention apply.

## Mandatory implementation invariants
- Validate tenant and facility entitlement at every request, retrieval and dispatch; composite foreign keys are not row-level security.
- Lock the case and validate local aggregate membership (e.g. evidence belongs to the same case as a recommendation, options belong to the referenced risk). Verify source version and freshness immediately before dispatch. Reject expired proposals, stale or revoked approvals, mismatched hashes and unauthorized scopes.
- Canonicalize exact action parameters and target before hashing. Approval service consumes grants atomically and target service enforces idempotency. One dispatch per action; retry using the same command UUID; do not treat timeout as failure until reconciled. Record outbox and domain changes atomically. Outcome events must be authenticated, deduplicated and correlated to command and target. Never infer transaction success from LLM text.
- Domain-specific quantities, costs and forecasts are observations or recommendations, not stock commitments or financial postings. Use deterministic optimization and domain validation; do not auto-approve consequential actions. Financial corrections require segregation of duties. Supplier/customer messages require recipient and content policy checks. Prevent cascading agent actions through bounded execution and policy gates.
- Status fields are generic execution states, with domain-specific transition rules in application code. Dates are UTC except business DATE values, which use facility/business calendars. Mandatory external IDs may require upstream materialization before inserting records; use separate workflow paths where references are unavailable. Confidence values are estimates, not calibrated probabilities unless validated.
- Published recommendations, approval evidence, dispatch identities and outcome history should be immutable through restricted privileges and application logic. Apply retention and external audit protections.
- Test migrations, cross-tenant denial, stale approvals, concurrency, replay, failure recovery, and performance on actual MySQL before production. No live server was available.

## Catalog
- 74: `scm_ai_procurement_db.sql` — 31 tables
- 75: `scm_ai_supplier_db.sql` — 31 tables
- 76: `scm_ai_inventory_db.sql` — 31 tables
- 77: `scm_ai_warehouse_replenishment_db.sql` — 31 tables
- 78: `scm_ai_wave_db.sql` — 31 tables
- 79: `scm_ai_fulfillment_db.sql` — 31 tables
- 80: `scm_ai_transportation_db.sql` — 31 tables
- 81: `scm_ai_store_replenishment_db.sql` — 31 tables
- 82: `scm_ai_financial_db.sql` — 31 tables
- 83: `scm_ai_control_tower_db.sql` — 31 tables
