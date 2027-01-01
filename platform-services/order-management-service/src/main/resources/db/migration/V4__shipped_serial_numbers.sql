-- Which serial-numbered units left for an order line, as warehouse-outbound reported them with OutboundPicked.
CREATE TABLE `order_line_serial` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `order_line_id` BIGINT UNSIGNED NOT NULL,
  `fulfillment_line_id` BIGINT UNSIGNED NOT NULL,
  `item_ref` VARCHAR(64) NOT NULL,
  `serial_number` VARCHAR(200) NOT NULL,
  `picked_at` DATETIME(6) NOT NULL,
  lifecycle_status ENUM('ACTIVE','INACTIVE','DRAFT','ARCHIVED') NOT NULL DEFAULT 'ACTIVE',
  row_version BIGINT UNSIGNED NOT NULL DEFAULT 0,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  created_by VARCHAR(255) NOT NULL,
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  updated_by VARCHAR(255) NOT NULL,
  PRIMARY KEY (tenant_id, id),
  UNIQUE KEY (id),
  KEY ix_tenant_lifecycle (tenant_id, lifecycle_status, id),
  KEY ix_serial (tenant_id, `serial_number`),
  FOREIGN KEY (tenant_id) REFERENCES tenant_registry(tenant_id),
  FOREIGN KEY (tenant_id, `order_line_id`) REFERENCES `order_line` (tenant_id, id),
  FOREIGN KEY (tenant_id, `fulfillment_line_id`) REFERENCES `fulfillment_line` (tenant_id, id),
  UNIQUE KEY (tenant_id, `fulfillment_line_id`, `serial_number`)
) ENGINE=InnoDB;

CREATE TRIGGER order_line_serial_no_update BEFORE UPDATE ON order_line_serial FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'order_line_serial is append-only: what left stays recorded';
CREATE TRIGGER order_line_serial_no_delete BEFORE DELETE ON order_line_serial FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'order_line_serial is append-only: what left stays recorded';
