-- Rollingstone SCM SaaS | 110 | scm_voice_picking_db
-- MySQL 8.0.16+ / 8.4; execute once on empty schema. External refs are logical.
CREATE DATABASE IF NOT EXISTS `scm_voice_picking_db` CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
USE `scm_voice_picking_db`;
SET SESSION time_zone = '+00:00';

CREATE TABLE tenant_registry (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  tenant_code VARCHAR(100) NOT NULL,
  status ENUM('ACTIVE','SUSPENDED','OFFBOARDED') NOT NULL,
  source_version BIGINT UNSIGNED NOT NULL,
  synchronized_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  PRIMARY KEY (tenant_id), UNIQUE KEY (tenant_code)
) ENGINE=InnoDB;

CREATE TABLE `voice_profile` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `facility_ref` BIGINT UNSIGNED NOT NULL,
  `profile_code` VARCHAR(100) NOT NULL,
  `locale_code` VARCHAR(100) NOT NULL,
  `version` BIGINT UNSIGNED NOT NULL,
  `state` VARCHAR(100) NOT NULL,
  lifecycle_status ENUM('ACTIVE','INACTIVE','DRAFT','ARCHIVED') NOT NULL DEFAULT 'ACTIVE',
  row_version BIGINT UNSIGNED NOT NULL DEFAULT 0,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  created_by VARCHAR(255) NOT NULL,
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  updated_by VARCHAR(255) NOT NULL,
  PRIMARY KEY (tenant_id, id),
  UNIQUE KEY (id),
  KEY ix_tenant_lifecycle (tenant_id, lifecycle_status, id),
  FOREIGN KEY (tenant_id) REFERENCES tenant_registry(tenant_id) ,
  UNIQUE KEY (tenant_id, `facility_ref`, `profile_code`, `version`)
) ENGINE=InnoDB;

CREATE TABLE `voice_device` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `facility_ref` BIGINT UNSIGNED NOT NULL,
  `device_ref` BIGINT UNSIGNED NOT NULL,
  `profile_id` BIGINT UNSIGNED NOT NULL,
  `state` VARCHAR(100) NOT NULL,
  lifecycle_status ENUM('ACTIVE','INACTIVE','DRAFT','ARCHIVED') NOT NULL DEFAULT 'ACTIVE',
  row_version BIGINT UNSIGNED NOT NULL DEFAULT 0,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  created_by VARCHAR(255) NOT NULL,
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  updated_by VARCHAR(255) NOT NULL,
  PRIMARY KEY (tenant_id, id),
  UNIQUE KEY (id),
  KEY ix_tenant_lifecycle (tenant_id, lifecycle_status, id),
  FOREIGN KEY (tenant_id) REFERENCES tenant_registry(tenant_id) ,
  FOREIGN KEY (tenant_id, `profile_id`) REFERENCES `voice_profile` (tenant_id, id),
  UNIQUE KEY (tenant_id, `facility_ref`, `device_ref`)
) ENGINE=InnoDB;

CREATE TABLE `voice_vocabulary` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `profile_id` BIGINT UNSIGNED NOT NULL,
  `phrase_code` VARCHAR(100) NOT NULL,
  `spoken_text` VARCHAR(100) NOT NULL,
  `action_code` VARCHAR(100) NOT NULL,
  lifecycle_status ENUM('ACTIVE','INACTIVE','DRAFT','ARCHIVED') NOT NULL DEFAULT 'ACTIVE',
  row_version BIGINT UNSIGNED NOT NULL DEFAULT 0,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  created_by VARCHAR(255) NOT NULL,
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  updated_by VARCHAR(255) NOT NULL,
  PRIMARY KEY (tenant_id, id),
  UNIQUE KEY (id),
  KEY ix_tenant_lifecycle (tenant_id, lifecycle_status, id),
  FOREIGN KEY (tenant_id) REFERENCES tenant_registry(tenant_id) ,
  FOREIGN KEY (tenant_id, `profile_id`) REFERENCES `voice_profile` (tenant_id, id),
  UNIQUE KEY (tenant_id, `profile_id`, `phrase_code`)
) ENGINE=InnoDB;

