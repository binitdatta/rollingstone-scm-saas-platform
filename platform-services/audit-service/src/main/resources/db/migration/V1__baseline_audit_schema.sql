-- Baseline: database/scm_audit_db.sql, unchanged except that CREATE DATABASE / USE are removed (Flyway already
-- runs inside scm_audit_db) and SET time_zone is kept for the session.
-- MySQL 8.0.16+ | Audit Service. Append-only event storage; use separate writer/reader roles.
SET time_zone = '+00:00';
CREATE TABLE audit_event (
 audit_id BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY,
 event_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL UNIQUE,
 tenant_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin, -- NULL for platform-level events only
 event_category ENUM('AUTHENTICATION','AUTHORIZATION','ADMINISTRATION','BUSINESS','INTEGRATION','DATA_ACCESS','CONFIGURATION','AI','SYSTEM') NOT NULL,
 event_type VARCHAR(128) NOT NULL, schema_version SMALLINT UNSIGNED NOT NULL DEFAULT 1,
 source_service VARCHAR(128) NOT NULL, source_instance VARCHAR(128), environment VARCHAR(32) NOT NULL,
 actor_type ENUM('USER','SERVICE','AI_AGENT','SYSTEM','ANONYMOUS') NOT NULL,
 actor_issuer VARCHAR(768) CHARACTER SET ascii COLLATE ascii_bin, actor_subject VARCHAR(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin, actor_client_id VARCHAR(255),
 action_name VARCHAR(128) NOT NULL, resource_type VARCHAR(128), resource_id VARCHAR(255),
 outcome ENUM('SUCCESS','FAILURE','DENIED','ERROR','PENDING') NOT NULL, severity ENUM('INFO','WARNING','ERROR','CRITICAL') NOT NULL DEFAULT 'INFO',
 reason_code VARCHAR(128), correlation_id VARCHAR(128), trace_id CHAR(32) CHARACTER SET ascii, span_id CHAR(16) CHARACTER SET ascii,
 occurred_at DATETIME(6) NOT NULL, received_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 metadata JSON, payload_sha256 BINARY(32), data_classification ENUM('PUBLIC','INTERNAL','CONFIDENTIAL','RESTRICTED') NOT NULL DEFAULT 'INTERNAL',
 INDEX ix_audit_tenant_time(tenant_id,occurred_at,audit_id), INDEX ix_audit_category_time(event_category,occurred_at), INDEX ix_audit_actor(tenant_id,actor_subject,occurred_at),
 INDEX ix_audit_resource(tenant_id,resource_type,resource_id,occurred_at), INDEX ix_audit_correlation(correlation_id), INDEX ix_audit_trace(trace_id), INDEX ix_audit_received(received_at)
) ENGINE=InnoDB;
CREATE TABLE audit_http_detail (
 audit_id BIGINT UNSIGNED PRIMARY KEY, http_method VARCHAR(16), route_template VARCHAR(512), status_code SMALLINT UNSIGNED,
 source_ip VARBINARY(16), user_agent VARCHAR(512), duration_ms BIGINT UNSIGNED, request_id VARCHAR(128),
 FOREIGN KEY(audit_id) REFERENCES audit_event(audit_id), CHECK(status_code IS NULL OR status_code BETWEEN 100 AND 599)
) ENGINE=InnoDB;
CREATE TABLE audit_security_detail (
 audit_id BIGINT UNSIGNED PRIMARY KEY, authentication_method VARCHAR(64), authorization_policy VARCHAR(128), decision ENUM('ALLOW','DENY','NOT_APPLICABLE') NOT NULL,
 token_id_hash BINARY(32), session_id_hash BINARY(32), requested_scopes JSON, granted_scopes JSON, failure_code VARCHAR(128),
 FOREIGN KEY(audit_id) REFERENCES audit_event(audit_id)
) ENGINE=InnoDB;
CREATE TABLE audit_data_change (
 change_id BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY, audit_id BIGINT UNSIGNED NOT NULL, entity_type VARCHAR(128) NOT NULL, entity_id VARCHAR(255) NOT NULL,
 operation ENUM('INSERT','UPDATE','DELETE') NOT NULL, changed_fields JSON, before_redacted JSON, after_redacted JSON,
 FOREIGN KEY(audit_id) REFERENCES audit_event(audit_id), INDEX(audit_id), INDEX(entity_type,entity_id)
) ENGINE=InnoDB;
CREATE TABLE audit_ai_detail (
 audit_id BIGINT UNSIGNED PRIMARY KEY, agent_id VARCHAR(128) NOT NULL, execution_id VARCHAR(128) NOT NULL, parent_execution_id VARCHAR(128),
 model_provider VARCHAR(64), model_name VARCHAR(128), model_version VARCHAR(128), tool_name VARCHAR(128), prompt_template_id VARCHAR(128), prompt_hash BINARY(32), response_hash BINARY(32),
 input_tokens BIGINT UNSIGNED, output_tokens BIGINT UNSIGNED, estimated_cost DECIMAL(18,8), currency CHAR(3),
 approval_required BOOLEAN NOT NULL DEFAULT FALSE, approval_id VARCHAR(128), approval_status ENUM('NOT_REQUIRED','PENDING','APPROVED','REJECTED') NOT NULL DEFAULT 'NOT_REQUIRED',
 FOREIGN KEY(audit_id) REFERENCES audit_event(audit_id), INDEX(execution_id), INDEX(agent_id), CHECK(estimated_cost IS NULL OR estimated_cost >= 0)
) ENGINE=InnoDB;
CREATE TABLE audit_ingestion_receipt (
 receipt_id BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY, audit_id BIGINT UNSIGNED NOT NULL, broker_cluster VARCHAR(128) NOT NULL, topic_name VARCHAR(249) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 partition_no INT UNSIGNED NOT NULL, message_offset BIGINT UNSIGNED NOT NULL, ingested_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 UNIQUE(broker_cluster,topic_name,partition_no,message_offset), FOREIGN KEY(audit_id) REFERENCES audit_event(audit_id)
) ENGINE=InnoDB;
CREATE TABLE audit_ingestion_failure (
 failure_id BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY, event_id CHAR(36), source_service VARCHAR(128), topic_name VARCHAR(249), partition_no INT UNSIGNED, message_offset BIGINT UNSIGNED,
 error_code VARCHAR(128) NOT NULL, sanitized_error VARCHAR(1000), payload_hash BINARY(32), attempt_count INT UNSIGNED NOT NULL DEFAULT 1,
 status ENUM('OPEN','RETRIED','RESOLVED','DISCARDED') NOT NULL DEFAULT 'OPEN', first_seen_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6), last_seen_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6), INDEX(status,last_seen_at)
) ENGINE=InnoDB;
CREATE TABLE audit_retention_policy (
 policy_id BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY, policy_code VARCHAR(64) NOT NULL UNIQUE, tenant_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin,
 event_category VARCHAR(32) NOT NULL, online_retention_days INT UNSIGNED NOT NULL, archive_retention_days INT UNSIGNED NOT NULL, enabled BOOLEAN NOT NULL DEFAULT TRUE,
 approved_by VARCHAR(255) NOT NULL, effective_at DATETIME(6) NOT NULL, CHECK(online_retention_days > 0 AND archive_retention_days >= online_retention_days), INDEX(tenant_id,event_category,enabled)
) ENGINE=InnoDB;
CREATE TABLE audit_legal_hold (
 hold_id BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY, hold_code VARCHAR(64) NOT NULL UNIQUE, tenant_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin,
 from_time DATETIME(6) NOT NULL, to_time DATETIME(6), reason VARCHAR(1000) NOT NULL, created_by VARCHAR(255) NOT NULL, created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6), released_by VARCHAR(255), released_at DATETIME(6),
 CHECK(to_time IS NULL OR to_time >= from_time), INDEX(tenant_id,released_at,from_time)
) ENGINE=InnoDB;
CREATE TABLE audit_archive_manifest (
 manifest_id BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY, archive_id CHAR(36) NOT NULL UNIQUE, tenant_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin,
 storage_object_uri VARCHAR(1024) NOT NULL, object_version VARCHAR(255), content_sha256 BINARY(32) NOT NULL, event_count BIGINT UNSIGNED NOT NULL,
 from_time DATETIME(6) NOT NULL, to_time DATETIME(6) NOT NULL, created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6), verified_at DATETIME(6), immutable_until DATETIME(6),
 CHECK(to_time >= from_time), INDEX(tenant_id,from_time,to_time)
) ENGINE=InnoDB;
CREATE TABLE audit_export_job (
 export_id BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY, public_id CHAR(36) NOT NULL UNIQUE, tenant_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin,
 requested_by VARCHAR(255) NOT NULL, query_filter JSON NOT NULL, purpose VARCHAR(500) NOT NULL, status ENUM('PENDING','RUNNING','COMPLETED','FAILED','EXPIRED') NOT NULL DEFAULT 'PENDING',
 requested_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6), completed_at DATETIME(6), expires_at DATETIME(6), storage_object_uri VARCHAR(1024), result_count BIGINT UNSIGNED,
 INDEX(status,requested_at), INDEX(tenant_id,requested_at)
) ENGINE=InnoDB;
-- Do not grant UPDATE or DELETE on audit_event or its detail tables to runtime writers.
-- Archive/purge requires a separate controlled principal, verified archive and legal-hold checks.
-- Store no access tokens, passwords, raw prompts or unredacted sensitive payloads.
