# Rollingstone SCM SaaS — schemas 44–53

Target: MySQL 8.0.16+ / 8.4 LTS, InnoDB. These are initial DDL scripts for empty databases, not repeatable migrations. Use a dedicated migration principal, and separate least-privilege runtime accounts. Apply in numerical order; there are no cross-database FKs. Populate tenant_registry from the trusted platform registry before creating domain rows. The six common infrastructure tables are copied verbatim from scm_returns_db.sql (phase 34–43).

## Common transaction and security requirements

- Validate tenant context from authenticated identity and authorization policy; a tenant FK does not implement row-level access control. Verify facility, supplier, legal entity and customer entitlements for logical references.
- Use UTC connections; BIGINT UNSIGNED IDs, binary ASCII tenant identifiers, decimal quantities/amounts, and UUID BINARY(16) with consistent byte order. Use currency-specific rounding and explicit exchange-rate sources. Do not convert money using floating point.
- Use row_version for optimistic locking, SELECT FOR UPDATE for shared quantity/financial/claim invariants, bounded retries for deadlocks, and transactional outbox/inbox. Treat audit, journal, decision and history records as append-only via runtime permissions and service logic. No raw credentials or unmasked payment information in payloads or errors.
- Status codes are domain state-machine values; implement allowed transitions, mandatory fields per state and terminal-state immutability in services. Tenant-composite FKs do not alone guarantee same parent aggregate membership; verify all multi-parent relationships transactionally. Enforce effective date overlaps, aggregate sums, external identifier validity and cross-domain consistency in services.
- Use stable command IDs on retries, leases/fencing for workers, and reconciliation for ambiguous external effects. Schedule retention/archive operations respecting legal holds. Keep large payload bytes in secure object storage.
- These are production-oriented baselines, not production-certified migrations. Static checks cover generated table counts, FK order and target PK/type, and declared index columns. No live MySQL server was available; execute all DDL in MySQL, test negative constraints, concurrency, authorization, migration rollback and performance before deployment.

## Domain ownership and mandatory invariants

## 44. scm_supplier_invoice_db

Supplier invoice intake, three-way matching and payable authorization.

Lock receipt consumption and invoice aggregates when committing matches; signed receipt reversals must reduce eligibility or open exceptions. Credit notes use explicit document types and signed totals under a consistent policy. AP/ERP owns payment execution. Verify legal entity, supplier, currencies, tax rounding and line membership; no double invoicing or overmatching.

Domain tables: `invoice_policy`, `invoice`, `invoice_line`, `invoice_tax`, `invoice_charge`, `invoice_document`, `po_line_snapshot`, `receipt_snapshot`, `match_run`, `match_line`, `receipt_match`, `receipt_consumption`, `match_commitment`, `match_variance`, `invoice_hold`, `invoice_approval`, `invoice_dispute`, `dispute_message`, `credit_application`, `payable_authorization`, `payable_dispatch`, `payment_projection`, `invoice_status_history`, `invoice_reconciliation`.

## 45. scm_freight_settlement_db

Freight invoice audit, rate comparison, claims and settlement authorization.

Lock charge entitlements and bill balances to prevent duplicate settlement. Rate and evidence snapshots are immutable; validate currency and charge scope. Payment execution remains external. Cost allocations must reconcile to approved freight amounts.

Domain tables: `freight_audit_policy`, `freight_bill`, `freight_bill_line`, `bill_document`, `shipment_snapshot`, `rate_snapshot`, `accessorial_evidence`, `freight_audit_run`, `freight_audit_line`, `charge_entitlement`, `charge_claim`, `freight_variance`, `freight_dispute`, `freight_dispute_line`, `carrier_response`, `freight_credit`, `settlement_batch`, `settlement_line`, `settlement_approval`, `settlement_dispatch`, `settlement_payment`, `freight_cost_allocation`, `freight_reconciliation`, `freight_exception`.

## 46. scm_inventory_costing_db

Inventory valuation, cost layers, landed cost and accounting events.