CREATE TABLE `voice_flow` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `profile_id` BIGINT UNSIGNED NOT NULL,
  `flow_code` VARCHAR(100) NOT NULL,
  `version` BIGINT UNSIGNED NOT NULL,
  `state` VARCHAR(100) NOT NULL,
  lifecycle_status ENUM('ACTIVE','INACTIVE','DRAFT','ARCHIVED') NOT NULL DEFAULT 'ACTIVE',
  row_version BIGINT UNSIGNED NOT NULL DEFAULT 0,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  created_by VARCHAR(255) NOT NULL,
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  updated_by VARCHAR(255) NOT NULL,
  PRIMARY KEY (tenant_id, id),
  UNIQUE KEY (id),
  KEY ix_tenant_lifecycle (tenant_id, lifecycle_status, id),
  FOREIGN KEY (tenant_id) REFERENCES tenant_registry(tenant_id) ,
  FOREIGN KEY (tenant_id, `profile_id`) REFERENCES `voice_profile` (tenant_id, id),
  UNIQUE KEY (tenant_id, `profile_id`, `flow_code`, `version`)
) ENGINE=InnoDB;

CREATE TABLE `flow_step` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `flow_id` BIGINT UNSIGNED NOT NULL,
  `step_no` BIGINT UNSIGNED NOT NULL,
  `prompt_code` VARCHAR(100) NOT NULL,
  `expected_action` VARCHAR(100) NOT NULL,
  lifecycle_status ENUM('ACTIVE','INACTIVE','DRAFT','ARCHIVED') NOT NULL DEFAULT 'ACTIVE',
  row_version BIGINT UNSIGNED NOT NULL DEFAULT 0,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  created_by VARCHAR(255) NOT NULL,
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  updated_by VARCHAR(255) NOT NULL,
  PRIMARY KEY (tenant_id, id),
  UNIQUE KEY (id),
  KEY ix_tenant_lifecycle (tenant_id, lifecycle_status, id),
  FOREIGN KEY (tenant_id) REFERENCES tenant_registry(tenant_id) ,
  FOREIGN KEY (tenant_id, `flow_id`) REFERENCES `voice_flow` (tenant_id, id),
  UNIQUE KEY (tenant_id, `flow_id`, `step_no`)
) ENGINE=InnoDB;

CREATE TABLE `voice_session` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `device_id` BIGINT UNSIGNED NOT NULL,
  `operator_subject` VARCHAR(100) NOT NULL,
  `session_uuid` BINARY(16) NOT NULL,
  `started_at` DATETIME(6) NOT NULL,
  `ended_at` DATETIME(6) NULL,
  lifecycle_status ENUM('ACTIVE','INACTIVE','DRAFT','ARCHIVED') NOT NULL DEFAULT 'ACTIVE',
  row_version BIGINT UNSIGNED NOT NULL DEFAULT 0,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  created_by VARCHAR(255) NOT NULL,
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  updated_by VARCHAR(255) NOT NULL,
  PRIMARY KEY (tenant_id, id),
  UNIQUE KEY (id),
  KEY ix_tenant_lifecycle (tenant_id, lifecycle_status, id),
  FOREIGN KEY (tenant_id) REFERENCES tenant_registry(tenant_id) ,
  FOREIGN KEY (tenant_id, `device_id`) REFERENCES `voice_device` (tenant_id, id),
  UNIQUE KEY (tenant_id, `session_uuid`),
  CHECK (ended_at IS NULL OR ended_at >= started_at)
) ENGINE=InnoDB;

CREATE TABLE `active_session` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `device_id` BIGINT UNSIGNED NOT NULL,
  `session_id` BIGINT UNSIGNED NOT NULL,
  lifecycle_status ENUM('ACTIVE','INACTIVE','DRAFT','ARCHIVED') NOT NULL DEFAULT 'ACTIVE',
  row_version BIGINT UNSIGNED NOT NULL DEFAULT 0,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  created_by VARCHAR(255) NOT NULL,
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  updated_by VARCHAR(255) NOT NULL,
  PRIMARY KEY (tenant_id, id),
  UNIQUE KEY (id),
  KEY ix_tenant_lifecycle (tenant_id, lifecycle_status, id),
  FOREIGN KEY (tenant_id) REFERENCES tenant_registry(tenant_id) ,
  FOREIGN KEY (tenant_id, `device_id`) REFERENCES `voice_device` (tenant_id, id),
  FOREIGN KEY (tenant_id, `session_id`) REFERENCES `voice_session` (tenant_id, id),
  UNIQUE KEY (tenant_id, `device_id`)
) ENGINE=InnoDB;

