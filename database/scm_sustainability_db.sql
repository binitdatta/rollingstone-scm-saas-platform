-- Rollingstone SCM SaaS | 92 | scm_sustainability_db
-- Supply chain emissions, sustainability evidence and carbon accounting.
-- MySQL 8.0.16+ / 8.4; run once on empty schema. UTC; external references are logical.
CREATE DATABASE IF NOT EXISTS `scm_sustainability_db` CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
USE `scm_sustainability_db`;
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

CREATE TABLE `reporting_boundary` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `boundary_code` VARCHAR(100) NOT NULL,
  `legal_entity_ref` BIGINT UNSIGNED NOT NULL,
  `consolidation_method` VARCHAR(64) NOT NULL,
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
  UNIQUE KEY (tenant_id, `boundary_code`)
) ENGINE=InnoDB;

CREATE TABLE `boundary_member` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `boundary_id` BIGINT UNSIGNED NOT NULL,
  `facility_ref` BIGINT UNSIGNED NOT NULL,
  `valid_from` DATE NOT NULL,
  `valid_until` DATE NULL,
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
  FOREIGN KEY (tenant_id, `boundary_id`) REFERENCES `reporting_boundary` (tenant_id, id),
  UNIQUE KEY (tenant_id, `boundary_id`, `facility_ref`, `valid_from`),
  CHECK (`valid_until` IS NULL OR `valid_until`>=`valid_from`)
) ENGINE=InnoDB;

CREATE TABLE `reporting_period` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `boundary_id` BIGINT UNSIGNED NOT NULL,
  `starts_on` DATE NOT NULL,
  `ends_on` DATE NOT NULL,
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
  FOREIGN KEY (tenant_id, `boundary_id`) REFERENCES `reporting_boundary` (tenant_id, id),
  UNIQUE KEY (tenant_id, `boundary_id`, `starts_on`),
  CHECK (`ends_on`>=`starts_on`)
) ENGINE=InnoDB;

CREATE TABLE `factor_source` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `source_code` VARCHAR(100) NOT NULL,
  `publisher` VARCHAR(100) NOT NULL,
  `methodology_ref` VARCHAR(512) NOT NULL,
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

CREATE TABLE `factor_version` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `source_id` BIGINT UNSIGNED NOT NULL,
  `version_code` VARCHAR(100) NOT NULL,
  `published_on` DATE NOT NULL,
  `content_hash` BINARY(32) NOT NULL,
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
  FOREIGN KEY (tenant_id, `source_id`) REFERENCES `factor_source` (tenant_id, id),
  UNIQUE KEY (tenant_id, `source_id`, `version_code`)
) ENGINE=InnoDB;

CREATE TABLE `emission_factor` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `version_id` BIGINT UNSIGNED NOT NULL,
  `factor_code` VARCHAR(100) NOT NULL,
  `geography` VARCHAR(64) NOT NULL,
  `activity_uom` VARCHAR(64) NOT NULL,
  `gas_code` VARCHAR(64) NOT NULL,
  `kg_co2e_per_unit` DECIMAL(20,8) NOT NULL,
  `valid_from` DATE NOT NULL,
  `valid_until` DATE NULL,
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
  FOREIGN KEY (tenant_id, `version_id`) REFERENCES `factor_version` (tenant_id, id),
  UNIQUE KEY (tenant_id, `version_id`, `factor_code`, `geography`, `gas_code`),
  CHECK (`kg_co2e_per_unit`>=0 AND (`valid_until` IS NULL OR `valid_until`>=`valid_from`))
) ENGINE=InnoDB;

