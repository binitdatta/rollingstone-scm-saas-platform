-- Rollingstone SCM SaaS | 70 | scm_ai_audit_db
-- Redacted AI execution evidence, distributed traces and audit integrity.
-- MySQL 8.0.16+ / 8.4; run once on empty schema. UTC; external references are logical.
CREATE DATABASE IF NOT EXISTS `scm_ai_audit_db` CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
USE `scm_ai_audit_db`;
SET SESSION time_zone = '+00:00';

-- Local projection of authorized platform tenants; populated by provisioning/events.
CREATE TABLE tenant_registry (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  tenant_code VARCHAR(100) NOT NULL,
  status ENUM('ACTIVE','SUSPENDED','OFFBOARDED') NOT NULL,
  source_version BIGINT UNSIGNED NOT NULL,
  synchronized_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  PRIMARY KEY (tenant_id), UNIQUE KEY (tenant_code)
) ENGINE=InnoDB;

CREATE TABLE `audit_source` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `source_code` VARCHAR(100) NOT NULL,
  `domain_code` VARCHAR(64) NOT NULL,
  lifecycle_status ENUM('ACTIVE','INACTIVE','DRAFT','ARCHIVED') NOT NULL DEFAULT 'ACTIVE',
  row_version BIGINT UNSIGNED NOT NULL DEFAULT 0,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  created_by VARCHAR(255) NOT NULL,
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  updated_by VARCHAR(255) NOT NULL,
  PRIMARY KEY (tenant_id, id),
  UNIQUE KEY (id),
  KEY ix_tenant_lifecycle (tenant_id, lifecycle_status, id),
  FOREIGN KEY (tenant_id) REFERENCES tenant_registry(tenant_id),
  UNIQUE KEY (tenant_id, `source_code`)
) ENGINE=InnoDB;

CREATE TABLE `execution_trace` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `trace_uuid` BINARY(16) NOT NULL,
  `run_uuid` BINARY(16) NOT NULL,
  `agent_version_ref` BIGINT UNSIGNED NOT NULL,
  `initiator_hash` BINARY(32) NOT NULL,
  `started_at` DATETIME(6) NOT NULL,
  lifecycle_status ENUM('ACTIVE','INACTIVE','DRAFT','ARCHIVED') NOT NULL DEFAULT 'ACTIVE',
  row_version BIGINT UNSIGNED NOT NULL DEFAULT 0,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  created_by VARCHAR(255) NOT NULL,
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  updated_by VARCHAR(255) NOT NULL,
  PRIMARY KEY (tenant_id, id),
  UNIQUE KEY (id),
  KEY ix_tenant_lifecycle (tenant_id, lifecycle_status, id),
  FOREIGN KEY (tenant_id) REFERENCES tenant_registry(tenant_id),
  UNIQUE KEY (tenant_id, `trace_uuid`),
  KEY (tenant_id, `run_uuid`)
) ENGINE=InnoDB;

CREATE TABLE `trace_span` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `trace_id` BIGINT UNSIGNED NOT NULL,
  `span_key` VARCHAR(100) NOT NULL,
  `parent_span_id` BIGINT UNSIGNED NULL,
  `operation` VARCHAR(100) NOT NULL,
  `started_at` DATETIME(6) NOT NULL,
  `ended_at` DATETIME(6) NULL,
  `status` VARCHAR(64) NOT NULL,
  lifecycle_status ENUM('ACTIVE','INACTIVE','DRAFT','ARCHIVED') NOT NULL DEFAULT 'ACTIVE',
  row_version BIGINT UNSIGNED NOT NULL DEFAULT 0,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  created_by VARCHAR(255) NOT NULL,
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  updated_by VARCHAR(255) NOT NULL,
  PRIMARY KEY (tenant_id, id),
  UNIQUE KEY (id),
  KEY ix_tenant_lifecycle (tenant_id, lifecycle_status, id),
  FOREIGN KEY (tenant_id) REFERENCES tenant_registry(tenant_id),
  FOREIGN KEY (tenant_id, `trace_id`) REFERENCES `execution_trace` (tenant_id, id),
  FOREIGN KEY (tenant_id, `parent_span_id`) REFERENCES `trace_span` (tenant_id, id),
  UNIQUE KEY (tenant_id, `trace_id`, `span_key`),
  CHECK (`ended_at` IS NULL OR `ended_at`>=`started_at`)
) ENGINE=InnoDB;

