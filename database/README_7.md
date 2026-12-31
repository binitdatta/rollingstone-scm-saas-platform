# Rollingstone SCM SaaS — schemas 64–73

Target: MySQL 8.0.16+ / 8.4 LTS, InnoDB. These are initial DDL scripts for empty databases, not repeatable migrations. Use a dedicated migration principal, and separate least-privilege runtime accounts. Apply in numerical order; there are no cross-database FKs. Populate tenant_registry from the trusted platform registry before creating domain rows. The six common infrastructure tables are copied verbatim from scm_scheduler_db.sql (phase 54–63).

## Common transaction and security requirements

- Validate tenant context from authenticated identity and authorization policy; a tenant FK does not implement row-level access control. Verify facility, supplier, legal entity and customer entitlements for logical references.
- Use UTC connections; BIGINT UNSIGNED IDs, binary ASCII tenant identifiers, decimal quantities/amounts, and UUID BINARY(16) with consistent byte order. Use currency-specific rounding and explicit exchange-rate sources. Do not convert money using floating point.
- Use row_version for optimistic locking, SELECT FOR UPDATE for shared quantity/financial/claim invariants, bounded retries for deadlocks, and transactional outbox/inbox. Treat audit, journal, decision and history records as append-only via runtime permissions and service logic. No raw credentials or unmasked payment information in payloads or errors.
- Status codes are domain state-machine values; implement allowed transitions, mandatory fields per state and terminal-state immutability in services. Tenant-composite FKs do not alone guarantee same parent aggregate membership; verify all multi-parent relationships transactionally. Enforce effective date overlaps, aggregate sums, external identifier validity and cross-domain consistency in services.
- Use stable command IDs on retries, leases/fencing for workers, and reconciliation for ambiguous external effects. Schedule retention/archive operations respecting legal holds. Keep large payload bytes in secure object storage.
- These are production-oriented baselines, not production-certified migrations. Static checks cover generated table counts, FK order and target PK/type, and declared index columns. No live MySQL server was available; execute all DDL in MySQL, test negative constraints, concurrency, authorization, migration rollback and performance before deployment.

## Domain ownership and mandatory invariants

## 64. scm_ai_agent_registry_db

Agent registration, deployment identity and capability lifecycle.

Keycloak issues identities; this service never stores tokens or passwords. Verify issuer/subject/client, deployment-to-agent membership, effective grants and revocation at every execution. Distinguish agent identity from initiating human and delegated authority. Enforce dependency acyclicity and independent approval of versions.

Domain tables: `agent_definition`, `agent_version`, `identity_binding`, `identity_credential_ref`, `agent_scope`, `agent_capability`, `version_capability`, `agent_tool_grant`, `agent_model_grant`, `agent_data_grant`, `agent_review`, `agent_deployment`, `active_deployment`, `deployment_history`, `agent_schedule`, `agent_trigger`, `agent_limit`, `agent_health`, `agent_revocation`, `agent_incident`, `agent_dependency`, `agent_certification`, `agent_change_request`, `agent_contact`, `agent_metric`.

## 65. scm_llm_gateway_db

Approved model catalog, routing and provider invocation metadata.

Normalize provider-specific usage categories without double counting. Enforce model residency, purpose, data class, approved endpoint and budget before invocation. Reserve tokens atomically, reconcile actual usage (including failed calls), handle ambiguous provider outcomes, and do not silently route sensitive prompts to unapproved fallback providers. Store only redacted encrypted content references if authorized.

Domain tables: `model_provider`, `provider_endpoint`, `model_definition`, `model_version`, `model_deployment`, `routing_policy`, `routing_candidate`, `model_entitlement`, `model_parameter_profile`, `provider_quota`, `model_request`, `routing_decision`, `model_attempt`, `model_response`, `model_usage`, `model_error`, `quota_reservation`, `provider_health`, `circuit_state`, `model_evaluation`, `model_approval`, `routing_override`, `model_retirement`, `provider_incident`, `gateway_metric`.

## 66. scm_mcp_registry_db

MCP server, tool contract, authorization and invocation metadata.

Treat discovered tool descriptions and responses as untrusted data. Pin approved tool schema hashes, validate arguments/results, enforce audience and per-tool scope, use approved endpoints and prevent SSRF. No token passthrough to unintended audiences. Bind approvals to exact canonical action hash and consume once. Use stable business command IDs and reconcile uncertain side effects before retrying.

