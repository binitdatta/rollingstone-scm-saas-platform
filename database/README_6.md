# Rollingstone SCM SaaS — schemas 54–63

Target: MySQL 8.0.16+ / 8.4 LTS, InnoDB. These are initial DDL scripts for empty databases, not repeatable migrations. Use a dedicated migration principal, and separate least-privilege runtime accounts. Apply in numerical order; there are no cross-database FKs. Populate tenant_registry from the trusted platform registry before creating domain rows. The six common infrastructure tables are copied verbatim from scm_workflow_db.sql (phase 44–53).

## Common transaction and security requirements

- Validate tenant context from authenticated identity and authorization policy; a tenant FK does not implement row-level access control. Verify facility, supplier, legal entity and customer entitlements for logical references.
- Use UTC connections; BIGINT UNSIGNED IDs, binary ASCII tenant identifiers, decimal quantities/amounts, and UUID BINARY(16) with consistent byte order. Use currency-specific rounding and explicit exchange-rate sources. Do not convert money using floating point.
- Use row_version for optimistic locking, SELECT FOR UPDATE for shared quantity/financial/claim invariants, bounded retries for deadlocks, and transactional outbox/inbox. Treat audit, journal, decision and history records as append-only via runtime permissions and service logic. No raw credentials or unmasked payment information in payloads or errors.
- Status codes are domain state-machine values; implement allowed transitions, mandatory fields per state and terminal-state immutability in services. Tenant-composite FKs do not alone guarantee same parent aggregate membership; verify all multi-parent relationships transactionally. Enforce effective date overlaps, aggregate sums, external identifier validity and cross-domain consistency in services.
- Use stable command IDs on retries, leases/fencing for workers, and reconciliation for ambiguous external effects. Schedule retention/archive operations respecting legal holds. Keep large payload bytes in secure object storage.
- These are production-oriented baselines, not production-certified migrations. Static checks cover generated table counts, FK order and target PK/type, and declared index columns. No live MySQL server was available; execute all DDL in MySQL, test negative constraints, concurrency, authorization, migration rollback and performance before deployment.

## Domain ownership and mandatory invariants

## 54. scm_scheduler_db

Durable scheduled jobs, execution leases, retries and dependencies.

Use atomic queue claims, monotonically increasing fencing tokens, stable fire identity, bounded retries and idempotent external commands. Validate cron/timezone/DST and dependency cycles. Never persist access tokens or execute arbitrary user-supplied code. Reconcile uncertain external outcomes before retrying.

Domain tables: `job_definition`, `job_version`, `job_schedule`, `schedule_calendar`, `calendar_exclusion`, `schedule_calendar_link`, `job_dependency`, `job_run`, `scheduled_fire`, `manual_trigger`, `worker_pool`, `worker_node`, `execution_queue`, `job_attempt`, `execution_lease`, `job_checkpoint`, `job_output`, `job_log`, `retry_request`, `cancellation_request`, `job_signal`, `dependency_satisfaction`, `job_history`, `job_incident`, `job_metric`.

## 55. scm_search_db

Authorized enterprise search metadata, indexing and discovery.

OpenSearch or equivalent owns actual indexes; MySQL owns metadata and index delivery state. Enforce tenant and object entitlements at query and result retrieval; stale grants must not disclose records. Apply source versions monotonically including tombstones. Minimize search logs and prevent indexing secrets or restricted PII.

Domain tables: `search_source`, `index_definition`, `index_version`, `index_field`, `index_alias`, `indexed_entity`, `entity_entitlement`, `index_event`, `index_queue`, `index_attempt`, `index_checkpoint`, `reindex_run`, `reindex_partition`, `index_tombstone`, `search_profile`, `profile_index`, `synonym_set`, `synonym_entry`, `saved_search`, `search_request`, `search_feedback`, `index_reconciliation`, `reconciliation_issue`, `search_incident`, `search_metric`.

## 56. scm_exception_management_db

