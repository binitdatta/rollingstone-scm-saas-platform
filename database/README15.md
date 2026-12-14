# Rollingstone SCM — schemas 134–143

MySQL 8.0.16+ / 8.4 target. Execute each SQL file once on an empty schema, with migration credentials; use separate least-privilege runtime accounts. Six shared infrastructure tables copied from schema 124. Tenant-scoped foreign keys are not a substitute for authorization. External references are logical and must be validated by the owning service. All timestamps UTC. State transitions, aggregate membership, version checks, effective-date overlaps and concurrent reservations require application enforcement. Use transactional outbox/inbox and idempotent commands, with reconciliation of ambiguous external outcomes. UUIDs are binary(16); use consistent conversion. Quantities need canonical units or explicit UOM mappings. No previous schema is modified.

## Ownership and mandatory invariants

| Database | Boundary and invariants |
|---|---|
| workload_balancing | WES and task service own executable tasks; this service owns release plans and capacity claims. Lock pool buckets and task claims atomically; release claims only after confirmed completion/cancellation. Validate same facility and plan membership. |
| labor_standards | Own engineered standards and measurement methodology, not payroll or employment decisions. Validate effective dating, allowance totals, study provenance and version membership; independently review standards. |
| workforce_scheduling | Own planned rosters; labor service owns actual attendance. Validate worker availability, qualifications, nonoverlapping shifts, rest and applicable employment rules, and publish only approved feasible plans. |
| load_optimization | Own proposed placements and axle estimates, not shipping execution. Canonical dimensions/weight, no overlapping placements, verify payload, load distribution and securement with qualified personnel before loading. |
| route_optimization | Own proposed routes; TMS owns committed loads. Enforce time windows, driver constraints, capacity, stop uniqueness across routes and matrix version membership. Solver feasibility must be independently checked. |
| carrier_tendering | Own tender exchanges and booking coordination; TMS owns load commitment. Serialize award/booking claims before external dispatch, prevent parallel awards, reconcile ambiguous carrier responses, cancel only on confirmed outcomes. |
| delivery_management | Own delivery appointment workflow and evidence metadata; TMS/last mile owns operational shipment state. Protect proof artifacts in external storage; verify recipient authorization and cumulative delivered quantities, reconcile changes and avoid duplicate confirmations. |
| reverse_logistics | Own return transportation and custody coordination; Returns owns RMA and disposition, inventory owns physical receipts. Enforce cumulative authorized quantities, exclusive package claims, and receipt reconciliation. |
| product_recall | Own recall campaign and recovery coordination; Quality owns disposition and Inventory owns holds. Trace source versions, deduplicate overlapping scope, escalate missing trace data, verify recovery before closure. No automatic release of affected stock. |
| supplier_quality | Own supplier inspection workflow and corrective actions; Quality owns final disposition and Inventory owns holds. Verify sampling plan, characteristic membership, approval and evidence; never release solely on missing test data. |

Existing overlapping tables in WES, labor, shipping, TMS, last mile, returns and quality are unchanged. Before extraction, define a single authoritative writer, backfill, reconcile and cut over ownership; keep projections read-only. These are design baselines, not tested production deployments. Original 757-capability traceability remains outstanding.
