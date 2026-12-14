-- Rollingstone SCM SaaS | 89 | scm_multi_echelon_db
-- Network inventory optimization, service targets and constrained stock placement.
-- MySQL 8.0.16+ / 8.4; run once on empty schema. UTC; external references are logical.
CREATE DATABASE IF NOT EXISTS `scm_multi_echelon_db` CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
USE `scm_multi_echelon_db`;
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

CREATE TABLE `optimization_scope` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `scope_code` VARCHAR(100) NOT NULL,
  `organization_ref` BIGINT UNSIGNED NOT NULL,
  `description` VARCHAR(1000) NOT NULL,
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
  UNIQUE KEY (tenant_id, `scope_code`)
) ENGINE=InnoDB;

CREATE TABLE `network_version` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `scope_id` BIGINT UNSIGNED NOT NULL,
  `version` INT UNSIGNED NOT NULL,
  `source_hash` BINARY(32) NOT NULL,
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
  FOREIGN KEY (tenant_id, `scope_id`) REFERENCES `optimization_scope` (tenant_id, id),
  UNIQUE KEY (tenant_id, `scope_id`, `version`)
) ENGINE=InnoDB;

CREATE TABLE `network_node` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `version_id` BIGINT UNSIGNED NOT NULL,
  `facility_ref` BIGINT UNSIGNED NOT NULL,
  `echelon` INT UNSIGNED NOT NULL,
  `node_type` VARCHAR(64) NOT NULL,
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
  FOREIGN KEY (tenant_id, `version_id`) REFERENCES `network_version` (tenant_id, id),
  UNIQUE KEY (tenant_id, `version_id`, `facility_ref`)
) ENGINE=InnoDB;

CREATE TABLE `network_arc` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `version_id` BIGINT UNSIGNED NOT NULL,
  `origin_id` BIGINT UNSIGNED NOT NULL,
  `destination_id` BIGINT UNSIGNED NOT NULL,
  `lead_time_days` DECIMAL(20,8) NOT NULL,
  `unit_cost` DECIMAL(20,6) NOT NULL,
  `currency` CHAR(3) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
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
  FOREIGN KEY (tenant_id, `version_id`) REFERENCES `network_version` (tenant_id, id),
  FOREIGN KEY (tenant_id, `origin_id`) REFERENCES `network_node` (tenant_id, id),
  FOREIGN KEY (tenant_id, `destination_id`) REFERENCES `network_node` (tenant_id, id),
  UNIQUE KEY (tenant_id, `version_id`, `origin_id`, `destination_id`),
  CHECK (`origin_id`<>`destination_id` AND `lead_time_days`>=0 AND `unit_cost`>=0)
) ENGINE=InnoDB;

CREATE TABLE `item_segment` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `scope_id` BIGINT UNSIGNED NOT NULL,
  `segment_code` VARCHAR(100) NOT NULL,
  `description` VARCHAR(1000) NOT NULL,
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
  FOREIGN KEY (tenant_id, `scope_id`) REFERENCES `optimization_scope` (tenant_id, id),
  UNIQUE KEY (tenant_id, `scope_id`, `segment_code`)
) ENGINE=InnoDB;

CREATE TABLE `segment_item` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `segment_id` BIGINT UNSIGNED NOT NULL,
  `item_ref` BIGINT UNSIGNED NOT NULL,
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
  FOREIGN KEY (tenant_id, `segment_id`) REFERENCES `item_segment` (tenant_id, id),
  UNIQUE KEY (tenant_id, `segment_id`, `item_ref`)
) ENGINE=InnoDB;

CREATE TABLE `service_target` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `node_id` BIGINT UNSIGNED NOT NULL,
  `segment_id` BIGINT UNSIGNED NOT NULL,
  `target_fill_rate` DECIMAL(20,8) NOT NULL,
  `valid_from` DATE NOT NULL,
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
  FOREIGN KEY (tenant_id, `node_id`) REFERENCES `network_node` (tenant_id, id),
  FOREIGN KEY (tenant_id, `segment_id`) REFERENCES `item_segment` (tenant_id, id),
  UNIQUE KEY (tenant_id, `node_id`, `segment_id`, `valid_from`),
  CHECK (`target_fill_rate`>=0 AND `target_fill_rate`<=1)
) ENGINE=InnoDB;