CREATE TABLE `voice_work` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `session_id` BIGINT UNSIGNED NOT NULL,
  `task_ref` BIGINT UNSIGNED NOT NULL,
  `picking_work_ref` BIGINT UNSIGNED NOT NULL,
  `expected_version` BIGINT UNSIGNED NOT NULL,
  `state` VARCHAR(100) NOT NULL,
  lifecycle_status ENUM('ACTIVE','INACTIVE','DRAFT','ARCHIVED') NOT NULL DEFAULT 'ACTIVE',
  row_version BIGINT UNSIGNED NOT NULL DEFAULT 0,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  created_by VARCHAR(255) NOT NULL,
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  updated_by VARCHAR(255) NOT NULL,
  PRIMARY KEY (tenant_id, id),
  UNIQUE KEY (id),
  KEY ix_tenant_lifecycle (tenant_id, lifecycle_status, id),
  FOREIGN KEY (tenant_id) REFERENCES tenant_registry(tenant_id) ,
  FOREIGN KEY (tenant_id, `session_id`) REFERENCES `voice_session` (tenant_id, id)
) ENGINE=InnoDB;

CREATE TABLE `step_execution` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `work_id` BIGINT UNSIGNED NOT NULL,
  `step_id` BIGINT UNSIGNED NOT NULL,
  `sequence_no` BIGINT UNSIGNED NOT NULL,
  `state` VARCHAR(100) NOT NULL,
  lifecycle_status ENUM('ACTIVE','INACTIVE','DRAFT','ARCHIVED') NOT NULL DEFAULT 'ACTIVE',
  row_version BIGINT UNSIGNED NOT NULL DEFAULT 0,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  created_by VARCHAR(255) NOT NULL,
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  updated_by VARCHAR(255) NOT NULL,
  PRIMARY KEY (tenant_id, id),
  UNIQUE KEY (id),
  KEY ix_tenant_lifecycle (tenant_id, lifecycle_status, id),
  FOREIGN KEY (tenant_id) REFERENCES tenant_registry(tenant_id) ,
  FOREIGN KEY (tenant_id, `work_id`) REFERENCES `voice_work` (tenant_id, id),
  FOREIGN KEY (tenant_id, `step_id`) REFERENCES `flow_step` (tenant_id, id),
  UNIQUE KEY (tenant_id, `work_id`, `sequence_no`)
) ENGINE=InnoDB;

CREATE TABLE `voice_prompt` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `execution_id` BIGINT UNSIGNED NOT NULL,
  `prompt_uuid` BINARY(16) NOT NULL,
  `prompt_code` VARCHAR(100) NOT NULL,
  `emitted_at` DATETIME(6) NOT NULL,
  lifecycle_status ENUM('ACTIVE','INACTIVE','DRAFT','ARCHIVED') NOT NULL DEFAULT 'ACTIVE',
  row_version BIGINT UNSIGNED NOT NULL DEFAULT 0,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  created_by VARCHAR(255) NOT NULL,
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  updated_by VARCHAR(255) NOT NULL,
  PRIMARY KEY (tenant_id, id),
  UNIQUE KEY (id),
  KEY ix_tenant_lifecycle (tenant_id, lifecycle_status, id),
  FOREIGN KEY (tenant_id) REFERENCES tenant_registry(tenant_id) ,
  FOREIGN KEY (tenant_id, `execution_id`) REFERENCES `step_execution` (tenant_id, id),
  UNIQUE KEY (tenant_id, `prompt_uuid`)
) ENGINE=InnoDB;

CREATE TABLE `voice_response` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `prompt_id` BIGINT UNSIGNED NOT NULL,
  `response_uuid` BINARY(16) NOT NULL,
  `recognized_action` VARCHAR(100) NOT NULL,
  `confidence` DECIMAL(20,6) NOT NULL,
  `received_at` DATETIME(6) NOT NULL,
  lifecycle_status ENUM('ACTIVE','INACTIVE','DRAFT','ARCHIVED') NOT NULL DEFAULT 'ACTIVE',
  row_version BIGINT UNSIGNED NOT NULL DEFAULT 0,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  created_by VARCHAR(255) NOT NULL,
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  updated_by VARCHAR(255) NOT NULL,
  PRIMARY KEY (tenant_id, id),
  UNIQUE KEY (id),
  KEY ix_tenant_lifecycle (tenant_id, lifecycle_status, id),
  FOREIGN KEY (tenant_id) REFERENCES tenant_registry(tenant_id) ,
  FOREIGN KEY (tenant_id, `prompt_id`) REFERENCES `voice_prompt` (tenant_id, id),
  CHECK (`confidence` >= 0),
  UNIQUE KEY (tenant_id, `response_uuid`),
  CHECK (confidence <= 1)
) ENGINE=InnoDB;

CREATE TABLE `check_digit_challenge` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `execution_id` BIGINT UNSIGNED NOT NULL,
  `expected_hash` BINARY(32) NOT NULL,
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
  FOREIGN KEY (tenant_id) REFERENCES tenant_registry(tenant_id) ,
  FOREIGN KEY (tenant_id, `execution_id`) REFERENCES `step_execution` (tenant_id, id)
) ENGINE=InnoDB;

