#!/usr/bin/env python3
"""Writes the Flyway files of order-management-service from database/scm_order_management_db.sql (V1), the platform
template's sales channels (V2), append-only triggers (V3) and the local dev seed. Python standard library only.

    python3 tools/codegen/gen-order-management-migrations.py
"""
import os, re

ROOT = os.path.abspath(os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', '..')) + '/'
R = ROOT + 'platform-services/order-management-service/src/main/resources/'
os.makedirs(R + 'db/migration', exist_ok=True)
os.makedirs(R + 'db/seed-dev', exist_ok=True)

PLATFORM = '00000000-0000-0000-0000-000000000000'
ACME = '7c9e6679-7425-40de-944b-e07fc1f90ae7'
GLOBEX = '3f2b8e1a-5d4c-4b9a-8e7f-1a2b3c4d5e6f'

s = open(ROOT + 'database/scm_order_management_db.sql').read()
s = re.sub(r'^CREATE DATABASE[^\n]*\n|^USE [^\n]*\n|^SET SESSION time_zone[^\n]*\n', '', s, flags=re.M)
open(R + 'db/migration/V1__baseline_order_management_schema.sql', 'w').write(
    '-- Rollingstone SCM SaaS | scm_order_management_db\n'
    '-- Baseline migration (customer orders, reservations, fulfillment) for MySQL 8.0.16+ / 8.4. No destructive statements.\n'
    '-- Identical to database/scm_order_management_db.sql without its CREATE DATABASE / USE / SET lines (Flyway connects to the schema).\n\n' + s)

W = "'system:order-template (V2)'"
CHANNELS = [('WEB', 'Web shop', 'WEB'), ('CALL_CENTER', 'Customer service by phone', 'CALL_CENTER'),
            ('B2B', 'Business customers (portal and account managers)', 'B2B'), ('STORE', 'Orders taken in a store', 'STORE')]
rows = ",\n".join(f"  ('{PLATFORM}', '{c}', '{n}', '{t}', NULL, 'OPEN', 'ACTIVE', {W}, {W})" for c, n, t in CHANNELS)
open(R + 'db/migration/V2__platform_template.sql', 'w').write(f"""-- Platform template: the sales channels every tenant starts with (pseudo-tenant PLATFORM, ACTIVE).
-- Copied into each tenant by TemplateProvisioner when it becomes ACTIVE; tenants may add or change their own afterwards.
-- No default ship-from facility here: facility codes belong to a tenant.
INSERT INTO tenant_registry (tenant_id, tenant_code, status, source_version) VALUES ('{PLATFORM}', 'PLATFORM', 'ACTIVE', 0);
INSERT INTO `sales_channel` (tenant_id, channel_code, channel_name, channel_type, default_facility_ref, status, lifecycle_status, created_by, updated_by) VALUES
{rows};
""")


def trig(t, why=''):
    return (f"CREATE TRIGGER {t}_no_update BEFORE UPDATE ON {t} FOR EACH ROW\n  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '{t} is append-only{why}';\n"
            f"CREATE TRIGGER {t}_no_delete BEFORE DELETE ON {t} FOR EACH ROW\n  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '{t} is append-only{why}';\n")


open(R + 'db/migration/V3__append_only_history.sql', 'w').write(
    "-- What happened to an order is never rewritten, not even by the service's own database account.\n"
    + trig('order_status_history') + trig('order_revision', ': a change of a placed order adds a revision')
    + trig('reservation_event', ': inventory confirmations are added, never changed') + trig('fulfillment_event'))

open(R + 'db/migration/V4__shipped_serial_numbers.sql', 'w').write("""-- Which serial-numbered units left for an order line, as warehouse-outbound reported them with OutboundPicked.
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

""" + trig('order_line_serial', ': what left stays recorded'))

S = "'system:dev-seed'"
open(R + 'db/seed-dev/R__dev_tenants.sql', 'w').write(f"""-- Local profile only (db/seed-dev). Re-runnable: rows are inserted only when missing. Seeded rows have no outbox
-- events: they stand for data that existed before this service.
--
-- Both demo tenants get the platform's sales channels. ACME's WEB and CALL_CENTER channels ship from DC-CHI by default
-- (the Chicago DC in enterprise-service, where inventory-service holds ACME-US stock); GLOBEX's have no default.
-- There are no demo orders: the intern guide takes one through the call-center screen.
INSERT IGNORE INTO tenant_registry (tenant_id, tenant_code, status, source_version) VALUES
  ('{ACME}', 'ACME', 'ACTIVE', 0),
  ('{GLOBEX}', 'GLOBEX', 'ACTIVE', 0);

INSERT INTO `sales_channel` (tenant_id, channel_code, channel_name, channel_type, default_facility_ref, status, lifecycle_status, created_by, updated_by)
  SELECT t.tenant_id, p.channel_code, p.channel_name, p.channel_type,
         CASE WHEN t.tenant_id = '{ACME}' AND p.channel_code IN ('WEB', 'CALL_CENTER') THEN 'DC-CHI' END,
         'OPEN', 'ACTIVE', {S}, {S}
  FROM `sales_channel` p
  JOIN tenant_registry t ON t.tenant_id IN ('{ACME}', '{GLOBEX}')
  WHERE p.tenant_id = '{PLATFORM}' AND p.lifecycle_status = 'ACTIVE'
    AND NOT EXISTS (SELECT 1 FROM `sales_channel` x WHERE x.tenant_id = t.tenant_id AND x.channel_code = p.channel_code);
""")
print('ok')

open(R + 'db/migration/V5__delivery.sql', 'w').write("""-- What the receiver signed for, as shipping-service reported it with ShipmentDelivered (truck loads; parcels have no delivery report yet).
ALTER TABLE `fulfillment_order`
  ADD COLUMN `delivered_on` DATE NULL AFTER `promise_at`,
  ADD COLUMN `received_by` VARCHAR(200) NULL AFTER `delivered_on`,
  ADD COLUMN `delivery_note` VARCHAR(500) NULL AFTER `received_by`;
""")
