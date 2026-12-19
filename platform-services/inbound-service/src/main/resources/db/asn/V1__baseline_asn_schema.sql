-- Rollingstone SCM SaaS | scm_asn_db
-- Baseline migration (advance shipping notices) for MySQL 8.0.16+ / 8.4. No destructive statements.
-- Identical to database/scm_asn_db.sql without its CREATE DATABASE / USE / SET lines (Flyway connects to the schema).

-- Rollingstone SCM SaaS | 15 | scm_asn_db
-- Authoritative ASN, shipment contents and packaging hierarchy; receipts are projections only.
-- References to other services hold their codes (supplier, site, facility, carrier, item); po_ref is the
-- purchase order id, po_line_ref / po_schedule_ref its line and schedule numbers (inbound-service, 2026-12-19).
-- MySQL 8.0.16+ / 8.4; run once on empty schema. UTC; external references are logical.

-- Local projection of authorized platform tenants; populated by provisioning/events.
CREATE TABLE tenant_registry (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  tenant_code VARCHAR(100) NOT NULL,
  status ENUM('ACTIVE','SUSPENDED','OFFBOARDED') NOT NULL,
  source_version BIGINT UNSIGNED NOT NULL,
  synchronized_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  PRIMARY KEY (tenant_id), UNIQUE KEY (tenant_code)
) ENGINE=InnoDB;

CREATE TABLE `asn_header` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `asn_number` VARCHAR(64) NOT NULL,
  `supplier_ref` VARCHAR(64) NOT NULL,
  `supplier_site_ref` VARCHAR(64) NOT NULL,
  `destination_facility_ref` VARCHAR(64) NOT NULL,
  `carrier_ref` VARCHAR(64) NULL,
  `shipment_reference` VARCHAR(64) NOT NULL,
  `status` VARCHAR(64) NOT NULL,
  `revision` INT UNSIGNED NOT NULL,
  `shipped_at` DATETIME(6) NULL,
  `expected_arrival` DATETIME(6) NULL,
  `transport_mode` VARCHAR(64) NOT NULL,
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
  UNIQUE KEY (tenant_id, `supplier_ref`, `asn_number`),
  KEY (tenant_id, `destination_facility_ref`, `status`, `expected_arrival`)
) ENGINE=InnoDB;

CREATE TABLE `asn_revision` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `asn_id` BIGINT UNSIGNED NOT NULL,
  `revision` INT UNSIGNED NOT NULL,
  `snapshot` JSON NOT NULL,
  `submitted_at` DATETIME(6) NOT NULL,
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
  FOREIGN KEY (tenant_id, `asn_id`) REFERENCES `asn_header` (tenant_id, id),
  UNIQUE KEY (tenant_id, `asn_id`, `revision`)
) ENGINE=InnoDB;

CREATE TABLE `asn_order` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `asn_id` BIGINT UNSIGNED NOT NULL,
  `po_ref` BIGINT UNSIGNED NOT NULL,
  `po_number` VARCHAR(64) NOT NULL,
  `po_revision` INT UNSIGNED NOT NULL,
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
  FOREIGN KEY (tenant_id, `asn_id`) REFERENCES `asn_header` (tenant_id, id),
  UNIQUE KEY (tenant_id, `asn_id`, `po_ref`),
  UNIQUE KEY (tenant_id, `asn_id`, `id`)
) ENGINE=InnoDB;