CREATE TABLE `audit_event` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `source_id` BIGINT UNSIGNED NOT NULL,
  `trace_id` BIGINT UNSIGNED NULL,
  `event_uuid` BINARY(16) NOT NULL,
  `event_type` VARCHAR(100) NOT NULL,
  `occurred_at` DATETIME(6) NOT NULL,
  `received_at` DATETIME(6) NOT NULL,
  `content_hash` BINARY(32) NOT NULL,
  `redacted_ref` VARCHAR(512) NULL,
  lifecycle_status ENUM('ACTIVE','INACTIVE','DRAFT','ARCHIVED') NOT NULL DEFAULT 'ACTIVE',
  row_version BIGINT UNSIGNED NOT NULL DEFAULT 0,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  created_by VARCHAR(255) NOT NULL,
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  updated_by VARCHAR(255) NOT NULL,
  PRIMARY KEY (tenant_id, id),
  UNIQUE KEY (id),
  KEY ix_tenant_lifecycle (tenant_id, lifecycle_status, id),
  FOREIGN KEY (tenant_id) REFERENCES tenant_registry(tenant_id),
  FOREIGN KEY (tenant_id, `source_id`) REFERENCES `audit_source` (tenant_id, id),
  FOREIGN KEY (tenant_id, `trace_id`) REFERENCES `execution_trace` (tenant_id, id),
  UNIQUE KEY (tenant_id, `event_uuid`),
  KEY (tenant_id, `event_type`, `occurred_at`)
) ENGINE=InnoDB;

CREATE TABLE `model_event` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `event_id` BIGINT UNSIGNED NOT NULL,
  `request_uuid` BINARY(16) NOT NULL,
  `model_version_ref` BIGINT UNSIGNED NOT NULL,
  `input_tokens` BIGINT UNSIGNED NOT NULL,
  `output_tokens` BIGINT UNSIGNED NOT NULL,
  `outcome` VARCHAR(64) NOT NULL,
  lifecycle_status ENUM('ACTIVE','INACTIVE','DRAFT','ARCHIVED') NOT NULL DEFAULT 'ACTIVE',
  row_version BIGINT UNSIGNED NOT NULL DEFAULT 0,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  created_by VARCHAR(255) NOT NULL,
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  updated_by VARCHAR(255) NOT NULL,
  PRIMARY KEY (tenant_id, id),
  UNIQUE KEY (id),
  KEY ix_tenant_lifecycle (tenant_id, lifecycle_status, id),
  FOREIGN KEY (tenant_id) REFERENCES tenant_registry(tenant_id),
  FOREIGN KEY (tenant_id, `event_id`) REFERENCES `audit_event` (tenant_id, id),
  UNIQUE KEY (tenant_id, `event_id`)
) ENGINE=InnoDB;

CREATE TABLE `tool_event` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `event_id` BIGINT UNSIGNED NOT NULL,
  `invocation_uuid` BINARY(16) NOT NULL,
  `tool_version_ref` BIGINT UNSIGNED NOT NULL,
  `argument_hash` BINARY(32) NOT NULL,
  `outcome` VARCHAR(64) NOT NULL,
  lifecycle_status ENUM('ACTIVE','INACTIVE','DRAFT','ARCHIVED') NOT NULL DEFAULT 'ACTIVE',
  row_version BIGINT UNSIGNED NOT NULL DEFAULT 0,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  created_by VARCHAR(255) NOT NULL,
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  updated_by VARCHAR(255) NOT NULL,
  PRIMARY KEY (tenant_id, id),
  UNIQUE KEY (id),
  KEY ix_tenant_lifecycle (tenant_id, lifecycle_status, id),
  FOREIGN KEY (tenant_id) REFERENCES tenant_registry(tenant_id),
  FOREIGN KEY (tenant_id, `event_id`) REFERENCES `audit_event` (tenant_id, id),
  UNIQUE KEY (tenant_id, `event_id`)
) ENGINE=InnoDB;