CREATE TABLE `optimization_scenario` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `version_id` BIGINT UNSIGNED NOT NULL,
  `scenario_code` VARCHAR(100) NOT NULL,
  `horizon_start` DATE NOT NULL,
  `horizon_end` DATE NOT NULL,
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
  FOREIGN KEY (tenant_id, `version_id`) REFERENCES `network_version` (tenant_id, id),
  UNIQUE KEY (tenant_id, `version_id`, `scenario_code`),
  CHECK (`horizon_end`>=`horizon_start`)
) ENGINE=InnoDB;

CREATE TABLE `scenario_input` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `scenario_id` BIGINT UNSIGNED NOT NULL,
  `source_type` VARCHAR(64) NOT NULL,
  `snapshot_ref` VARCHAR(512) NOT NULL,
  `content_hash` BINARY(32) NOT NULL,
  `captured_at` DATETIME(6) NOT NULL,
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
  FOREIGN KEY (tenant_id, `scenario_id`) REFERENCES `optimization_scenario` (tenant_id, id)
) ENGINE=InnoDB;

CREATE TABLE `node_demand` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `scenario_id` BIGINT UNSIGNED NOT NULL,
  `node_id` BIGINT UNSIGNED NOT NULL,
  `item_ref` BIGINT UNSIGNED NOT NULL,
  `bucket_date` DATE NOT NULL,
  `mean_qty` DECIMAL(20,6) NOT NULL,
  `stddev_qty` DECIMAL(20,6) NOT NULL,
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
  FOREIGN KEY (tenant_id, `scenario_id`) REFERENCES `optimization_scenario` (tenant_id, id),
  FOREIGN KEY (tenant_id, `node_id`) REFERENCES `network_node` (tenant_id, id),
  UNIQUE KEY (tenant_id, `scenario_id`, `node_id`, `item_ref`, `bucket_date`),
  CHECK (`mean_qty`>=0 AND `stddev_qty`>=0)
) ENGINE=InnoDB;

CREATE TABLE `node_stock` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `scenario_id` BIGINT UNSIGNED NOT NULL,
  `node_id` BIGINT UNSIGNED NOT NULL,
  `item_ref` BIGINT UNSIGNED NOT NULL,
  `on_hand` DECIMAL(20,6) NOT NULL,
  `inbound_qty` DECIMAL(20,6) NOT NULL,
  `reserved_qty` DECIMAL(20,6) NOT NULL,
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
  FOREIGN KEY (tenant_id, `scenario_id`) REFERENCES `optimization_scenario` (tenant_id, id),
  FOREIGN KEY (tenant_id, `node_id`) REFERENCES `network_node` (tenant_id, id),
  UNIQUE KEY (tenant_id, `scenario_id`, `node_id`, `item_ref`),
  CHECK (`on_hand`>=0 AND `inbound_qty`>=0 AND `reserved_qty`>=0)
) ENGINE=InnoDB;

CREATE TABLE `node_cost` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `scenario_id` BIGINT UNSIGNED NOT NULL,
  `node_id` BIGINT UNSIGNED NOT NULL,
  `item_ref` BIGINT UNSIGNED NOT NULL,
  `holding_cost` DECIMAL(20,6) NOT NULL,
  `shortage_cost` DECIMAL(20,6) NOT NULL,
  `currency` CHAR(3) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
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
  FOREIGN KEY (tenant_id, `scenario_id`) REFERENCES `optimization_scenario` (tenant_id, id),
  FOREIGN KEY (tenant_id, `node_id`) REFERENCES `network_node` (tenant_id, id),
  UNIQUE KEY (tenant_id, `scenario_id`, `node_id`, `item_ref`),
  CHECK (`holding_cost`>=0 AND `shortage_cost`>=0)
) ENGINE=InnoDB;