CREATE TABLE `asn_line` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `asn_id` BIGINT UNSIGNED NOT NULL,
  `asn_order_id` BIGINT UNSIGNED NULL,
  `line_number` INT UNSIGNED NOT NULL,
  `po_line_ref` BIGINT UNSIGNED NULL,
  `po_schedule_ref` BIGINT UNSIGNED NULL,
  `item_ref` VARCHAR(64) NOT NULL,
  `shipped_qty` DECIMAL(20,6) NOT NULL,
  `uom_code` VARCHAR(64) NOT NULL,
  `lot_code` VARCHAR(64) NULL,
  `expiry_date` DATE NULL,
  `origin_country` CHAR(2) NULL,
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
  FOREIGN KEY (tenant_id, `asn_id`) REFERENCES `asn_header` (tenant_id, id),
  FOREIGN KEY (tenant_id, `asn_order_id`) REFERENCES `asn_order` (tenant_id, id),
  UNIQUE KEY (tenant_id, `asn_id`, `line_number`),
  UNIQUE KEY (tenant_id, `asn_id`, `id`),
  FOREIGN KEY (tenant_id, asn_id,asn_order_id) REFERENCES `asn_order` (tenant_id, asn_id,id),
  CHECK (shipped_qty > 0)
) ENGINE=InnoDB;

CREATE TABLE `asn_handling_unit` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `asn_id` BIGINT UNSIGNED NOT NULL,
  `parent_id` BIGINT UNSIGNED NULL,
  `package_code` VARCHAR(64) NOT NULL,
  `sscc` VARCHAR(18) NULL,
  `package_type` VARCHAR(64) NOT NULL,
  `gross_weight` DECIMAL(20,6) NULL,
  `weight_uom` VARCHAR(64) NULL,
  `volume` DECIMAL(20,6) NULL,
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
  FOREIGN KEY (tenant_id, `asn_id`) REFERENCES `asn_header` (tenant_id, id),
  UNIQUE KEY (tenant_id, `asn_id`, `package_code`),
  UNIQUE KEY (tenant_id, `asn_id`, `id`),
  UNIQUE KEY (tenant_id, `sscc`),
  CHECK (gross_weight IS NULL OR gross_weight >= 0)
) ENGINE=InnoDB;

CREATE TABLE `asn_hu_content` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `asn_id` BIGINT UNSIGNED NOT NULL,
  `hu_id` BIGINT UNSIGNED NOT NULL,
  `asn_line_id` BIGINT UNSIGNED NOT NULL,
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
  FOREIGN KEY (tenant_id, `asn_id`) REFERENCES `asn_header` (tenant_id, id),
  FOREIGN KEY (tenant_id, `hu_id`) REFERENCES `asn_handling_unit` (tenant_id, id),
  FOREIGN KEY (tenant_id, `asn_line_id`) REFERENCES `asn_line` (tenant_id, id),
  UNIQUE KEY (tenant_id, `hu_id`, `asn_line_id`),
  FOREIGN KEY (tenant_id, asn_id,hu_id) REFERENCES `asn_handling_unit` (tenant_id, asn_id,id),
  FOREIGN KEY (tenant_id, asn_id,asn_line_id) REFERENCES `asn_line` (tenant_id, asn_id,id),
  CHECK (quantity > 0)
) ENGINE=InnoDB;

CREATE TABLE `asn_serial` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `asn_id` BIGINT UNSIGNED NOT NULL,
  `asn_line_id` BIGINT UNSIGNED NOT NULL,
  `serial_number` VARCHAR(200) NOT NULL,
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
  FOREIGN KEY (tenant_id, `asn_id`) REFERENCES `asn_header` (tenant_id, id),
  FOREIGN KEY (tenant_id, `asn_line_id`) REFERENCES `asn_line` (tenant_id, id),
  UNIQUE KEY (tenant_id, `asn_line_id`, `serial_number`),
  FOREIGN KEY (tenant_id, asn_id,asn_line_id) REFERENCES `asn_line` (tenant_id, asn_id,id)
) ENGINE=InnoDB;

CREATE TABLE `asn_transport` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `asn_id` BIGINT UNSIGNED NOT NULL,
  `trailer_number` VARCHAR(64) NULL,
  `container_number` VARCHAR(64) NULL,
  `seal_number` VARCHAR(64) NULL,
  `bill_of_lading` VARCHAR(64) NULL,
  `tracking_number` VARCHAR(200) NULL,
  `scac` VARCHAR(64) NULL,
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
  FOREIGN KEY (tenant_id, `asn_id`) REFERENCES `asn_header` (tenant_id, id),
  KEY (tenant_id, `asn_id`)
) ENGINE=InnoDB;