CREATE TABLE `activity_record` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `period_id` BIGINT UNSIGNED NOT NULL,
  `event_uuid` BINARY(16) NOT NULL,
  `activity_type` VARCHAR(64) NOT NULL,
  `source_service` VARCHAR(64) NOT NULL,
  `source_ref` VARCHAR(100) NOT NULL,
  `facility_ref` BIGINT UNSIGNED NULL,
  `quantity` DECIMAL(20,6) NOT NULL,
  `uom` VARCHAR(64) NOT NULL,
  `occurred_at` DATETIME(6) NOT NULL,
  `evidence_ref` VARCHAR(512) NULL,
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
  FOREIGN KEY (tenant_id, `period_id`) REFERENCES `reporting_period` (tenant_id, id),
  UNIQUE KEY (tenant_id, `event_uuid`),
  CHECK (`quantity`>=0)
) ENGINE=InnoDB;

CREATE TABLE `activity_correction` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `activity_id` BIGINT UNSIGNED NOT NULL,
  `correction_uuid` BINARY(16) NOT NULL,
  `quantity_delta` DECIMAL(20,6) NOT NULL,
  `reason` VARCHAR(1000) NOT NULL,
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
  FOREIGN KEY (tenant_id, `activity_id`) REFERENCES `activity_record` (tenant_id, id),
  UNIQUE KEY (tenant_id, `correction_uuid`),
  CHECK (`quantity_delta`<>0)
) ENGINE=InnoDB;

CREATE TABLE `calculation_run` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `period_id` BIGINT UNSIGNED NOT NULL,
  `run_uuid` BINARY(16) NOT NULL,
  `methodology_version` VARCHAR(100) NOT NULL,
  `input_hash` BINARY(32) NOT NULL,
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
  FOREIGN KEY (tenant_id, `period_id`) REFERENCES `reporting_period` (tenant_id, id),
  UNIQUE KEY (tenant_id, `run_uuid`)
) ENGINE=InnoDB;

CREATE TABLE `emission_result` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `run_id` BIGINT UNSIGNED NOT NULL,
  `activity_id` BIGINT UNSIGNED NOT NULL,
  `factor_id` BIGINT UNSIGNED NOT NULL,
  `scope_no` INT UNSIGNED NOT NULL,
  `category_code` VARCHAR(64) NOT NULL,
  `quantity_used` DECIMAL(20,6) NOT NULL,
  `kg_co2e` DECIMAL(20,6) NOT NULL,
  `method_code` VARCHAR(64) NOT NULL,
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
  FOREIGN KEY (tenant_id, `run_id`) REFERENCES `calculation_run` (tenant_id, id),
  FOREIGN KEY (tenant_id, `activity_id`) REFERENCES `activity_record` (tenant_id, id),
  FOREIGN KEY (tenant_id, `factor_id`) REFERENCES `emission_factor` (tenant_id, id),
  UNIQUE KEY (tenant_id, `run_id`, `activity_id`, `factor_id`, `scope_no`, `category_code`),
  CHECK (`scope_no` BETWEEN 1 AND 3 AND `quantity_used`>=0 AND `kg_co2e`>=0)
) ENGINE=InnoDB;

CREATE TABLE `emission_allocation` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `result_id` BIGINT UNSIGNED NOT NULL,
  `target_type` VARCHAR(64) NOT NULL,
  `target_ref` VARCHAR(100) NOT NULL,
  `allocation_fraction` DECIMAL(20,8) NOT NULL,
  `allocated_kg_co2e` DECIMAL(20,6) NOT NULL,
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
  FOREIGN KEY (tenant_id, `result_id`) REFERENCES `emission_result` (tenant_id, id),
  UNIQUE KEY (tenant_id, `result_id`, `target_type`, `target_ref`),
  CHECK (`allocation_fraction`>=0 AND `allocation_fraction`<=1 AND `allocated_kg_co2e`>=0)
) ENGINE=InnoDB;

CREATE TABLE `supplier_disclosure` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `supplier_ref` BIGINT UNSIGNED NOT NULL,
  `reporting_year` INT UNSIGNED NOT NULL,
  `disclosure_ref` VARCHAR(512) NOT NULL,
  `verification_status` VARCHAR(64) NOT NULL,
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
  UNIQUE KEY (tenant_id, `supplier_ref`, `reporting_year`)
) ENGINE=InnoDB;