CREATE TABLE `challenge_result` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `challenge_id` BIGINT UNSIGNED NOT NULL,
  `response_id` BIGINT UNSIGNED NOT NULL,
  `result` VARCHAR(100) NOT NULL,
  `checked_at` DATETIME(6) NOT NULL,
  lifecycle_status ENUM('ACTIVE','INACTIVE','DRAFT','ARCHIVED') NOT NULL DEFAULT 'ACTIVE',
  row_version BIGINT UNSIGNED NOT NULL DEFAULT 0,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  created_by VARCHAR(255) NOT NULL,
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  updated_by VARCHAR(255) NOT NULL,
  PRIMARY KEY (tenant_id, id),
  UNIQUE KEY (id),
  KEY ix_tenant_lifecycle (tenant_id, lifecycle_status, id),
  FOREIGN KEY (tenant_id) REFERENCES tenant_registry(tenant_id) ,
  FOREIGN KEY (tenant_id, `challenge_id`) REFERENCES `check_digit_challenge` (tenant_id, id),
  FOREIGN KEY (tenant_id, `response_id`) REFERENCES `voice_response` (tenant_id, id),
  UNIQUE KEY (tenant_id, `challenge_id`, `response_id`)
) ENGINE=InnoDB;

CREATE TABLE `pick_command` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `work_id` BIGINT UNSIGNED NOT NULL,
  `response_id` BIGINT UNSIGNED NOT NULL,
  `command_uuid` BINARY(16) NOT NULL,
  `quantity` DECIMAL(20,6) NOT NULL,
  `state` VARCHAR(100) NOT NULL,
  lifecycle_status ENUM('ACTIVE','INACTIVE','DRAFT','ARCHIVED') NOT NULL DEFAULT 'ACTIVE',
  row_version BIGINT UNSIGNED NOT NULL DEFAULT 0,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  created_by VARCHAR(255) NOT NULL,
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  updated_by VARCHAR(255) NOT NULL,
  PRIMARY KEY (tenant_id, id),
  UNIQUE KEY (id),
  KEY ix_tenant_lifecycle (tenant_id, lifecycle_status, id),
  FOREIGN KEY (tenant_id) REFERENCES tenant_registry(tenant_id) ,
  FOREIGN KEY (tenant_id, `work_id`) REFERENCES `voice_work` (tenant_id, id),
  FOREIGN KEY (tenant_id, `response_id`) REFERENCES `voice_response` (tenant_id, id),
  CHECK (`quantity` >= 0),
  UNIQUE KEY (tenant_id, `command_uuid`)
) ENGINE=InnoDB;

CREATE TABLE `pick_result` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `command_id` BIGINT UNSIGNED NOT NULL,
  `event_uuid` BINARY(16) NOT NULL,
  `picking_confirmation_ref` BIGINT UNSIGNED NULL,
  `state` VARCHAR(100) NOT NULL,
  lifecycle_status ENUM('ACTIVE','INACTIVE','DRAFT','ARCHIVED') NOT NULL DEFAULT 'ACTIVE',
  row_version BIGINT UNSIGNED NOT NULL DEFAULT 0,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  created_by VARCHAR(255) NOT NULL,
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  updated_by VARCHAR(255) NOT NULL,
  PRIMARY KEY (tenant_id, id),
  UNIQUE KEY (id),
  KEY ix_tenant_lifecycle (tenant_id, lifecycle_status, id),
  FOREIGN KEY (tenant_id) REFERENCES tenant_registry(tenant_id) ,
  FOREIGN KEY (tenant_id, `command_id`) REFERENCES `pick_command` (tenant_id, id),
  UNIQUE KEY (tenant_id, `event_uuid`)
) ENGINE=InnoDB;

CREATE TABLE `voice_retry` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `execution_id` BIGINT UNSIGNED NOT NULL,
  `retry_no` BIGINT UNSIGNED NOT NULL,
  `reason_code` VARCHAR(100) NOT NULL,
  lifecycle_status ENUM('ACTIVE','INACTIVE','DRAFT','ARCHIVED') NOT NULL DEFAULT 'ACTIVE',
  row_version BIGINT UNSIGNED NOT NULL DEFAULT 0,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  created_by VARCHAR(255) NOT NULL,
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  updated_by VARCHAR(255) NOT NULL,
  PRIMARY KEY (tenant_id, id),
  UNIQUE KEY (id),
  KEY ix_tenant_lifecycle (tenant_id, lifecycle_status, id),
  FOREIGN KEY (tenant_id) REFERENCES tenant_registry(tenant_id) ,
  FOREIGN KEY (tenant_id, `execution_id`) REFERENCES `step_execution` (tenant_id, id),
  UNIQUE KEY (tenant_id, `execution_id`, `retry_no`)
) ENGINE=InnoDB;