CREATE TABLE `asn_address` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `asn_id` BIGINT UNSIGNED NOT NULL,
  `address_role` VARCHAR(64) NOT NULL,
  `party_name` VARCHAR(200) NOT NULL,
  `line1` VARCHAR(200) NOT NULL,
  `line2` VARCHAR(200) NULL,
  `city` VARCHAR(200) NOT NULL,
  `postal_code` VARCHAR(64) NULL,
  `country_code` CHAR(2) NOT NULL,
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
  FOREIGN KEY (tenant_id, `asn_id`) REFERENCES `asn_header` (tenant_id, id),
  UNIQUE KEY (tenant_id, `asn_id`, `address_role`)
) ENGINE=InnoDB;

CREATE TABLE `asn_document` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `asn_id` BIGINT UNSIGNED NOT NULL,
  `document_type` VARCHAR(64) NOT NULL,
  `object_key` VARCHAR(200) NOT NULL,
  `checksum` BINARY(32) NOT NULL,
  `scan_status` VARCHAR(64) NOT NULL,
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
  FOREIGN KEY (tenant_id, `asn_id`) REFERENCES `asn_header` (tenant_id, id)
) ENGINE=InnoDB;

CREATE TABLE `asn_validation_run` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `asn_id` BIGINT UNSIGNED NOT NULL,
  `revision` INT UNSIGNED NOT NULL,
  `status` VARCHAR(64) NOT NULL,
  `started_at` DATETIME(6) NOT NULL,
  `completed_at` DATETIME(6) NULL,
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
  FOREIGN KEY (tenant_id, `asn_id`) REFERENCES `asn_header` (tenant_id, id),
  CHECK (completed_at IS NULL OR completed_at >= started_at)
) ENGINE=InnoDB;

CREATE TABLE `asn_validation_issue` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `run_id` BIGINT UNSIGNED NOT NULL,
  `issue_code` VARCHAR(64) NOT NULL,
  `severity` VARCHAR(64) NOT NULL,
  `field_path` VARCHAR(200) NOT NULL,
  `message_text` VARCHAR(1000) NOT NULL,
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
  FOREIGN KEY (tenant_id, `run_id`) REFERENCES `asn_validation_run` (tenant_id, id)
) ENGINE=InnoDB;

CREATE TABLE `asn_status_history` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `asn_id` BIGINT UNSIGNED NOT NULL,
  `from_status` VARCHAR(64) NULL,
  `to_status` VARCHAR(64) NOT NULL,
  `reason_code` VARCHAR(64) NULL,
  `changed_at` DATETIME(6) NOT NULL,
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
  FOREIGN KEY (tenant_id, `asn_id`) REFERENCES `asn_header` (tenant_id, id)
) ENGINE=InnoDB;

CREATE TABLE `asn_receipt_projection` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `asn_id` BIGINT UNSIGNED NOT NULL,
  `asn_line_id` BIGINT UNSIGNED NOT NULL,
  `receipt_event_id` BINARY(16) NOT NULL,
  `receipt_ref` BIGINT UNSIGNED NOT NULL,
  `quantity_delta` DECIMAL(20,6) NOT NULL,
  `event_time` DATETIME(6) NOT NULL,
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
  FOREIGN KEY (tenant_id, `asn_id`) REFERENCES `asn_header` (tenant_id, id),
  FOREIGN KEY (tenant_id, `asn_line_id`) REFERENCES `asn_line` (tenant_id, id),
  UNIQUE KEY (tenant_id, `receipt_event_id`),
  FOREIGN KEY (tenant_id, asn_id,asn_line_id) REFERENCES `asn_line` (tenant_id, asn_id,id),
  CHECK (quantity_delta <> 0)
) ENGINE=InnoDB;