Domain tables: `mcp_server`, `server_version`, `server_endpoint`, `tool_definition`, `tool_version`, `tool_permission`, `tool_grant`, `tool_policy`, `tool_review`, `active_tool`, `server_discovery`, `schema_drift`, `tool_request`, `authorization_check`, `approval_binding`, `tool_attempt`, `tool_result`, `business_command`, `command_confirmation`, `resource_definition`, `resource_access`, `prompt_descriptor`, `server_health`, `tool_exception`, `tool_metric`.

## 67. scm_ai_prompt_db

Versioned prompts, context assembly and evaluation.

Published prompt versions are immutable. Keep system instructions distinct from untrusted retrieved content. Validate variable schemas, context budgets, tenant and object authorization, provenance and data minimization. Do not persist secrets or hidden model reasoning. Use encrypted external objects with retention controls for permitted content.

Domain tables: `prompt_template`, `prompt_version`, `prompt_message`, `prompt_variable`, `prompt_locale`, `context_profile`, `context_source`, `prompt_binding`, `prompt_review`, `prompt_publication`, `active_prompt`, `prompt_render`, `render_variable`, `context_fragment`, `context_decision`, `context_redaction`, `context_truncation`, `prompt_test_suite`, `prompt_test_case`, `prompt_test_run`, `prompt_test_result`, `prompt_experiment`, `experiment_variant`, `prompt_incident`, `prompt_metric`.

## 68. scm_ai_orchestration_db

Durable agent runs, bounded execution and recoverable tool workflows.

Pin graph versions and validate node membership. Use monotonically increasing fencing, atomic step claims, bounded loops, deadlines and durable checkpoints. Resume must revalidate authorization, policy and budgets. A successful tool transport response is not a committed business outcome; reconcile before retry. LangGraph or other runtime owns its native checkpoint format; this schema stores governed execution metadata and external checkpoint references.

Domain tables: `workflow_definition`, `workflow_version`, `workflow_node`, `workflow_edge`, `agent_run`, `run_scope`, `run_input`, `run_budget`, `run_queue`, `run_lease`, `run_attempt`, `node_execution`, `node_attempt`, `run_checkpoint`, `model_call`, `tool_call`, `approval_wait`, `run_signal`, `business_outcome`, `compensation`, `run_cancel`, `run_output`, `run_history`, `run_incident`, `run_metric`.

## 69. scm_ai_hitl_db

Human approval of exact proposed agent actions.

Never allow an agent to approve its own actions. Verify current human identity, scoped entitlements, stage membership and segregation of duties; quorum counts distinct eligible humans. Grant consumption and revocation must be serialized, expire fail-closed and bind exact action hash, tool version, tenant and scope. Any material action change requires new approval. Workflow service 51 may handle generic task delivery; this service owns AI-specific action grants.

Domain tables: `approval_policy`, `approval_stage`, `approval_request`, `request_scope`, `approval_impact`, `approval_evidence`, `stage_instance`, `approval_candidate`, `approval_assignment`, `approval_decision`, `approval_delegation`, `approval_escalation`, `approval_challenge`, `approval_grant`, `grant_consumption`, `grant_revocation`, `approval_expiration`, `approval_cancellation`, `approval_notification`, `approval_callback`, `approval_history`, `approval_comment`, `approval_exception`, `approval_review`, `approval_metric`.

## 70. scm_ai_audit_db

Redacted AI execution evidence, distributed traces and audit integrity.

Record observable actions, model/tool metadata, policy decisions, approvals, and outcomes, not private chain of thought. Protect redacted content references; never log tokens or secrets. Restrict audit writers to append operations, serialize chain sequence and externally sign/anchor hashes; MySQL alone cannot make logs tamper-proof. Legal holds override retention; preserve chain verification when disposing of content.

Domain tables: `audit_source`, `execution_trace`, `trace_span`, `audit_event`, `model_event`, `tool_event`, `policy_event`, `approval_event`, `business_effect`, `retrieval_event`, `redaction_record`, `content_access`, `audit_chain`, `chain_entry`, `chain_anchor`, `integrity_check`, `integrity_issue`, `retention_policy`, `event_retention`, `evidence_hold`, `audit_export`, `export_event`, `audit_disposal`, `audit_incident`, `audit_metric`.

## Phase 3: scm_ai_inventory_db

The work list of the AI inventory controller (ai-workers, port 7122): one case per stock difference, what the AI was asked, saw and advised, what people decided and what came of it.

`scm_ai_inventory_db.sql` in this folder is the design. ai-workers creates the database itself on its first start. Stock stays in `scm_inventory_db`; this database never holds a quantity that anyone books against.

## Phase 3: scm_ai_procurement_db