CREATE TABLE `policy_event` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `event_id` BIGINT UNSIGNED NOT NULL,
  `decision_uuid` BINARY(16) NOT NULL,
  `policy_version_ref` BIGINT UNSIGNED NOT NULL,
  `outcome` VARCHAR(64) NOT NULL,
  lifecycle_status ENUM('ACTIVE','INACTIVE','DRAFT','ARCHIVED') NOT NULL DEFAULT 'ACTIVE',
  row_version BIGINT UNSIGNED NOT NULL DEFAULT 0,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  created_by VARCHAR(255) NOT NULL,
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  updated_by VARCHAR(255) NOT NULL,
  PRIMARY KEY (tenant_id, id),
  UNIQUE KEY (id),
  KEY ix_tenant_lifecycle (tenant_id, lifecycle_status, id),
  FOREIGN KEY (tenant_id) REFERENCES tenant_registry(tenant_id),
  FOREIGN KEY (tenant_id, `event_id`) REFERENCES `audit_event` (tenant_id, id),
  UNIQUE KEY (tenant_id, `event_id`)
) ENGINE=InnoDB;

CREATE TABLE `approval_event` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `event_id` BIGINT UNSIGNED NOT NULL,
  `approval_uuid` BINARY(16) NOT NULL,
  `action_hash` BINARY(32) NOT NULL,
  `outcome` VARCHAR(64) NOT NULL,
  lifecycle_status ENUM('ACTIVE','INACTIVE','DRAFT','ARCHIVED') NOT NULL DEFAULT 'ACTIVE',
  row_version BIGINT UNSIGNED NOT NULL DEFAULT 0,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  created_by VARCHAR(255) NOT NULL,
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  updated_by VARCHAR(255) NOT NULL,
  PRIMARY KEY (tenant_id, id),
  UNIQUE KEY (id),
  KEY ix_tenant_lifecycle (tenant_id, lifecycle_status, id),
  FOREIGN KEY (tenant_id) REFERENCES tenant_registry(tenant_id),
  FOREIGN KEY (tenant_id, `event_id`) REFERENCES `audit_event` (tenant_id, id),
  UNIQUE KEY (tenant_id, `event_id`)
) ENGINE=InnoDB;

CREATE TABLE `business_effect` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `event_id` BIGINT UNSIGNED NOT NULL,
  `command_uuid` BINARY(16) NOT NULL,
  `target_service` VARCHAR(100) NOT NULL,
  `result_code` VARCHAR(64) NOT NULL,
  lifecycle_status ENUM('ACTIVE','INACTIVE','DRAFT','ARCHIVED') NOT NULL DEFAULT 'ACTIVE',
  row_version BIGINT UNSIGNED NOT NULL DEFAULT 0,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  created_by VARCHAR(255) NOT NULL,
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  updated_by VARCHAR(255) NOT NULL,
  PRIMARY KEY (tenant_id, id),
  UNIQUE KEY (id),
  KEY ix_tenant_lifecycle (tenant_id, lifecycle_status, id),
  FOREIGN KEY (tenant_id) REFERENCES tenant_registry(tenant_id),
  FOREIGN KEY (tenant_id, `event_id`) REFERENCES `audit_event` (tenant_id, id),
  UNIQUE KEY (tenant_id, `event_id`)
) ENGINE=InnoDB;

CREATE TABLE `retrieval_event` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `event_id` BIGINT UNSIGNED NOT NULL,
  `retrieval_uuid` BINARY(16) NOT NULL,
  `asset_ref` BIGINT UNSIGNED NOT NULL,
  `result_count` INT UNSIGNED NOT NULL,
  lifecycle_status ENUM('ACTIVE','INACTIVE','DRAFT','ARCHIVED') NOT NULL DEFAULT 'ACTIVE',
  row_version BIGINT UNSIGNED NOT NULL DEFAULT 0,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  created_by VARCHAR(255) NOT NULL,
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  updated_by VARCHAR(255) NOT NULL,
  PRIMARY KEY (tenant_id, id),
  UNIQUE KEY (id),
  KEY ix_tenant_lifecycle (tenant_id, lifecycle_status, id),
  FOREIGN KEY (tenant_id) REFERENCES tenant_registry(tenant_id),
  FOREIGN KEY (tenant_id, `event_id`) REFERENCES `audit_event` (tenant_id, id),
  UNIQUE KEY (tenant_id, `event_id`)
) ENGINE=InnoDB;