Valuation does not change physical inventory. Consume ordered inventory events, lock cost positions and layers, and reconcile layer quantities to physical stock. Apply landed-cost adjustments to remaining inventory and COGS for consumed units. Enforce book/period membership, closed-period controls, exchange rates and accounting reconciliation in application transactions.

Domain tables: `cost_book`, `cost_period`, `cost_policy`, `inventory_event`, `cost_position`, `cost_layer`, `valuation_transaction`, `layer_consumption`, `standard_cost`, `landed_cost_case`, `landed_cost_charge`, `landed_cost_receipt`, `landed_allocation_run`, `landed_allocation_line`, `cost_adjustment`, `cost_adjustment_approval`, `cost_adjustment_line`, `cost_variance`, `cost_transfer`, `valuation_snapshot`, `valuation_snapshot_line`, `accounting_event`, `period_close`, `cost_reconciliation`, `cost_exception`.

## 47. scm_3pl_billing_db

Third-party logistics contracts, usage rating and customer billing.

Usage is attributed to contractual inventory owners, not merely facilities. Deduplicate source events, enforce contract/rate effective dates and nonoverlapping tiers. Lock claims when invoicing; corrections use credit or adjustment records. ERP owns receivables and cash settlement.

Domain tables: `billing_account`, `billing_contract`, `contract_facility`, `service_catalog`, `rate_schedule`, `rate_tier`, `billing_period`, `usage_event`, `storage_snapshot`, `usage_aggregation`, `usage_aggregation_member`, `rating_run`, `rated_charge`, `charge_adjustment`, `billing_invoice`, `billing_invoice_line`, `invoice_charge_link`, `active_charge_claim`, `invoice_tax`, `billing_approval`, `billing_document`, `billing_dispatch`, `billing_credit`, `billing_dispute`, `payment_projection`, `billing_reconciliation`.

## 48. scm_financial_integration_db

Operational accounting integration, ERP posting and reconciliation.

This is an operational journal staging and reconciliation service, not the authoritative general ledger. Enforce balanced debit/credit per entry and currency, open period, legal entity and mapping scope. One posting claim per event/profile; amendments require reversal events. Reconcile uncertain ERP outcomes before retrying.

Domain tables: `erp_profile`, `account_mapping`, `posting_period`, `financial_event`, `posting_rule_version`, `posting_batch`, `journal_entry`, `journal_line`, `journal_dimension`, `posting_claim`, `posting_validation`, `validation_issue`, `posting_approval`, `posting_request`, `posting_attempt`, `posting_ack`, `posting_ack_line`, `journal_reversal`, `erp_balance_snapshot`, `erp_balance_line`, `reconciliation_run`, `reconciliation_line`, `reconciliation_case`, `reconciliation_resolution`, `period_close`, `financial_exception`.

## 49. scm_edi_gateway_db

EDI runtime interchange, translation, acknowledgment and replay.

Trading Partner Management owns agreements and control-number allocation policy; EDI runtime reserves numbers through that authority. Store payloads in encrypted object storage, never raw secrets. Distinguish transport receipts, functional acknowledgments and business acceptance. Replay preserves business deduplication keys and requires authorization; validate group/interchange membership.

Domain tables: `partner_agreement_projection`, `edi_payload`, `edi_interchange`, `edi_group`, `edi_transaction`, `transport_envelope`, `transport_attempt`, `as2_receipt`, `validation_run`, `validation_error`, `translation_run`, `canonical_document`, `routing_decision`, `document_dispatch`, `dispatch_attempt`, `business_ack`, `functional_ack`, `ack_transaction`, `outbound_request`, `outbound_batch`, `outbound_batch_member`, `control_number_reservation`, `edi_exception`, `replay_request`, `replay_attempt`, `edi_reconciliation`.

## 50. scm_integration_db

API, webhook, file and enterprise integration runtime.

Validate endpoint allowlists, DNS/IP resolution and redirect targets to prevent SSRF. Secrets live in a vault. Verify webhook signatures and replay windows before dispatch. Preserve target idempotency keys across retries; reconcile uncertain external effects. Payload retention and PII masking apply to audit and dead letters.