CREATE TABLE `supplier_emission` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `disclosure_id` BIGINT UNSIGNED NOT NULL,
  `item_ref` BIGINT UNSIGNED NOT NULL,
  `uom` VARCHAR(64) NOT NULL,
  `kg_co2e_per_unit` DECIMAL(20,8) NOT NULL,
  `evidence_ref` VARCHAR(512) NOT NULL,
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
  FOREIGN KEY (tenant_id, `disclosure_id`) REFERENCES `supplier_disclosure` (tenant_id, id),
  UNIQUE KEY (tenant_id, `disclosure_id`, `item_ref`, `uom`),
  CHECK (`kg_co2e_per_unit`>=0)
) ENGINE=InnoDB;

CREATE TABLE `energy_attribute` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `period_id` BIGINT UNSIGNED NOT NULL,
  `facility_ref` BIGINT UNSIGNED NOT NULL,
  `certificate_ref` VARCHAR(100) NOT NULL,
  `energy_qty` DECIMAL(20,6) NOT NULL,
  `uom` VARCHAR(64) NOT NULL,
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
  FOREIGN KEY (tenant_id, `period_id`) REFERENCES `reporting_period` (tenant_id, id),
  UNIQUE KEY (tenant_id, `certificate_ref`),
  CHECK (`energy_qty`>0)
) ENGINE=InnoDB;

CREATE TABLE `carbon_target` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `boundary_id` BIGINT UNSIGNED NOT NULL,
  `scope_no` INT UNSIGNED NOT NULL,
  `baseline_year` INT UNSIGNED NOT NULL,
  `target_year` INT UNSIGNED NOT NULL,
  `baseline_kg` DECIMAL(20,6) NOT NULL,
  `reduction_fraction` DECIMAL(20,8) NOT NULL,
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
  FOREIGN KEY (tenant_id, `boundary_id`) REFERENCES `reporting_boundary` (tenant_id, id),
  CHECK (`scope_no` BETWEEN 1 AND 3 AND `target_year`>`baseline_year` AND `baseline_kg`>=0 AND `reduction_fraction`>=0 AND `reduction_fraction`<=1)
) ENGINE=InnoDB;

CREATE TABLE `reduction_project` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `boundary_id` BIGINT UNSIGNED NOT NULL,
  `project_code` VARCHAR(100) NOT NULL,
  `description` VARCHAR(1000) NOT NULL,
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
  FOREIGN KEY (tenant_id, `boundary_id`) REFERENCES `reporting_boundary` (tenant_id, id),
  UNIQUE KEY (tenant_id, `boundary_id`, `project_code`)
) ENGINE=InnoDB;

CREATE TABLE `project_measurement` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `project_id` BIGINT UNSIGNED NOT NULL,
  `period_id` BIGINT UNSIGNED NOT NULL,
  `estimated_avoided_kg` DECIMAL(20,6) NOT NULL,
  `verified_avoided_kg` DECIMAL(20,6) NULL,
  `evidence_ref` VARCHAR(512) NOT NULL,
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
  FOREIGN KEY (tenant_id, `project_id`) REFERENCES `reduction_project` (tenant_id, id),
  FOREIGN KEY (tenant_id, `period_id`) REFERENCES `reporting_period` (tenant_id, id),
  CHECK (`estimated_avoided_kg`>=0 AND (`verified_avoided_kg` IS NULL OR `verified_avoided_kg`>=0))
) ENGINE=InnoDB;

CREATE TABLE `waste_record` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `period_id` BIGINT UNSIGNED NOT NULL,
  `facility_ref` BIGINT UNSIGNED NOT NULL,
  `event_uuid` BINARY(16) NOT NULL,
  `waste_type` VARCHAR(64) NOT NULL,
  `disposition` VARCHAR(64) NOT NULL,
  `weight_kg` DECIMAL(20,6) NOT NULL,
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
  FOREIGN KEY (tenant_id, `period_id`) REFERENCES `reporting_period` (tenant_id, id),
  UNIQUE KEY (tenant_id, `event_uuid`),
  CHECK (`weight_kg`>=0)
) ENGINE=InnoDB;