CREATE TABLE `redaction_record` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `event_id` BIGINT UNSIGNED NOT NULL,
  `data_class` VARCHAR(64) NOT NULL,
  `count_removed` INT UNSIGNED NOT NULL,
  `method` VARCHAR(64) NOT NULL,
  lifecycle_status ENUM('ACTIVE','INACTIVE','DRAFT','ARCHIVED') NOT NULL DEFAULT 'ACTIVE',
  row_version BIGINT UNSIGNED NOT NULL DEFAULT 0,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  created_by VARCHAR(255) NOT NULL,
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  updated_by VARCHAR(255) NOT NULL,
  PRIMARY KEY (tenant_id, id),
  UNIQUE KEY (id),
  KEY ix_tenant_lifecycle (tenant_id, lifecycle_status, id),
  FOREIGN KEY (tenant_id) REFERENCES tenant_registry(tenant_id),
  FOREIGN KEY (tenant_id, `event_id`) REFERENCES `audit_event` (tenant_id, id)
) ENGINE=InnoDB;

CREATE TABLE `content_access` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `event_id` BIGINT UNSIGNED NOT NULL,
  `actor_hash` BINARY(32) NOT NULL,
  `purpose_code` VARCHAR(64) NOT NULL,
  `decision` VARCHAR(64) NOT NULL,
  `accessed_at` DATETIME(6) NOT NULL,
  lifecycle_status ENUM('ACTIVE','INACTIVE','DRAFT','ARCHIVED') NOT NULL DEFAULT 'ACTIVE',
  row_version BIGINT UNSIGNED NOT NULL DEFAULT 0,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  created_by VARCHAR(255) NOT NULL,
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  updated_by VARCHAR(255) NOT NULL,
  PRIMARY KEY (tenant_id, id),
  UNIQUE KEY (id),
  KEY ix_tenant_lifecycle (tenant_id, lifecycle_status, id),
  FOREIGN KEY (tenant_id) REFERENCES tenant_registry(tenant_id),
  FOREIGN KEY (tenant_id, `event_id`) REFERENCES `audit_event` (tenant_id, id)
) ENGINE=InnoDB;

CREATE TABLE `audit_chain` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `chain_code` VARCHAR(100) NOT NULL,
  `scope_code` VARCHAR(64) NOT NULL,
  lifecycle_status ENUM('ACTIVE','INACTIVE','DRAFT','ARCHIVED') NOT NULL DEFAULT 'ACTIVE',
  row_version BIGINT UNSIGNED NOT NULL DEFAULT 0,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  created_by VARCHAR(255) NOT NULL,
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  updated_by VARCHAR(255) NOT NULL,
  PRIMARY KEY (tenant_id, id),
  UNIQUE KEY (id),
  KEY ix_tenant_lifecycle (tenant_id, lifecycle_status, id),
  FOREIGN KEY (tenant_id) REFERENCES tenant_registry(tenant_id),
  UNIQUE KEY (tenant_id, `chain_code`)
) ENGINE=InnoDB;

CREATE TABLE `chain_entry` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `chain_id` BIGINT UNSIGNED NOT NULL,
  `event_id` BIGINT UNSIGNED NOT NULL,
  `sequence_no` BIGINT UNSIGNED NOT NULL,
  `previous_hash` BINARY(32) NOT NULL,
  `entry_hash` BINARY(32) NOT NULL,
  lifecycle_status ENUM('ACTIVE','INACTIVE','DRAFT','ARCHIVED') NOT NULL DEFAULT 'ACTIVE',
  row_version BIGINT UNSIGNED NOT NULL DEFAULT 0,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  created_by VARCHAR(255) NOT NULL,
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  updated_by VARCHAR(255) NOT NULL,
  PRIMARY KEY (tenant_id, id),
  UNIQUE KEY (id),
  KEY ix_tenant_lifecycle (tenant_id, lifecycle_status, id),
  FOREIGN KEY (tenant_id) REFERENCES tenant_registry(tenant_id),
  FOREIGN KEY (tenant_id, `chain_id`) REFERENCES `audit_chain` (tenant_id, id),
  FOREIGN KEY (tenant_id, `event_id`) REFERENCES `audit_event` (tenant_id, id),
  UNIQUE KEY (tenant_id, `chain_id`, `sequence_no`),
  UNIQUE KEY (tenant_id, `chain_id`, `event_id`)
) ENGINE=InnoDB;

