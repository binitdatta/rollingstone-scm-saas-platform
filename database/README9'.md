# Rollingstone SCM SaaS — schemas 84–93

Target: MySQL 8.0.16+ / 8.4 LTS, InnoDB. These are initial DDL scripts for empty databases, not repeatable migrations. Use a dedicated migration principal, and separate least-privilege runtime accounts. Apply in numerical order; there are no cross-database FKs. Populate tenant_registry from the trusted platform registry before creating domain rows. The six common infrastructure tables are copied verbatim from scm_scheduler_db.sql (phase 54–63).

## Common transaction and security requirements

- Validate tenant context from authenticated identity and authorization policy; a tenant FK does not implement row-level access control. Verify facility, supplier, legal entity and customer entitlements for logical references.
- Use UTC connections; BIGINT UNSIGNED IDs, binary ASCII tenant identifiers, decimal quantities/amounts, and UUID BINARY(16) with consistent byte order. Use currency-specific rounding and explicit exchange-rate sources. Do not convert money using floating point.
- Use row_version for optimistic locking, SELECT FOR UPDATE for shared quantity/financial/claim invariants, bounded retries for deadlocks, and transactional outbox/inbox. Treat audit, journal, decision and history records as append-only via runtime permissions and service logic. No raw credentials or unmasked payment information in payloads or errors.
- Status codes are domain state-machine values; implement allowed transitions, mandatory fields per state and terminal-state immutability in services. Tenant-composite FKs do not alone guarantee same parent aggregate membership; verify all multi-parent relationships transactionally. Enforce effective date overlaps, aggregate sums, external identifier validity and cross-domain consistency in services.
- Use stable command IDs on retries, leases/fencing for workers, and reconciliation for ambiguous external effects. Schedule retention/archive operations respecting legal holds. Keep large payload bytes in secure object storage.
- These are production-oriented baselines, not production-certified migrations. Static checks cover generated table counts, FK order and target PK/type, and declared index columns. No live MySQL server was available; execute all DDL in MySQL, test negative constraints, concurrency, authorization, migration rollback and performance before deployment.

## Domain ownership and mandatory invariants

## 84. scm_strategic_sourcing_db

Competitive sourcing events, sealed bids, evaluation and awards.

Own sourcing events and awards, not supplier master, contracts or POs. Seal bid amounts until authorized opening; bid lines must not be materialized or visible before opening. Verify revision/lot/bid membership, score weights sum to one, award quantities and supplier eligibility; lock event when activating awards. Dispatch awarded terms to contract or PO APIs with stable command UUIDs.

Domain tables: `sourcing_project`, `sourcing_event`, `event_revision`, `sourcing_lot`, `sourcing_line`, `supplier_invitation`, `supplier_question`, `question_answer`, `bid`, `bid_opening`, `bid_line`, `bid_price_tier`, `bid_charge`, `bid_document`, `criteria_set`, `evaluation_criterion`, `evaluation_run`, `criterion_score`, `bid_comparison`, `negotiation_round`, `negotiation_offer`, `award_plan`, `award_line`, `award_approval`, `active_award`, `award_dispatch`, `sourcing_exception`.

## 85. scm_contract_management_db

Commercial contract authoring, negotiation, execution and obligations.

Own negotiated enterprise contracts and signed versions; Supplier Master contract references and PO blanket agreements are projections or operational releases, not competing authoritative legal documents. Verify signatures against exact content hashes, freeze executed versions, enforce effective dates and aggregate commitment limits, reconcile PO releases and amendments.

Domain tables: `contract_type`, `contract`, `contract_version`, `contract_party`, `contract_scope`, `clause_template`, `contract_clause`, `contract_line`, `contract_price_tier`, `contract_milestone`, `contract_obligation`, `obligation_event`, `contract_review`, `negotiation_comment`, `signature_envelope`, `signature_record`, `executed_version`, `contract_amendment`, `contract_notice`, `renewal_review`, `commitment_balance`, `commitment_event`, `contract_document`, `contract_history`, `contract_exception`.