Domain tables: `connector`, `connector_version`, `interface_definition`, `interface_version`, `integration_payload`, `integration_message`, `transformation_run`, `validation_issue`, `integration_dispatch`, `dispatch_attempt`, `webhook_subscription`, `webhook_delivery`, `webhook_attempt`, `inbound_webhook`, `file_exchange`, `file_record`, `batch_job`, `batch_checkpoint`, `retry_policy`, `dead_letter`, `replay_request`, `replay_attempt`, `connector_health`, `reconciliation_run`, `reconciliation_item`, `integration_exception`.

## 51. scm_workflow_db

Durable business workflows, approvals, timers and human tasks.

Pin instances to immutable workflow versions; validate node/edge membership and graph semantics. Fencing tokens must increase monotonically under locks. Enforce maker/checker and delegation eligibility at decision time; do not infer authorization from role strings alone. External commands require stable idempotency and compensation semantics. If using Temporal/Camunda, these tables are domain projections and approval data, not a replacement for engine internals.

Domain tables: `workflow_definition`, `workflow_version`, `workflow_node`, `workflow_edge`, `workflow_instance`, `workflow_variable`, `workflow_token`, `step_execution`, `execution_lease`, `human_task`, `human_task_candidate`, `human_task_claim`, `approval_request`, `approval_decision`, `approval_delegation`, `workflow_timer`, `signal_subscription`, `signal_delivery`, `service_command`, `command_result`, `compensation_action`, `workflow_checkpoint`, `workflow_history`, `workflow_incident`, `workflow_migration`, `workflow_sla`.

## 52. scm_business_rules_db

Versioned decision rules, testing, approval and runtime evaluation audit.

Use a constrained declarative rule language, never arbitrary code execution. Validate types, hit policy, dependency cycles and version membership. Published rules are immutable; lock scope bindings and enforce effective-date nonoverlap. Evaluation logging must redact sensitive inputs; rules cannot bypass domain authorization or inventory invariants.

Domain tables: `rule_namespace`, `rule_set`, `rule_version`, `input_definition`, `output_definition`, `decision_table`, `decision_row`, `rule_condition`, `rule_output`, `rule_dependency`, `rule_scope`, `rule_test_suite`, `rule_test_case`, `rule_test_run`, `rule_test_result`, `rule_approval`, `rule_publication`, `active_rule_binding`, `rule_evaluation`, `rule_match`, `rule_override`, `rule_simulation`, `simulation_result`, `rule_exception`, `rule_usage_metric`.

## 53. scm_notification_document_db

Notification delivery, templates, document generation and secure storage metadata.

Notification preferences and consent must be checked at dispatch; distinguish mandatory operational notices from marketing. Endpoint addresses are encrypted external references. Verify provider callbacks; reconcile uncertain deliveries. Document bytes live in object storage; require malware clearance, object-level authorization, legal-hold checks and retention before deletion. Template rendering is sandboxed and variables are minimized.

Domain tables: `notification_channel`, `notification_template`, `notification_template_version`, `recipient`, `recipient_endpoint`, `notification_preference`, `consent_event`, `suppression`, `notification_request`, `notification_delivery`, `delivery_attempt`, `delivery_receipt`, `notification_attachment`, `document_template`, `document_template_version`, `document_generation`, `document_asset`, `document_version`, `document_link`, `document_access_grant`, `document_access_event`, `malware_scan`, `legal_hold`, `document_disposal`, `render_attempt`, `notification_exception`, `document_exception`.

## Installation

```bash
mysql -u root -p < scm_supplier_invoice_db.sql
mysql -u root -p < scm_freight_settlement_db.sql
mysql -u root -p < scm_inventory_costing_db.sql
mysql -u root -p < scm_3pl_billing_db.sql
mysql -u root -p < scm_financial_integration_db.sql
mysql -u root -p < scm_edi_gateway_db.sql
mysql -u root -p < scm_integration_db.sql
mysql -u root -p < scm_workflow_db.sql
mysql -u root -p < scm_business_rules_db.sql
mysql -u root -p < scm_notification_document_db.sql
```