CREATE TABLE `chain_anchor` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `chain_id` BIGINT UNSIGNED NOT NULL,
  `sequence_no` BIGINT UNSIGNED NOT NULL,
  `anchor_hash` BINARY(32) NOT NULL,
  `signature_ref` VARCHAR(512) NOT NULL,
  `anchored_at` DATETIME(6) NOT NULL,
  lifecycle_status ENUM('ACTIVE','INACTIVE','DRAFT','ARCHIVED') NOT NULL DEFAULT 'ACTIVE',
  row_version BIGINT UNSIGNED NOT NULL DEFAULT 0,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  created_by VARCHAR(255) NOT NULL,
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  updated_by VARCHAR(255) NOT NULL,
  PRIMARY KEY (tenant_id, id),
  UNIQUE KEY (id),
  KEY ix_tenant_lifecycle (tenant_id, lifecycle_status, id),
  FOREIGN KEY (tenant_id) REFERENCES tenant_registry(tenant_id),
  FOREIGN KEY (tenant_id, `chain_id`) REFERENCES `audit_chain` (tenant_id, id),
  UNIQUE KEY (tenant_id, `chain_id`, `sequence_no`)
) ENGINE=InnoDB;

CREATE TABLE `integrity_check` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `chain_id` BIGINT UNSIGNED NOT NULL,
  `run_uuid` BINARY(16) NOT NULL,
  `checked_at` DATETIME(6) NOT NULL,
  `result` VARCHAR(64) NOT NULL,
  lifecycle_status ENUM('ACTIVE','INACTIVE','DRAFT','ARCHIVED') NOT NULL DEFAULT 'ACTIVE',
  row_version BIGINT UNSIGNED NOT NULL DEFAULT 0,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  created_by VARCHAR(255) NOT NULL,
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  updated_by VARCHAR(255) NOT NULL,
  PRIMARY KEY (tenant_id, id),
  UNIQUE KEY (id),
  KEY ix_tenant_lifecycle (tenant_id, lifecycle_status, id),
  FOREIGN KEY (tenant_id) REFERENCES tenant_registry(tenant_id),
  FOREIGN KEY (tenant_id, `chain_id`) REFERENCES `audit_chain` (tenant_id, id),
  UNIQUE KEY (tenant_id, `run_uuid`)
) ENGINE=InnoDB;

CREATE TABLE `integrity_issue` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `check_id` BIGINT UNSIGNED NOT NULL,
  `sequence_no` BIGINT UNSIGNED NOT NULL,
  `issue_code` VARCHAR(64) NOT NULL,
  lifecycle_status ENUM('ACTIVE','INACTIVE','DRAFT','ARCHIVED') NOT NULL DEFAULT 'ACTIVE',
  row_version BIGINT UNSIGNED NOT NULL DEFAULT 0,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  created_by VARCHAR(255) NOT NULL,
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  updated_by VARCHAR(255) NOT NULL,
  PRIMARY KEY (tenant_id, id),
  UNIQUE KEY (id),
  KEY ix_tenant_lifecycle (tenant_id, lifecycle_status, id),
  FOREIGN KEY (tenant_id) REFERENCES tenant_registry(tenant_id),
  FOREIGN KEY (tenant_id, `check_id`) REFERENCES `integrity_check` (tenant_id, id)
) ENGINE=InnoDB;