CREATE TABLE `arc_capacity` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `scenario_id` BIGINT UNSIGNED NOT NULL,
  `arc_id` BIGINT UNSIGNED NOT NULL,
  `bucket_date` DATE NOT NULL,
  `capacity_qty` DECIMAL(20,6) NOT NULL,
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
  FOREIGN KEY (tenant_id, `scenario_id`) REFERENCES `optimization_scenario` (tenant_id, id),
  FOREIGN KEY (tenant_id, `arc_id`) REFERENCES `network_arc` (tenant_id, id),
  UNIQUE KEY (tenant_id, `scenario_id`, `arc_id`, `bucket_date`),
  CHECK (`capacity_qty`>=0)
) ENGINE=InnoDB;

CREATE TABLE `optimization_run` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `scenario_id` BIGINT UNSIGNED NOT NULL,
  `run_uuid` BINARY(16) NOT NULL,
  `solver_version` VARCHAR(100) NOT NULL,
  `parameters` JSON NOT NULL,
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
  FOREIGN KEY (tenant_id, `scenario_id`) REFERENCES `optimization_scenario` (tenant_id, id),
  UNIQUE KEY (tenant_id, `run_uuid`)
) ENGINE=InnoDB;

CREATE TABLE `solver_constraint` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `run_id` BIGINT UNSIGNED NOT NULL,
  `constraint_code` VARCHAR(100) NOT NULL,
  `scope_ref` VARCHAR(100) NOT NULL,
  `bound_value` DECIMAL(20,8) NOT NULL,
  `hard_constraint` BOOLEAN NOT NULL,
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
  FOREIGN KEY (tenant_id, `run_id`) REFERENCES `optimization_run` (tenant_id, id)
) ENGINE=InnoDB;

CREATE TABLE `solver_result` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `run_id` BIGINT UNSIGNED NOT NULL,
  `solution_no` INT UNSIGNED NOT NULL,
  `objective_value` DECIMAL(20,8) NOT NULL,
  `feasible` BOOLEAN NOT NULL,
  `result_ref` VARCHAR(512) NOT NULL,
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
  FOREIGN KEY (tenant_id, `run_id`) REFERENCES `optimization_run` (tenant_id, id),
  UNIQUE KEY (tenant_id, `run_id`, `solution_no`)
) ENGINE=InnoDB;

CREATE TABLE `stock_policy` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `result_id` BIGINT UNSIGNED NOT NULL,
  `node_id` BIGINT UNSIGNED NOT NULL,
  `item_ref` BIGINT UNSIGNED NOT NULL,
  `safety_stock` DECIMAL(20,6) NOT NULL,
  `reorder_point` DECIMAL(20,6) NOT NULL,
  `target_stock` DECIMAL(20,6) NOT NULL,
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
  FOREIGN KEY (tenant_id, `result_id`) REFERENCES `solver_result` (tenant_id, id),
  FOREIGN KEY (tenant_id, `node_id`) REFERENCES `network_node` (tenant_id, id),
  UNIQUE KEY (tenant_id, `result_id`, `node_id`, `item_ref`),
  CHECK (`safety_stock`>=0 AND `reorder_point`>=`safety_stock` AND `target_stock`>=`reorder_point`)
) ENGINE=InnoDB;

CREATE TABLE `flow_recommendation` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `result_id` BIGINT UNSIGNED NOT NULL,
  `arc_id` BIGINT UNSIGNED NOT NULL,
  `item_ref` BIGINT UNSIGNED NOT NULL,
  `bucket_date` DATE NOT NULL,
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
  FOREIGN KEY (tenant_id) REFERENCES tenant_registry(tenant_id),
  FOREIGN KEY (tenant_id, `result_id`) REFERENCES `solver_result` (tenant_id, id),
  FOREIGN KEY (tenant_id, `arc_id`) REFERENCES `network_arc` (tenant_id, id),
  UNIQUE KEY (tenant_id, `result_id`, `arc_id`, `item_ref`, `bucket_date`),
  CHECK (`quantity`>=0)
) ENGINE=InnoDB;