CREATE TABLE `water_record` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `period_id` BIGINT UNSIGNED NOT NULL,
  `facility_ref` BIGINT UNSIGNED NOT NULL,
  `event_uuid` BINARY(16) NOT NULL,
  `volume_m3` DECIMAL(20,6) NOT NULL,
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
  FOREIGN KEY (tenant_id, `period_id`) REFERENCES `reporting_period` (tenant_id, id),
  UNIQUE KEY (tenant_id, `event_uuid`),
  CHECK (`volume_m3`>=0)
) ENGINE=InnoDB;

CREATE TABLE `emission_review` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `run_id` BIGINT UNSIGNED NOT NULL,
  `reviewer` VARCHAR(255) NOT NULL,
  `decision` VARCHAR(64) NOT NULL,
  `decided_at` DATETIME(6) NOT NULL,
  `evidence_ref` VARCHAR(512) NOT NULL,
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
  FOREIGN KEY (tenant_id, `run_id`) REFERENCES `calculation_run` (tenant_id, id)
) ENGINE=InnoDB;

CREATE TABLE `emission_inventory` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `period_id` BIGINT UNSIGNED NOT NULL,
  `run_id` BIGINT UNSIGNED NOT NULL,
  `revision` INT UNSIGNED NOT NULL,
  `total_kg_co2e` DECIMAL(20,6) NOT NULL,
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
  FOREIGN KEY (tenant_id, `period_id`) REFERENCES `reporting_period` (tenant_id, id),
  FOREIGN KEY (tenant_id, `run_id`) REFERENCES `calculation_run` (tenant_id, id),
  UNIQUE KEY (tenant_id, `period_id`, `revision`),
  CHECK (`total_kg_co2e`>=0)
) ENGINE=InnoDB;

CREATE TABLE `inventory_breakdown` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `inventory_id` BIGINT UNSIGNED NOT NULL,
  `scope_no` INT UNSIGNED NOT NULL,
  `category_code` VARCHAR(64) NOT NULL,
  `kg_co2e` DECIMAL(20,6) NOT NULL,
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
  FOREIGN KEY (tenant_id, `inventory_id`) REFERENCES `emission_inventory` (tenant_id, id),
  UNIQUE KEY (tenant_id, `inventory_id`, `scope_no`, `category_code`),
  CHECK (`scope_no` BETWEEN 1 AND 3 AND `kg_co2e`>=0)
) ENGINE=InnoDB;

CREATE TABLE `report_publication` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `inventory_id` BIGINT UNSIGNED NOT NULL,
  `publication_uuid` BINARY(16) NOT NULL,
  `report_ref` VARCHAR(512) NOT NULL,
  `content_hash` BINARY(32) NOT NULL,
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
  FOREIGN KEY (tenant_id, `inventory_id`) REFERENCES `emission_inventory` (tenant_id, id),
  UNIQUE KEY (tenant_id, `publication_uuid`)
) ENGINE=InnoDB;

CREATE TABLE `assurance_finding` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `inventory_id` BIGINT UNSIGNED NOT NULL,
  `severity` VARCHAR(64) NOT NULL,
  `description` VARCHAR(1000) NOT NULL,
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
  FOREIGN KEY (tenant_id, `inventory_id`) REFERENCES `emission_inventory` (tenant_id, id)
) ENGINE=InnoDB;

CREATE TABLE `sustainability_exception` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `period_id` BIGINT UNSIGNED NOT NULL,
  `issue_code` VARCHAR(64) NOT NULL,
  `detail` VARCHAR(1000) NOT NULL,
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
  FOREIGN KEY (tenant_id, `period_id`) REFERENCES `reporting_period` (tenant_id, id)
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