CREATE TABLE `retention_policy` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `policy_code` VARCHAR(100) NOT NULL,
  `retention_days` INT UNSIGNED NOT NULL,
  `classification` VARCHAR(64) NOT NULL,
  lifecycle_status ENUM('ACTIVE','INACTIVE','DRAFT','ARCHIVED') NOT NULL DEFAULT 'ACTIVE',
  row_version BIGINT UNSIGNED NOT NULL DEFAULT 0,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  created_by VARCHAR(255) NOT NULL,
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  updated_by VARCHAR(255) NOT NULL,
  PRIMARY KEY (tenant_id, id),
  UNIQUE KEY (id),
  KEY ix_tenant_lifecycle (tenant_id, lifecycle_status, id),
  FOREIGN KEY (tenant_id) REFERENCES tenant_registry(tenant_id),
  UNIQUE KEY (tenant_id, `policy_code`),
  CHECK (`retention_days`>0)
) ENGINE=InnoDB;

CREATE TABLE `event_retention` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `event_id` BIGINT UNSIGNED NOT NULL,
  `policy_id` BIGINT UNSIGNED NOT NULL,
  `expires_at` DATETIME(6) NOT NULL,
  lifecycle_status ENUM('ACTIVE','INACTIVE','DRAFT','ARCHIVED') NOT NULL DEFAULT 'ACTIVE',
  row_version BIGINT UNSIGNED NOT NULL DEFAULT 0,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  created_by VARCHAR(255) NOT NULL,
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  updated_by VARCHAR(255) NOT NULL,
  PRIMARY KEY (tenant_id, id),
  UNIQUE KEY (id),
  KEY ix_tenant_lifecycle (tenant_id, lifecycle_status, id),
  FOREIGN KEY (tenant_id) REFERENCES tenant_registry(tenant_id),
  FOREIGN KEY (tenant_id, `event_id`) REFERENCES `audit_event` (tenant_id, id),
  FOREIGN KEY (tenant_id, `policy_id`) REFERENCES `retention_policy` (tenant_id, id),
  UNIQUE KEY (tenant_id, `event_id`),
  KEY (tenant_id, `expires_at`)
) ENGINE=InnoDB;

CREATE TABLE `evidence_hold` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `event_id` BIGINT UNSIGNED NOT NULL,
  `hold_ref` VARCHAR(100) NOT NULL,
  `placed_at` DATETIME(6) NOT NULL,
  `released_at` DATETIME(6) NULL,
  lifecycle_status ENUM('ACTIVE','INACTIVE','DRAFT','ARCHIVED') NOT NULL DEFAULT 'ACTIVE',
  row_version BIGINT UNSIGNED NOT NULL DEFAULT 0,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  created_by VARCHAR(255) NOT NULL,
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  updated_by VARCHAR(255) NOT NULL,
  PRIMARY KEY (tenant_id, id),
  UNIQUE KEY (id),
  KEY ix_tenant_lifecycle (tenant_id, lifecycle_status, id),
  FOREIGN KEY (tenant_id) REFERENCES tenant_registry(tenant_id),
  FOREIGN KEY (tenant_id, `event_id`) REFERENCES `audit_event` (tenant_id, id),
  UNIQUE KEY (tenant_id, `event_id`, `hold_ref`),
  CHECK (`released_at` IS NULL OR `released_at`>=`placed_at`)
) ENGINE=InnoDB;

CREATE TABLE `audit_export` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `export_uuid` BINARY(16) NOT NULL,
  `requested_by` VARCHAR(255) NOT NULL,
  `filter_hash` BINARY(32) NOT NULL,
  `artifact_ref` VARCHAR(512) NULL,
  `status` VARCHAR(64) NOT NULL,
  lifecycle_status ENUM('ACTIVE','INACTIVE','DRAFT','ARCHIVED') NOT NULL DEFAULT 'ACTIVE',
  row_version BIGINT UNSIGNED NOT NULL DEFAULT 0,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  created_by VARCHAR(255) NOT NULL,
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  updated_by VARCHAR(255) NOT NULL,
  PRIMARY KEY (tenant_id, id),
  UNIQUE KEY (id),
  KEY ix_tenant_lifecycle (tenant_id, lifecycle_status, id),
  FOREIGN KEY (tenant_id) REFERENCES tenant_registry(tenant_id),
  UNIQUE KEY (tenant_id, `export_uuid`)
) ENGINE=InnoDB;

