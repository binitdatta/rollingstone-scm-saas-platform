-- Rollingstone SCM SaaS | 94 | scm_consignment_db
-- MySQL 8.0.16+ / 8.4; execute once on empty schema. External refs are logical.
CREATE DATABASE IF NOT EXISTS `scm_consignment_db` CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
USE `scm_consignment_db`;
SET SESSION time_zone = '+00:00';

CREATE TABLE tenant_registry (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  tenant_code VARCHAR(100) NOT NULL,
  status ENUM('ACTIVE','SUSPENDED','OFFBOARDED') NOT NULL,
  source_version BIGINT UNSIGNED NOT NULL,
  synchronized_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  PRIMARY KEY (tenant_id), UNIQUE KEY (tenant_code)
) ENGINE=InnoDB;

CREATE TABLE `consignment_agreement` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `agreement_code` VARCHAR(100) NOT NULL,
  `supplier_ref` BIGINT UNSIGNED NOT NULL,
  `owner_ref` BIGINT UNSIGNED NOT NULL,
  `legal_entity_ref` BIGINT UNSIGNED NOT NULL,
  `currency` CHAR(3) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `valid_from` DATE NOT NULL,
  `valid_to` DATE NULL,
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
  UNIQUE KEY (tenant_id, `agreement_code`),
  CHECK (valid_to IS NULL OR valid_to >= valid_from)
) ENGINE=InnoDB;

CREATE TABLE `agreement_item` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `agreement_id` BIGINT UNSIGNED NOT NULL,
  `item_ref` BIGINT UNSIGNED NOT NULL,
  `facility_ref` BIGINT UNSIGNED NOT NULL,
  `unit_price` DECIMAL(20,6) NOT NULL,
  `uom` VARCHAR(100) NOT NULL,
  `max_quantity` DECIMAL(20,6) NOT NULL,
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
  FOREIGN KEY (tenant_id, `agreement_id`) REFERENCES `consignment_agreement` (tenant_id, id),
  CHECK (`unit_price` >= 0),
  CHECK (`max_quantity` >= 0),
  UNIQUE KEY (tenant_id, `agreement_id`, `item_ref`, `facility_ref`)
) ENGINE=InnoDB;

CREATE TABLE `ownership_policy` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `agreement_id` BIGINT UNSIGNED NOT NULL,
  `trigger_type` VARCHAR(100) NOT NULL,
  `settlement_days` BIGINT UNSIGNED NOT NULL,
  `effective_from` DATE NOT NULL,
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
  FOREIGN KEY (tenant_id, `agreement_id`) REFERENCES `consignment_agreement` (tenant_id, id),
  UNIQUE KEY (tenant_id, `agreement_id`, `trigger_type`, `effective_from`)
) ENGINE=InnoDB;

CREATE TABLE `consigned_receipt` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `agreement_item_id` BIGINT UNSIGNED NOT NULL,
  `receipt_line_ref` BIGINT UNSIGNED NOT NULL,
  `inventory_event` BINARY(16) NOT NULL,
  `quantity` DECIMAL(20,6) NOT NULL,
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
  FOREIGN KEY (tenant_id, `agreement_item_id`) REFERENCES `agreement_item` (tenant_id, id),
  CHECK (`quantity` >= 0),
  UNIQUE KEY (tenant_id, `inventory_event`)
) ENGINE=InnoDB;

CREATE TABLE `consumption_event` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `agreement_item_id` BIGINT UNSIGNED NOT NULL,
  `inventory_event` BINARY(16) NOT NULL,
  `stock_ref` BIGINT UNSIGNED NOT NULL,
  `quantity` DECIMAL(20,6) NOT NULL,
  `consumed_at` DATETIME(6) NOT NULL,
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
  FOREIGN KEY (tenant_id, `agreement_item_id`) REFERENCES `agreement_item` (tenant_id, id),
  CHECK (`quantity` >= 0),
  UNIQUE KEY (tenant_id, `inventory_event`)
) ENGINE=InnoDB;

CREATE TABLE `consumption_balance` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `consumption_id` BIGINT UNSIGNED NOT NULL,
  `consumed_qty` DECIMAL(20,6) NOT NULL,
  `claimed_qty` DECIMAL(20,6) NOT NULL,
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
  FOREIGN KEY (tenant_id, `consumption_id`) REFERENCES `consumption_event` (tenant_id, id),
  CHECK (`consumed_qty` >= 0),
  CHECK (`claimed_qty` >= 0),
  UNIQUE KEY (tenant_id, `consumption_id`),
  CHECK (claimed_qty <= consumed_qty)
) ENGINE=InnoDB;