## 86. scm_supplier_risk_db

Supplier risk assessment, performance, monitoring and remediation.

Own risk assessments and performance evidence; Supplier Master owns supplier status, Quality owns quality dispositions. Screening matches are candidates, never automatic proof of sanctions identity. Require independent reviews, calibrated score weights, source freshness and authorization for supplier restrictions. Supplier Portal scorecards are projections.

Domain tables: `risk_model`, `risk_factor`, `supplier_profile`, `supplier_dependency`, `assessment`, `factor_observation`, `risk_score`, `risk_signal`, `risk_exposure`, `screening_run`, `screening_match`, `screening_review`, `performance_metric`, `performance_period`, `performance_value`, `performance_target`, `supplier_audit`, `audit_finding`, `remediation_case`, `remediation_action`, `remediation_verification`, `risk_acceptance`, `monitoring_subscription`, `supplier_risk_alert`, `risk_history`.

## 87. scm_global_trade_db

Trade classification, screening, licensing and customs declaration governance.

Own trade eligibility and declaration evidence; Import/Export owns physical movement. Tariff, origin, sanctions and license rules require approved jurisdiction-specific data; do not infer legal eligibility from a score. Lock license balances, check party and item scope, deny release while holds remain, reconcile amendments and customs acknowledgments.

Domain tables: `trade_jurisdiction`, `tariff_schedule`, `tariff_code`, `item_classification`, `origin_rule`, `origin_determination`, `trade_agreement`, `preference_claim`, `trade_party`, `screening_request`, `screening_candidate`, `screening_decision`, `trade_license`, `license_limit`, `trade_case`, `trade_case_line`, `license_usage`, `customs_declaration`, `customs_declaration_line`, `customs_filing`, `customs_response`, `trade_hold`, `trade_release`, `trade_document`, `trade_exception`.

## 88. scm_import_export_db

International shipment coordination, forwarding and border logistics.

Coordinate international shipment and forwarder milestones; TMS owns transport execution, Global Trade owns clearance, WMS owns physical receipts, Freight Settlement owns audited charges. Check container capacity, shipment membership and leg ordering; do not dispatch across a border without current trade release.

Domain tables: `forwarding_agent`, `international_shipment`, `shipment_order`, `shipment_item`, `shipment_leg`, `forwarder_booking`, `container_equipment`, `container_content`, `container_seal`, `container_leg`, `port_call`, `shipment_milestone`, `tracking_event`, `shipping_instruction`, `bill_of_lading`, `trade_clearance`, `shipment_document`, `free_time_agreement`, `demurrage_event`, `shipment_charge`, `delivery_handoff`, `handoff_item`, `shipment_history`, `shipment_exception`, `shipment_reconciliation`.

## 89. scm_multi_echelon_db

Network inventory optimization, service targets and constrained stock placement.

Own strategic stock target optimization across echelons, not physical stock or operational allocations. Validate network membership, lead time units, demand correlation, capacity and service constraints; publish only feasible approved solutions to planning APIs. Use deterministic solvers and versioned input snapshots.

Domain tables: `optimization_scope`, `network_version`, `network_node`, `network_arc`, `item_segment`, `segment_item`, `service_target`, `optimization_scenario`, `scenario_input`, `node_demand`, `node_stock`, `node_cost`, `arc_capacity`, `optimization_run`, `solver_constraint`, `solver_result`, `stock_policy`, `flow_recommendation`, `service_projection`, `constraint_violation`, `solution_approval`, `policy_publication`, `policy_dispatch`, `optimization_metric`, `optimization_exception`.

## 90. scm_drp_db

Time-phased distribution requirements, planned transfers and release.

Own time-phased distribution requirements and proposed inter-facility transfers. Demand Planning owns forecast, multi-echelon service owns strategic target policies, store replenishment owns store-specific recommendations. Assign explicit demand ownership to avoid double planning. Lock source capacity and release claims; reconcile transfers through OMS and inventory events.