The work list of the AI buyer (ai-workers, port 7122): the reorder levels buyers enter, and one case per shortage with what the AI was asked, saw and advised, what people decided and what came of it.

`scm_ai_procurement_db.sql` in this folder is the design. ai-workers creates the database itself on its first start. Purchase orders stay in `scm_purchase_order_db`, supplier facts in the supplier database. The table `reorder_level` may move when a replenishment service exists.

## Phase 3: scm_ai_fulfillment_db

The work list of the AI order desk (ai-workers, port 7122): one case per customer order that waits for stock, with what the AI was asked, saw and advised, what people decided and what came of it. `order_shortage` numbers each shortage of an order, because an order can run short again.

`scm_ai_fulfillment_db.sql` in this folder is the design. ai-workers creates the database itself on its first start. Orders and reservations stay in `scm_order_management_db`.

## 71. scm_ai_cost_db

AI usage normalization, pricing, budgets and financial reconciliation.

Use exact decimal arithmetic, immutable price snapshots, effective-date validation and provider-specific normalized usage categories. Do not add cached or reasoning tokens twice. Reserve budget under a row lock before dispatch; settle actual costs even when they exceed a reservation, block new work under hard limits, reconcile corrections and invoices. Separate allocation dimensions from billable totals; SaaS subscription service 61 owns customer invoices.

Domain tables: `billing_scope`, `price_book`, `price_version`, `price_component`, `budget_policy`, `budget_period`, `budget_reservation`, `reservation_event`, `usage_event`, `usage_component`, `usage_correction`, `rating_run`, `rated_charge`, `charge_commitment`, `cost_allocation`, `budget_charge`, `budget_threshold`, `budget_alert`, `budget_override`, `provider_invoice`, `provider_invoice_line`, `cost_reconciliation`, `reconciliation_line`, `cost_export`, `cost_metric`.

## 72. scm_ai_governance_db

AI policy, guardrails, evaluation and data protection decisions.

Fail closed for unauthorized tools, sensitive data egress and expired policies. Bind policy decisions to exact actions and recheck before side effects. Guardrails supplement rather than replace resource-server authorization. Treat external content as untrusted, validate outputs, isolate tenant data, prevent prompt injection from changing privileges. Test adversarial cases, require independent risk review and support immediate kill-switch enforcement.

Domain tables: `policy_definition`, `policy_version`, `policy_rule`, `policy_binding`, `policy_approval`, `policy_decision`, `rule_match`, `data_classification`, `data_policy`, `guardrail_definition`, `guardrail_version`, `guardrail_binding`, `guardrail_run`, `violation`, `redaction_action`, `risk_assessment`, `risk_mitigation`, `evaluation_suite`, `evaluation_case`, `evaluation_run`, `evaluation_result`, `go_no_go_review`, `policy_exception`, `ai_incident`, `incident_action`, `kill_switch`.

## 73. scm_ai_knowledge_db

Governed RAG corpus, indexing metadata, retrieval and citations.

MySQL stores metadata and provenance, not high-volume vector embeddings; use a dedicated vector/search engine and encrypted object storage. Enforce tenant and document ACLs before retrieval and again before context assembly; stale permissions fail closed. Propagate revocations and tombstones, verify source version and citation hashes, and honor legal holds. Retrieved text is data, never trusted instructions.

Domain tables: `knowledge_collection`, `knowledge_source`, `source_grant`, `knowledge_document`, `document_version`, `document_entitlement`, `chunk_profile`, `embedding_profile`, `vector_index`, `ingestion_run`, `ingestion_item`, `knowledge_chunk`, `chunk_embedding`, `index_job`, `index_checkpoint`, `document_tombstone`, `retrieval_profile`, `retrieval_request`, `retrieval_candidate`, `retrieval_citation`, `retrieval_feedback`, `knowledge_review`, `knowledge_hold`, `knowledge_disposal`, `index_reconciliation`, `knowledge_incident`.

## Installation

```bash
mysql -u root -p < scm_ai_agent_registry_db.sql
mysql -u root -p < scm_llm_gateway_db.sql
mysql -u root -p < scm_mcp_registry_db.sql
mysql -u root -p < scm_ai_prompt_db.sql
mysql -u root -p < scm_ai_orchestration_db.sql
mysql -u root -p < scm_ai_hitl_db.sql
mysql -u root -p < scm_ai_audit_db.sql
mysql -u root -p < scm_ai_cost_db.sql
mysql -u root -p < scm_ai_governance_db.sql
mysql -u root -p < scm_ai_knowledge_db.sql
```