CREATE TABLE `ownership_transfer` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `consumption_id` BIGINT UNSIGNED NOT NULL,
  `command_uuid` BINARY(16) NOT NULL,
  `from_owner_ref` BIGINT UNSIGNED NOT NULL,
  `to_owner_ref` BIGINT UNSIGNED NOT NULL,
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
  FOREIGN KEY (tenant_id, `consumption_id`) REFERENCES `consumption_event` (tenant_id, id),
  CHECK (`quantity` >= 0),
  UNIQUE KEY (tenant_id, `command_uuid`),
  CHECK (from_owner_ref <> to_owner_ref)
) ENGINE=InnoDB;

CREATE TABLE `transfer_result` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `transfer_id` BIGINT UNSIGNED NOT NULL,
  `result_uuid` BINARY(16) NOT NULL,
  `inventory_transaction_ref` BIGINT UNSIGNED NULL,
  `state` VARCHAR(100) NOT NULL,
  `confirmed_at` DATETIME(6) NOT NULL,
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
  FOREIGN KEY (tenant_id, `transfer_id`) REFERENCES `ownership_transfer` (tenant_id, id),
  UNIQUE KEY (tenant_id, `result_uuid`)
) ENGINE=InnoDB;

CREATE TABLE `settlement_period` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `agreement_id` BIGINT UNSIGNED NOT NULL,
  `starts_on` DATE NOT NULL,
  `ends_on` DATE NOT NULL,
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
  FOREIGN KEY (tenant_id, `agreement_id`) REFERENCES `consignment_agreement` (tenant_id, id),
  UNIQUE KEY (tenant_id, `agreement_id`, `starts_on`),
  CHECK (ends_on >= starts_on)
) ENGINE=InnoDB;

CREATE TABLE `settlement` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `period_id` BIGINT UNSIGNED NOT NULL,
  `settlement_no` VARCHAR(100) NOT NULL,
  `currency` CHAR(3) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `state` VARCHAR(100) NOT NULL,
  `total_amount` DECIMAL(20,6) NOT NULL,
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
  FOREIGN KEY (tenant_id, `period_id`) REFERENCES `settlement_period` (tenant_id, id),
  UNIQUE KEY (tenant_id, `settlement_no`)
) ENGINE=InnoDB;

CREATE TABLE `settlement_line` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `settlement_id` BIGINT UNSIGNED NOT NULL,
  `consumption_id` BIGINT UNSIGNED NOT NULL,
  `quantity` DECIMAL(20,6) NOT NULL,
  `unit_price` DECIMAL(20,6) NOT NULL,
  `amount` DECIMAL(20,6) NOT NULL,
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
  FOREIGN KEY (tenant_id, `settlement_id`) REFERENCES `settlement` (tenant_id, id),
  FOREIGN KEY (tenant_id, `consumption_id`) REFERENCES `consumption_event` (tenant_id, id),
  CHECK (`quantity` >= 0),
  CHECK (`unit_price` >= 0),
  UNIQUE KEY (tenant_id, `settlement_id`, `consumption_id`)
) ENGINE=InnoDB;

CREATE TABLE `settlement_claim` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `line_id` BIGINT UNSIGNED NOT NULL,
  `consumption_id` BIGINT UNSIGNED NOT NULL,
  `quantity` DECIMAL(20,6) NOT NULL,
  `claim_uuid` BINARY(16) NOT NULL,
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
  FOREIGN KEY (tenant_id, `line_id`) REFERENCES `settlement_line` (tenant_id, id),
  FOREIGN KEY (tenant_id, `consumption_id`) REFERENCES `consumption_event` (tenant_id, id),
  CHECK (`quantity` >= 0),
  UNIQUE KEY (tenant_id, `claim_uuid`)
) ENGINE=InnoDB;