Domain tables: `planning_network`, `planning_node`, `sourcing_lane`, `item_policy`, `planning_run`, `planning_bucket`, `demand_input`, `receipt_input`, `opening_balance`, `net_requirement`, `source_capacity`, `distribution_plan`, `planned_transfer`, `transfer_pegging`, `capacity_commitment`, `planning_shortage`, `reschedule_proposal`, `plan_override`, `plan_approval`, `active_plan`, `transfer_release`, `release_event`, `plan_reconciliation`, `reconciliation_line`, `planning_exception`.

## 91. scm_sop_db

Integrated sales and operations planning, scenarios and executive consensus.

Own cross-functional consensus plans, not forecast observations, financial ledgers or executable orders. Validate scenario and period membership, consistent units/currency and approval authority. Publish immutable consensus snapshots; reconcile actuals from authoritative services. Preserve scenario assumptions and financial conversion lineage.

Domain tables: `planning_scope`, `planning_cycle`, `planning_period`, `product_family`, `family_item`, `planning_scenario`, `scenario_input`, `consensus_demand`, `supply_capacity`, `supply_plan`, `inventory_plan`, `financial_plan`, `planning_gap`, `scenario_run`, `scenario_metric`, `tradeoff_option`, `review_meeting`, `meeting_participant`, `review_decision`, `executive_approval`, `consensus_publication`, `active_consensus`, `plan_dispatch`, `actual_comparison`, `planning_exception`.

## 92. scm_sustainability_db

Supply chain emissions, sustainability evidence and carbon accounting.

Own sustainability calculation lineage and approved reporting inventories. Source transport, facility and supplier activity from authoritative services. Validate unit conversions, factor applicability, scope/category classification, organizational boundaries and allocation sums. Avoid double counting across transport legs, scopes, supplier disclosures and corrections; keep location-based and market-based electricity calculations distinct and do not subtract avoided emissions from gross inventory. External assurance and reporting-method review remain necessary.

Domain tables: `reporting_boundary`, `boundary_member`, `reporting_period`, `factor_source`, `factor_version`, `emission_factor`, `activity_record`, `activity_correction`, `calculation_run`, `emission_result`, `emission_allocation`, `supplier_disclosure`, `supplier_emission`, `energy_attribute`, `carbon_target`, `reduction_project`, `project_measurement`, `waste_record`, `water_record`, `emission_review`, `emission_inventory`, `inventory_breakdown`, `report_publication`, `assurance_finding`, `sustainability_exception`.

## 93. scm_digital_twin_db

Versioned supply chain digital models, scenarios and simulation experiments.

Own simulation models, experiments and evidence, never live operational state. Pin model, snapshot, solver and random seeds for reproducibility; validate model membership and temporal ordering. Simulations must not actuate equipment or commit orders. Approved recommendations go through domain APIs and existing governance. Archive large event streams in analytical storage; keep MySQL for bounded operational metadata and sampled results.

Domain tables: `twin_definition`, `twin_version`, `twin_node`, `twin_edge`, `twin_resource`, `process_definition`, `process_step`, `state_snapshot`, `snapshot_source`, `simulation_scenario`, `scenario_parameter`, `scenario_disruption`, `experiment`, `experiment_run`, `simulation_event`, `resource_sample`, `simulation_metric`, `experiment_summary`, `calibration_run`, `calibration_metric`, `model_validation`, `scenario_comparison`, `simulation_recommendation`, `recommendation_dispatch`, `simulation_exception`.

## Installation

```bash
mysql -u root -p < scm_strategic_sourcing_db.sql
mysql -u root -p < scm_contract_management_db.sql
mysql -u root -p < scm_supplier_risk_db.sql
mysql -u root -p < scm_global_trade_db.sql
mysql -u root -p < scm_import_export_db.sql
mysql -u root -p < scm_multi_echelon_db.sql
mysql -u root -p < scm_drp_db.sql
mysql -u root -p < scm_sop_db.sql
mysql -u root -p < scm_sustainability_db.sql
mysql -u root -p < scm_digital_twin_db.sql
```