CREATE TABLE `service_projection` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `result_id` BIGINT UNSIGNED NOT NULL,
  `node_id` BIGINT UNSIGNED NOT NULL,
  `item_ref` BIGINT UNSIGNED NOT NULL,
  `projected_fill_rate` DECIMAL(20,8) NOT NULL,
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
  FOREIGN KEY (tenant_id, `result_id`) REFERENCES `solver_result` (tenant_id, id),
  FOREIGN KEY (tenant_id, `node_id`) REFERENCES `network_node` (tenant_id, id),
  UNIQUE KEY (tenant_id, `result_id`, `node_id`, `item_ref`),
  CHECK (`projected_fill_rate`>=0 AND `projected_fill_rate`<=1)
) ENGINE=InnoDB;

CREATE TABLE `constraint_violation` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `result_id` BIGINT UNSIGNED NOT NULL,
  `constraint_id` BIGINT UNSIGNED NOT NULL,
  `violation_amount` DECIMAL(20,8) NOT NULL,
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
  FOREIGN KEY (tenant_id, `result_id`) REFERENCES `solver_result` (tenant_id, id),
  FOREIGN KEY (tenant_id, `constraint_id`) REFERENCES `solver_constraint` (tenant_id, id),
  CHECK (`violation_amount`>0)
) ENGINE=InnoDB;

CREATE TABLE `solution_approval` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `result_id` BIGINT UNSIGNED NOT NULL,
  `approver` VARCHAR(255) NOT NULL,
  `decision` VARCHAR(64) NOT NULL,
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
  FOREIGN KEY (tenant_id) REFERENCES tenant_registry(tenant_id),
  FOREIGN KEY (tenant_id, `result_id`) REFERENCES `solver_result` (tenant_id, id)
) ENGINE=InnoDB;

CREATE TABLE `policy_publication` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `scope_id` BIGINT UNSIGNED NOT NULL,
  `result_id` BIGINT UNSIGNED NOT NULL,
  `publication_uuid` BINARY(16) NOT NULL,
  `effective_from` DATETIME(6) NOT NULL,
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
  FOREIGN KEY (tenant_id, `scope_id`) REFERENCES `optimization_scope` (tenant_id, id),
  FOREIGN KEY (tenant_id, `result_id`) REFERENCES `solver_result` (tenant_id, id),
  UNIQUE KEY (tenant_id, `publication_uuid`)
) ENGINE=InnoDB;

CREATE TABLE `policy_dispatch` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `publication_id` BIGINT UNSIGNED NOT NULL,
  `command_uuid` BINARY(16) NOT NULL,
  `target_service` VARCHAR(64) NOT NULL,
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
  FOREIGN KEY (tenant_id, `publication_id`) REFERENCES `policy_publication` (tenant_id, id),
  UNIQUE KEY (tenant_id, `command_uuid`)
) ENGINE=InnoDB;

CREATE TABLE `optimization_metric` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `run_id` BIGINT UNSIGNED NOT NULL,
  `metric_code` VARCHAR(64) NOT NULL,
  `metric_value` DECIMAL(20,8) NOT NULL,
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
  FOREIGN KEY (tenant_id, `run_id`) REFERENCES `optimization_run` (tenant_id, id),
  UNIQUE KEY (tenant_id, `run_id`, `metric_code`)
) ENGINE=InnoDB;

CREATE TABLE `optimization_exception` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `run_id` BIGINT UNSIGNED NOT NULL,
  `issue_code` VARCHAR(64) NOT NULL,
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
  FOREIGN KEY (tenant_id, `run_id`) REFERENCES `optimization_run` (tenant_id, id)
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