CREATE TABLE `voice_handoff` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `work_id` BIGINT UNSIGNED NOT NULL,
  `next_device_ref` BIGINT UNSIGNED NOT NULL,
  `reason_code` VARCHAR(100) NOT NULL,
  `state` VARCHAR(100) NOT NULL,
  lifecycle_status ENUM('ACTIVE','INACTIVE','DRAFT','ARCHIVED') NOT NULL DEFAULT 'ACTIVE',
  row_version BIGINT UNSIGNED NOT NULL DEFAULT 0,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  created_by VARCHAR(255) NOT NULL,
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  updated_by VARCHAR(255) NOT NULL,
  PRIMARY KEY (tenant_id, id),
  UNIQUE KEY (id),
  KEY ix_tenant_lifecycle (tenant_id, lifecycle_status, id),
  FOREIGN KEY (tenant_id) REFERENCES tenant_registry(tenant_id) ,
  FOREIGN KEY (tenant_id, `work_id`) REFERENCES `voice_work` (tenant_id, id)
) ENGINE=InnoDB;

CREATE TABLE `session_event` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `session_id` BIGINT UNSIGNED NOT NULL,
  `event_uuid` BINARY(16) NOT NULL,
  `event_type` VARCHAR(100) NOT NULL,
  `occurred_at` DATETIME(6) NOT NULL,
  lifecycle_status ENUM('ACTIVE','INACTIVE','DRAFT','ARCHIVED') NOT NULL DEFAULT 'ACTIVE',
  row_version BIGINT UNSIGNED NOT NULL DEFAULT 0,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  created_by VARCHAR(255) NOT NULL,
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  updated_by VARCHAR(255) NOT NULL,
  PRIMARY KEY (tenant_id, id),
  UNIQUE KEY (id),
  KEY ix_tenant_lifecycle (tenant_id, lifecycle_status, id),
  FOREIGN KEY (tenant_id) REFERENCES tenant_registry(tenant_id) ,
  FOREIGN KEY (tenant_id, `session_id`) REFERENCES `voice_session` (tenant_id, id),
  UNIQUE KEY (tenant_id, `event_uuid`)
) ENGINE=InnoDB;

CREATE TABLE `voice_metric` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `session_id` BIGINT UNSIGNED NOT NULL,
  `measured_at` DATETIME(6) NOT NULL,
  `recognition_failures` BIGINT UNSIGNED NOT NULL,
  `completed_steps` BIGINT UNSIGNED NOT NULL,
  lifecycle_status ENUM('ACTIVE','INACTIVE','DRAFT','ARCHIVED') NOT NULL DEFAULT 'ACTIVE',
  row_version BIGINT UNSIGNED NOT NULL DEFAULT 0,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  created_by VARCHAR(255) NOT NULL,
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  updated_by VARCHAR(255) NOT NULL,
  PRIMARY KEY (tenant_id, id),
  UNIQUE KEY (id),
  KEY ix_tenant_lifecycle (tenant_id, lifecycle_status, id),
  FOREIGN KEY (tenant_id) REFERENCES tenant_registry(tenant_id) ,
  FOREIGN KEY (tenant_id, `session_id`) REFERENCES `voice_session` (tenant_id, id)
) ENGINE=InnoDB;

CREATE TABLE `voice_exception` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `work_id` BIGINT UNSIGNED NOT NULL,
  `reason_code` VARCHAR(100) NOT NULL,
  `details` JSON NOT NULL,
  `state` VARCHAR(100) NOT NULL,
  lifecycle_status ENUM('ACTIVE','INACTIVE','DRAFT','ARCHIVED') NOT NULL DEFAULT 'ACTIVE',
  row_version BIGINT UNSIGNED NOT NULL DEFAULT 0,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  created_by VARCHAR(255) NOT NULL,
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  updated_by VARCHAR(255) NOT NULL,
  PRIMARY KEY (tenant_id, id),
  UNIQUE KEY (id),
  KEY ix_tenant_lifecycle (tenant_id, lifecycle_status, id),
  FOREIGN KEY (tenant_id) REFERENCES tenant_registry(tenant_id) ,
  FOREIGN KEY (tenant_id, `work_id`) REFERENCES `voice_work` (tenant_id, id)
) ENGINE=InnoDB;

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