Cross-domain operational exceptions, cases and resolution.

Domain services retain ownership of underlying business transactions. Case closure requires confirmed command outcomes, not merely submission. Validate case assignment membership, SLA calendars, escalation routing, evidence permissions and resolution approval; deduplication fingerprint policy must support recurring incidents.

Domain tables: `exception_type`, `exception_policy`, `exception_event`, `exception_record`, `exception_occurrence`, `case_queue`, `operational_case`, `case_exception`, `case_entity`, `case_assignment`, `active_case_claim`, `case_comment`, `case_evidence`, `case_sla`, `case_escalation`, `root_cause`, `resolution_plan`, `resolution_action`, `action_approval`, `action_command`, `command_outcome`, `case_history`, `case_reopen`, `case_verification`, `case_metric`.

## 57. scm_control_tower_db

Cross-domain supply chain visibility, milestones and disruption coordination.

Read models are eventually consistent and must expose freshness and missing inputs. Mitigation proposals are not authoritative orders; commands require domain authorization and confirmation. Validate network scope and journey membership. Risk scores are advisory and versioned; avoid double counting inventory across owners and nodes.

Domain tables: `network_scope`, `network_node`, `network_edge`, `visibility_entity`, `visibility_event`, `entity_link`, `milestone_template`, `milestone_definition`, `journey`, `journey_milestone`, `milestone_evidence`, `inventory_visibility`, `capacity_visibility`, `risk_signal`, `risk_impact`, `alert_policy`, `control_alert`, `alert_signal`, `alert_ack`, `scenario`, `scenario_run`, `scenario_impact`, `mitigation_proposal`, `mitigation_dispatch`, `visibility_checkpoint`, `network_health`.

## 58. scm_analytics_db

Operational KPI definitions, governed metric calculation and aggregates.

Persist metric numerator and denominator for weighted aggregation; undefined ratios are NULL, not zero. Pin metric version, dimension grain, input snapshot and timezone. Publish atomically after data quality checks. Large facts belong in the analytical platform, not OLTP MySQL. Enforce dataset and dimension-level permissions.

Domain tables: `metric_namespace`, `metric_definition`, `metric_version`, `dimension_definition`, `dimension_member`, `metric_dimension`, `metric_source`, `metric_target`, `calculation_run`, `calculation_input`, `metric_bucket`, `bucket_dimension`, `published_bucket`, `metric_revision`, `quality_check`, `metric_anomaly`, `metric_alert`, `dashboard`, `dashboard_version`, `dashboard_widget`, `dashboard_grant`, `metric_query`, `aggregation_checkpoint`, `metric_reconciliation`, `analytics_incident`.

## 59. scm_data_governance_db

Data catalog, business dictionary, lineage, quality and governance.

Catalog metadata is not a grant of access. Enforce classifications and purpose limitation in actual data systems. Lineage must pin versions and distinguish observed from declared flows. Governance approvals must be delivered to enforcement systems; record exceptions and review retention with legal holds. Do not store sample sensitive values.

Domain tables: `data_domain`, `data_system`, `data_asset`, `asset_version`, `asset_field`, `business_glossary`, `business_term`, `term_version`, `term_mapping`, `asset_steward`, `lineage_process`, `lineage_run`, `lineage_input`, `lineage_output`, `field_lineage`, `quality_rule`, `quality_run`, `quality_issue`, `classification_review`, `retention_policy`, `asset_retention`, `data_access_request`, `data_access_decision`, `data_usage_registration`, `governance_issue`.

## 60. scm_reporting_db

Scheduled governed report rendering and distribution.

Use scheduler service for trigger ownership and notification service for delivery. Revalidate report, dataset and recipient permissions at execution and access time. Prefer short-lived authorized links over attachments. Pin source versions and snapshots; render in sandboxed workers. Object storage owns bytes; legal holds override expiry.

