#!/usr/bin/env python3
"""Writes the Flyway files of warehouse-outbound-service: the baselines of scm_warehouse_outbound_order_db
(db/migration) and scm_picking_db (db/picking) from database/*.sql, the platform template's pick strategy, append-only
triggers, and the local dev seed. Python standard library only.

    python3 tools/codegen/gen-warehouse-outbound-migrations.py
"""
import os, re

ROOT = os.path.abspath(os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', '..')) + '/'
R = ROOT + 'platform-services/warehouse-outbound-service/src/main/resources/'
for d in ('db/migration', 'db/picking', 'db/seed-dev'):
    os.makedirs(R + d, exist_ok=True)

PLATFORM = '00000000-0000-0000-0000-000000000000'
ACME = '7c9e6679-7425-40de-944b-e07fc1f90ae7'
GLOBEX = '3f2b8e1a-5d4c-4b9a-8e7f-1a2b3c4d5e6f'


def baseline(db, title):
    s = open(ROOT + 'database/%s.sql' % db).read()
    s = re.sub(r'^CREATE DATABASE[^\n]*\n|^USE [^\n]*\n|^SET SESSION time_zone[^\n]*\n', '', s, flags=re.M)
    head = ('-- Rollingstone SCM SaaS | %s\n-- Baseline migration (%s) for MySQL 8.0.16+ / 8.4. No destructive statements.\n'
            '-- Identical to database/%s.sql without its CREATE DATABASE / USE / SET lines (Flyway connects to the schema).\n\n') % (db, title, db)
    return head + s


def trig(t, why=''):
    return (f"CREATE TRIGGER {t}_no_update BEFORE UPDATE ON {t} FOR EACH ROW\n  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '{t} is append-only{why}';\n"
            f"CREATE TRIGGER {t}_no_delete BEFORE DELETE ON {t} FOR EACH ROW\n  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '{t} is append-only{why}';\n")


# ---------------------------------------------------------------------------------------------- outbound orders
open(R + 'db/migration/V1__baseline_warehouse_outbound_order_schema.sql', 'w').write(
    baseline('scm_warehouse_outbound_order_db', 'outbound orders, release to picking, shipment reconciliation'))
open(R + 'db/migration/V2__platform_template.sql', 'w').write(f"""-- The platform pseudo-tenant. The template itself (pick strategies) lives in scm_picking_db (db/picking/V2).
INSERT INTO tenant_registry (tenant_id, tenant_code, status, source_version) VALUES ('{PLATFORM}', 'PLATFORM', 'ACTIVE', 0);
""")
open(R + 'db/migration/V3__append_only_history.sql', 'w').write(
    "-- What happened to an outbound order is never rewritten, not even by the service's own database account.\n"
    + trig('outbound_status_history') + trig('outbound_line_status_history')
    + trig('shipment_line_projection', ': a shipment adds rows, it never changes one'))

# ---------------------------------------------------------------------------------------------- picking
open(R + 'db/picking/V1__baseline_picking_schema.sql', 'w').write(baseline('scm_picking_db', 'pick runs, pick work, confirmations, hand-off'))
W = "'system:outbound-template (V2)'"
open(R + 'db/picking/V2__platform_template.sql', 'w').write(f"""-- Platform template: the pick strategy every tenant starts with (pseudo-tenant PLATFORM, ACTIVE).
-- Copied into each tenant by TemplateProvisioner when it becomes ACTIVE; tenants may add or change their own afterwards.
-- DISCRETE: one outbound order per pick run, one pick work per source location, walked in location order; the picker
-- fills totes. No facility and no staging location: those belong to a tenant (a tenant adds a strategy per facility).
INSERT INTO tenant_registry (tenant_id, tenant_code, status, source_version) VALUES ('{PLATFORM}', 'PLATFORM', 'ACTIVE', 0);
INSERT INTO `pick_strategy` (tenant_id, facility_ref, code, name, method, container_type, staging_location_ref, rules, version,
                             lifecycle_status, created_by, updated_by) VALUES
  ('{PLATFORM}', NULL, 'DISCRETE', 'One order at a time, location by location', 'DISCRETE', 'TOTE', NULL, NULL, 1, 'ACTIVE', {W}, {W});
""")
open(R + 'db/picking/V3__append_only_history.sql', 'w').write(
    "-- What happened to pick work is never rewritten, not even by the service's own database account.\n"
    + trig('pick_status_history') + trig('pick_handoff_line', ': a hand-off adds rows, it never changes one'))

open(R + 'db/picking/V4__serial_numbers.sql', 'w').write("""-- Serial numbers at picking. serial_required: inventory said at release that the reserved balance is kept by serial number.
ALTER TABLE `pick_line` ADD COLUMN `serial_required` TINYINT(1) NOT NULL DEFAULT 0 AFTER `lpn`;

-- pick_serial was not used until now. PICKED: in a tote, not booked out of inventory yet; ISSUED: booked out.
-- open_serial_key is filled while PICKED only: one unit cannot be in two picks, and may be picked again after it came back.
ALTER TABLE `pick_serial`
  MODIFY COLUMN `item_ref` VARCHAR(64) NOT NULL,
  ADD COLUMN `owner_ref` VARCHAR(64) NOT NULL AFTER `item_ref`,
  ADD COLUMN `status` VARCHAR(64) NOT NULL AFTER `serial_number`,
  ADD COLUMN `open_serial_key` VARCHAR(400) GENERATED ALWAYS AS
    (CASE WHEN `status` = 'PICKED' THEN CONCAT(`owner_ref`, '|', `item_ref`, '|', `serial_number`) ELSE NULL END) STORED AFTER `status`,
  ADD UNIQUE KEY `uq_pick_serial_open` (tenant_id, `open_serial_key`);
""")

# ---------------------------------------------------------------------------------------------- dev seed
S = "'system:dev-seed'"
open(R + 'db/seed-dev/R__dev_tenants.sql', 'w').write(f"""-- Local profile only (db/seed-dev). Re-runnable: rows are inserted only when missing. Seeded rows have no outbox
-- events: they stand for data that existed before this service.
--
-- Both demo tenants are registered in both databases (scm_picking_db is migrated first) and get the platform's pick
-- strategy. ACME also gets DC-CHI-DISCRETE for the Chicago DC: picked totes go to the outbound staging lane
-- WH-CHI-STG-OUT-STG-01 (warehouse-config-service). There are no demo outbound orders: they arrive from
-- order-management-service when an order is released.
INSERT IGNORE INTO tenant_registry (tenant_id, tenant_code, status, source_version) VALUES
  ('{ACME}', 'ACME', 'ACTIVE', 0),
  ('{GLOBEX}', 'GLOBEX', 'ACTIVE', 0);

INSERT IGNORE INTO scm_picking_db.tenant_registry (tenant_id, tenant_code, status, source_version) VALUES
  ('{ACME}', 'ACME', 'ACTIVE', 0),
  ('{GLOBEX}', 'GLOBEX', 'ACTIVE', 0);

INSERT INTO scm_picking_db.`pick_strategy` (tenant_id, facility_ref, code, name, method, container_type, staging_location_ref, rules, version,
                                            lifecycle_status, created_by, updated_by)
  SELECT t.tenant_id, NULL, p.code, p.name, p.method, p.container_type, NULL, NULL, 1, 'ACTIVE', {S}, {S}
  FROM scm_picking_db.`pick_strategy` p
  JOIN scm_picking_db.tenant_registry t ON t.tenant_id IN ('{ACME}', '{GLOBEX}')
  WHERE p.tenant_id = '{PLATFORM}' AND p.lifecycle_status = 'ACTIVE'
    AND NOT EXISTS (SELECT 1 FROM scm_picking_db.`pick_strategy` x WHERE x.tenant_id = t.tenant_id AND x.code = p.code);

INSERT INTO scm_picking_db.`pick_strategy` (tenant_id, facility_ref, code, name, method, container_type, staging_location_ref, rules, version,
                                            lifecycle_status, created_by, updated_by)
  SELECT '{ACME}', 'DC-CHI', 'DC-CHI-DISCRETE', 'Chicago DC: one order at a time, totes to outbound staging', 'DISCRETE', 'TOTE',
         'WH-CHI-STG-OUT-STG-01', NULL, 1, 'ACTIVE', {S}, {S}
  FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM scm_picking_db.`pick_strategy` x WHERE x.tenant_id = '{ACME}' AND x.code = 'DC-CHI-DISCRETE');
""")
print('ok')