CREATE TABLE `asn_exception` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `asn_id` BIGINT UNSIGNED NOT NULL,
  `asn_line_id` BIGINT UNSIGNED NULL,
  `exception_code` VARCHAR(64) NOT NULL,
  `status` VARCHAR(64) NOT NULL,
  `details` VARCHAR(1000) NULL,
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
  FOREIGN KEY (tenant_id) REFERENCES tenant_registry(tenant_id),
  FOREIGN KEY (tenant_id, `asn_id`) REFERENCES `asn_header` (tenant_id, id),
  FOREIGN KEY (tenant_id, `asn_line_id`) REFERENCES `asn_line` (tenant_id, id),
  FOREIGN KEY (tenant_id, asn_id,asn_line_id) REFERENCES `asn_line` (tenant_id, asn_id,id)
) ENGINE=InnoDB;

CREATE TABLE `asn_appointment_projection` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `asn_id` BIGINT UNSIGNED NOT NULL,
  `appointment_ref` BIGINT UNSIGNED NOT NULL,
  `status` VARCHAR(64) NOT NULL,
  `start_at` DATETIME(6) NOT NULL,
  `end_at` DATETIME(6) NOT NULL,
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
  FOREIGN KEY (tenant_id) REFERENCES tenant_registry(tenant_id),
  FOREIGN KEY (tenant_id, `asn_id`) REFERENCES `asn_header` (tenant_id, id),
  UNIQUE KEY (tenant_id, `appointment_ref`),
  CHECK (end_at > start_at)
) ENGINE=InnoDB;

CREATE TABLE `asn_label` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `hu_id` BIGINT UNSIGNED NOT NULL,
  `label_type` VARCHAR(64) NOT NULL,
  `template_ref` BIGINT UNSIGNED NULL,
  `object_key` VARCHAR(200) NOT NULL,
  `printed_at` DATETIME(6) NULL,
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
  FOREIGN KEY (tenant_id, `hu_id`) REFERENCES `asn_handling_unit` (tenant_id, id)
) ENGINE=InnoDB;

CREATE TABLE `asn_event_log` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `asn_id` BIGINT UNSIGNED NOT NULL,
  `event_code` VARCHAR(64) NOT NULL,
  `source_event_id` BINARY(16) NOT NULL,
  `event_time` DATETIME(6) NOT NULL,
  `payload` JSON NOT NULL,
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
  FOREIGN KEY (tenant_id, `asn_id`) REFERENCES `asn_header` (tenant_id, id),
  UNIQUE KEY (tenant_id, `source_event_id`)
) ENGINE=InnoDB;

CREATE TABLE `asn_cancellation` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `asn_id` BIGINT UNSIGNED NOT NULL,
  `revision` INT UNSIGNED NOT NULL,
  `reason_code` VARCHAR(64) NOT NULL,
  `requested_at` DATETIME(6) NOT NULL,
  `decision` VARCHAR(64) NOT NULL,
  `decided_at` DATETIME(6) NULL,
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
  FOREIGN KEY (tenant_id, `asn_id`) REFERENCES `asn_header` (tenant_id, id)
) ENGINE=InnoDB;

CREATE TABLE `asn_delivery_leg` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `asn_id` BIGINT UNSIGNED NOT NULL,
  `sequence_no` INT UNSIGNED NOT NULL,
  `origin_ref` BIGINT UNSIGNED NULL,
  `destination_ref` BIGINT UNSIGNED NULL,
  `carrier_ref` BIGINT UNSIGNED NULL,
  `planned_departure` DATETIME(6) NULL,
  `planned_arrival` DATETIME(6) NULL,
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
  FOREIGN KEY (tenant_id, `asn_id`) REFERENCES `asn_header` (tenant_id, id),
  UNIQUE KEY (tenant_id, `asn_id`, `sequence_no`),
  CHECK (planned_arrival IS NULL OR planned_departure IS NULL OR planned_arrival >= planned_departure)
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

ALTER TABLE `asn_handling_unit` ADD FOREIGN KEY (tenant_id, asn_id,parent_id) REFERENCES `asn_handling_unit` (tenant_id, asn_id,id);