CREATE TABLE `export_event` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `export_id` BIGINT UNSIGNED NOT NULL,
  `event_id` BIGINT UNSIGNED NOT NULL,
  lifecycle_status ENUM('ACTIVE','INACTIVE','DRAFT','ARCHIVED') NOT NULL DEFAULT 'ACTIVE',
  row_version BIGINT UNSIGNED NOT NULL DEFAULT 0,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  created_by VARCHAR(255) NOT NULL,
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  updated_by VARCHAR(255) NOT NULL,
  PRIMARY KEY (tenant_id, id),
  UNIQUE KEY (id),
  KEY ix_tenant_lifecycle (tenant_id, lifecycle_status, id),
  FOREIGN KEY (tenant_id) REFERENCES tenant_registry(tenant_id),
  FOREIGN KEY (tenant_id, `export_id`) REFERENCES `audit_export` (tenant_id, id),
  FOREIGN KEY (tenant_id, `event_id`) REFERENCES `audit_event` (tenant_id, id),
  UNIQUE KEY (tenant_id, `export_id`, `event_id`)
) ENGINE=InnoDB;

CREATE TABLE `audit_disposal` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `event_id` BIGINT UNSIGNED NOT NULL,
  `request_uuid` BINARY(16) NOT NULL,
  `approved_by` VARCHAR(255) NOT NULL,
  `status` VARCHAR(64) NOT NULL,
  lifecycle_status ENUM('ACTIVE','INACTIVE','DRAFT','ARCHIVED') NOT NULL DEFAULT 'ACTIVE',
  row_version BIGINT UNSIGNED NOT NULL DEFAULT 0,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  created_by VARCHAR(255) NOT NULL,
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  updated_by VARCHAR(255) NOT NULL,
  PRIMARY KEY (tenant_id, id),
  UNIQUE KEY (id),
  KEY ix_tenant_lifecycle (tenant_id, lifecycle_status, id),
  FOREIGN KEY (tenant_id) REFERENCES tenant_registry(tenant_id),
  FOREIGN KEY (tenant_id, `event_id`) REFERENCES `audit_event` (tenant_id, id),
  UNIQUE KEY (tenant_id, `request_uuid`)
) ENGINE=InnoDB;

CREATE TABLE `audit_incident` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `event_id` BIGINT UNSIGNED NULL,
  `incident_ref` BIGINT UNSIGNED NOT NULL,
  `severity` VARCHAR(64) NOT NULL,
  `status` VARCHAR(64) NOT NULL,
  lifecycle_status ENUM('ACTIVE','INACTIVE','DRAFT','ARCHIVED') NOT NULL DEFAULT 'ACTIVE',
  row_version BIGINT UNSIGNED NOT NULL DEFAULT 0,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  created_by VARCHAR(255) NOT NULL,
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  updated_by VARCHAR(255) NOT NULL,
  PRIMARY KEY (tenant_id, id),
  UNIQUE KEY (id),
  KEY ix_tenant_lifecycle (tenant_id, lifecycle_status, id),
  FOREIGN KEY (tenant_id) REFERENCES tenant_registry(tenant_id),
  FOREIGN KEY (tenant_id, `event_id`) REFERENCES `audit_event` (tenant_id, id)
) ENGINE=InnoDB;

CREATE TABLE `audit_metric` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `source_id` BIGINT UNSIGNED NOT NULL,
  `bucket_start` DATETIME(6) NOT NULL,
  `event_count` BIGINT UNSIGNED NOT NULL,
  `rejected_count` BIGINT UNSIGNED NOT NULL,
  lifecycle_status ENUM('ACTIVE','INACTIVE','DRAFT','ARCHIVED') NOT NULL DEFAULT 'ACTIVE',
  row_version BIGINT UNSIGNED NOT NULL DEFAULT 0,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  created_by VARCHAR(255) NOT NULL,
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  updated_by VARCHAR(255) NOT NULL,
  PRIMARY KEY (tenant_id, id),
  UNIQUE KEY (id),
  KEY ix_tenant_lifecycle (tenant_id, lifecycle_status, id),
  FOREIGN KEY (tenant_id) REFERENCES tenant_registry(tenant_id),
  FOREIGN KEY (tenant_id, `source_id`) REFERENCES `audit_source` (tenant_id, id),
  UNIQUE KEY (tenant_id, `source_id`, `bucket_start`)
) ENGINE=InnoDB;