CREATE TABLE `settlement_approval` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `settlement_id` BIGINT UNSIGNED NOT NULL,
  `approver` VARCHAR(100) NOT NULL,
  `decision` VARCHAR(100) NOT NULL,
  `decided_at` DATETIME(6) NOT NULL,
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
  FOREIGN KEY (tenant_id, `settlement_id`) REFERENCES `settlement` (tenant_id, id),
  UNIQUE KEY (tenant_id, `settlement_id`, `approver`)
) ENGINE=InnoDB;

CREATE TABLE `payable_dispatch` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `settlement_id` BIGINT UNSIGNED NOT NULL,
  `command_uuid` BINARY(16) NOT NULL,
  `state` VARCHAR(100) NOT NULL,
  `payable_ref` BIGINT UNSIGNED NULL,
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
  FOREIGN KEY (tenant_id, `settlement_id`) REFERENCES `settlement` (tenant_id, id),
  UNIQUE KEY (tenant_id, `command_uuid`)
) ENGINE=InnoDB;

CREATE TABLE `consignment_return` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `agreement_item_id` BIGINT UNSIGNED NOT NULL,
  `return_ref` BIGINT UNSIGNED NOT NULL,
  `quantity` DECIMAL(20,6) NOT NULL,
  `command_uuid` BINARY(16) NOT NULL,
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
  FOREIGN KEY (tenant_id, `agreement_item_id`) REFERENCES `agreement_item` (tenant_id, id),
  CHECK (`quantity` >= 0),
  UNIQUE KEY (tenant_id, `command_uuid`)
) ENGINE=InnoDB;

CREATE TABLE `return_confirmation` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `return_id` BIGINT UNSIGNED NOT NULL,
  `event_uuid` BINARY(16) NOT NULL,
  `inventory_transaction_ref` BIGINT UNSIGNED NOT NULL,
  `quantity` DECIMAL(20,6) NOT NULL,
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
  FOREIGN KEY (tenant_id, `return_id`) REFERENCES `consignment_return` (tenant_id, id),
  CHECK (`quantity` >= 0),
  UNIQUE KEY (tenant_id, `event_uuid`)
) ENGINE=InnoDB;

CREATE TABLE `ownership_snapshot` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `agreement_item_id` BIGINT UNSIGNED NOT NULL,
  `observed_at` DATETIME(6) NOT NULL,
  `on_hand` DECIMAL(20,6) NOT NULL,
  `source_version` BIGINT UNSIGNED NOT NULL,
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
  FOREIGN KEY (tenant_id, `agreement_item_id`) REFERENCES `agreement_item` (tenant_id, id),
  CHECK (`on_hand` >= 0),
  UNIQUE KEY (tenant_id, `agreement_item_id`, `source_version`)
) ENGINE=InnoDB;

CREATE TABLE `reconciliation_run` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `agreement_id` BIGINT UNSIGNED NOT NULL,
  `run_uuid` BINARY(16) NOT NULL,
  `cutoff_at` DATETIME(6) NOT NULL,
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
  FOREIGN KEY (tenant_id, `agreement_id`) REFERENCES `consignment_agreement` (tenant_id, id),
  UNIQUE KEY (tenant_id, `run_uuid`)
) ENGINE=InnoDB;

CREATE TABLE `reconciliation_line` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `run_id` BIGINT UNSIGNED NOT NULL,
  `agreement_item_id` BIGINT UNSIGNED NOT NULL,
  `expected_qty` DECIMAL(20,6) NOT NULL,
  `actual_qty` DECIMAL(20,6) NOT NULL,
  `variance_qty` DECIMAL(20,6) NOT NULL,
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
  FOREIGN KEY (tenant_id, `run_id`) REFERENCES `reconciliation_run` (tenant_id, id),
  FOREIGN KEY (tenant_id, `agreement_item_id`) REFERENCES `agreement_item` (tenant_id, id),
  CHECK (`expected_qty` >= 0),
  CHECK (`actual_qty` >= 0),
  UNIQUE KEY (tenant_id, `run_id`, `agreement_item_id`)
) ENGINE=InnoDB;

CREATE TABLE `consignment_exception` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `agreement_id` BIGINT UNSIGNED NOT NULL,
  `exception_code` VARCHAR(100) NOT NULL,
  `details` JSON NOT NULL,
  `state` VARCHAR(100) NOT NULL,
  `detected_at` DATETIME(6) NOT NULL,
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
  FOREIGN KEY (tenant_id, `agreement_id`) REFERENCES `consignment_agreement` (tenant_id, id)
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