Domain tables: `report_definition`, `report_version`, `report_parameter`, `report_dataset`, `report_grant`, `report_schedule`, `schedule_parameter`, `recipient_group`, `recipient_member`, `distribution_policy`, `schedule_distribution`, `report_run`, `run_parameter`, `run_dataset`, `render_attempt`, `report_artifact`, `artifact_access`, `access_event`, `distribution_batch`, `distribution_delivery`, `delivery_attempt`, `report_subscription`, `report_hold`, `report_disposal`, `report_exception`, `report_metric`.

## 61. scm_subscription_db

SaaS commercial subscriptions, entitlements, metering and billing integration.

Platform Management owns tenant lifecycle; this service owns commercial subscriptions and usage. One active entitlement per tenant/feature is a deliberate merged entitlement model. Lock quota buckets, expire reservations safely, deduplicate usage and enforce currency rounding. Late events and credits require explicit billing adjustments. External billing/payment systems execute payments; no card data stored.

Domain tables: `product_plan`, `plan_version`, `feature`, `plan_feature`, `meter`, `price`, `price_tier`, `billing_account`, `subscription`, `subscription_change`, `entitlement`, `active_entitlement`, `quota_bucket`, `quota_reservation`, `usage_event`, `billing_period`, `usage_rollup`, `rating_run`, `rated_usage`, `subscription_invoice`, `invoice_line`, `billed_usage_claim`, `billing_dispatch`, `payment_projection`, `subscription_history`, `billing_exception`, `usage_reconciliation`.

## 62. scm_access_governance_db

Business authorization policies, scoped entitlements and access reviews.

Keycloak owns authentication and identities; this service owns business role and scoped authorization governance. Deny by default; enforce tenant, issuer, subject, resource and scope at each resource server. Validate role graph cycles, segregation of duties, approval independence and assignment membership. Revocation must invalidate caches within defined SLA. Never store JWTs, passwords or refresh tokens.

Domain tables: `identity_projection`, `business_role`, `permission`, `role_permission`, `role_inheritance`, `access_scope`, `role_assignment`, `active_role_assignment`, `policy_definition`, `policy_version`, `policy_binding`, `sod_rule`, `access_request`, `access_approval`, `sod_finding`, `provisioning_command`, `provisioning_result`, `access_review`, `review_item`, `review_decision`, `revocation_request`, `privileged_session`, `authorization_decision`, `entitlement_sync`, `access_exception`.

## 63. scm_compliance_db

Security control mapping, evidence, assessments and remediation.

This supports evidence and control management, not automatic FedRAMP, PCI DSS, HIPAA or GDPR certification. Framework versions and control content are externally governed. Preserve artifact integrity and chain of custody, enforce assessor independence and legal holds, and restrict incident/evidence access. Remediation closure requires independent verification; risk acceptance must expire and be reviewed.

Domain tables: `compliance_framework`, `control_requirement`, `system_boundary`, `boundary_asset`, `control_implementation`, `control_mapping`, `evidence_requirement`, `evidence_collection`, `evidence_artifact`, `evidence_review`, `evidence_hold`, `assessment`, `assessment_test`, `test_result`, `test_evidence`, `compliance_finding`, `remediation_plan`, `remediation_milestone`, `remediation_verification`, `risk_acceptance`, `security_incident`, `incident_finding`, `incident_action`, `compliance_snapshot`, `evidence_disposal`, `compliance_exception`.

## Installation

```bash
mysql -u root -p < scm_scheduler_db.sql
mysql -u root -p < scm_search_db.sql
mysql -u root -p < scm_exception_management_db.sql
mysql -u root -p < scm_control_tower_db.sql
mysql -u root -p < scm_analytics_db.sql
mysql -u root -p < scm_data_governance_db.sql
mysql -u root -p < scm_reporting_db.sql
mysql -u root -p < scm_subscription_db.sql
mysql -u root -p < scm_access_governance_db.sql
mysql -u root -p < scm_compliance_db.sql
```