-- External identifiers are owned by this domain; validate polymorphic entity references in service.
CREATE TABLE external_identifier (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  entity_type VARCHAR(64) NOT NULL,
  entity_id BIGINT UNSIGNED NOT NULL,
  source_system VARCHAR(64) NOT NULL,
  external_id VARCHAR(191) NOT NULL,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  PRIMARY KEY (tenant_id, entity_type, source_system, external_id),
  KEY ix_entity (tenant_id, entity_type, entity_id),
  FOREIGN KEY (tenant_id) REFERENCES tenant_registry(tenant_id)
) ENGINE=InnoDB;

-- Write audit and outbox records in the same transaction as the domain mutation.
-- Never include credentials, unmasked banking details or unrestricted PII in JSON payloads.
CREATE TABLE business_audit (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  audit_id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  entity_type VARCHAR(64) NOT NULL,
  entity_id BIGINT UNSIGNED NOT NULL,
  operation ENUM('CREATE','UPDATE','DEACTIVATE','APPROVE','REJECT','DELETE') NOT NULL,
  actor_subject VARCHAR(255) NOT NULL,
  correlation_id VARCHAR(64) NOT NULL,
  changed_fields JSON,
  occurred_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  PRIMARY KEY (audit_id),
  KEY ix_entity_history (tenant_id, entity_type, entity_id, occurred_at),
  KEY ix_correlation (tenant_id, correlation_id),
  FOREIGN KEY (tenant_id) REFERENCES tenant_registry(tenant_id)
) ENGINE=InnoDB;

CREATE TABLE outbox_event (
  event_id BINARY(16) NOT NULL,
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  aggregate_type VARCHAR(64) NOT NULL,
  aggregate_id BIGINT UNSIGNED NOT NULL,
  aggregate_version BIGINT UNSIGNED NOT NULL,
  event_type VARCHAR(100) NOT NULL,
  schema_version SMALLINT UNSIGNED NOT NULL DEFAULT 1,
  payload JSON NOT NULL,
  correlation_id VARCHAR(64) NOT NULL,
  occurred_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  available_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  publish_status ENUM('PENDING','CLAIMED','PUBLISHED','FAILED') NOT NULL DEFAULT 'PENDING',
  attempt_count INT UNSIGNED NOT NULL DEFAULT 0,
  lease_owner VARCHAR(100),
  lease_until DATETIME(6),
  published_at DATETIME(6),
  last_error VARCHAR(1000),
  PRIMARY KEY (event_id),
  UNIQUE KEY uq_aggregate_event (tenant_id, aggregate_type, aggregate_id, aggregate_version, event_type),
  KEY ix_dispatch (publish_status, available_at, occurred_at),
  KEY ix_lease (publish_status, lease_until),
  FOREIGN KEY (tenant_id) REFERENCES tenant_registry(tenant_id)
) ENGINE=InnoDB;

CREATE TABLE inbox_event (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  consumer_name VARCHAR(100) NOT NULL,
  event_id BINARY(16) NOT NULL,
  processed_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  PRIMARY KEY (tenant_id, consumer_name, event_id),
  FOREIGN KEY (tenant_id) REFERENCES tenant_registry(tenant_id)
) ENGINE=InnoDB;

CREATE TABLE idempotency_request (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  client_subject_hash BINARY(32) NOT NULL,
  operation_code VARCHAR(100) NOT NULL,
  request_key VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  request_hash BINARY(32) NOT NULL,
  state ENUM('IN_PROGRESS','COMPLETED') NOT NULL DEFAULT 'IN_PROGRESS',
  response_status SMALLINT UNSIGNED,
  response_resource_id BIGINT UNSIGNED,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  expires_at DATETIME(6) NOT NULL,
  PRIMARY KEY (tenant_id, client_subject_hash, operation_code, request_key),
  KEY ix_expiration (expires_at),
  CHECK (expires_at > created_at),
  FOREIGN KEY (tenant_id) REFERENCES tenant_registry(tenant_id)
) ENGINE=InnoDB;
