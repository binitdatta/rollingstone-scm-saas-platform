#!/usr/bin/env python3
"""Writes the Flyway files of shipping-service: the baseline of scm_shipping_db (db/migration) from
database/scm_shipping_db.sql, the platform pseudo-tenant, append-only triggers, and the local dev seed. Python standard
library only.

    python3 tools/codegen/gen-shipping-migrations.py
"""
import os, re

ROOT = os.path.abspath(os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', '..')) + '/'
R = ROOT + 'platform-services/shipping-service/src/main/resources/'
for d in ('db/migration', 'db/seed-dev'):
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


open(R + 'db/migration/V1__baseline_shipping_schema.sql', 'w').write(
    baseline('scm_shipping_db', 'shipments, packages, carrier bookings and labels, manifests, ship confirmation'))
open(R + 'db/migration/V2__platform_tenant.sql', 'w').write(f"""-- The platform pseudo-tenant. Shipping has no template data: carriers and their services belong to
-- carrier-master-service, and shipments always live in a tenant.
INSERT INTO tenant_registry (tenant_id, tenant_code, status, source_version) VALUES ('{PLATFORM}', 'PLATFORM', 'ACTIVE', 0);
""")
open(R + 'db/migration/V3__append_only_history.sql', 'w').write(
    "-- What happened to a shipment is never rewritten, not even by the service's own database account.\n"
    + trig('shipment_status_history')
    + trig('ship_confirmation', ': a shipment is confirmed once (reversals are later, as rows of their own)'))

open(R + 'db/seed-dev/R__dev_tenants.sql', 'w').write(f"""-- Local profile only (db/seed-dev). Re-runnable: rows are inserted only when missing.
--
-- Both demo tenants are registered, so shipping works before the platform's tenant events arrive. There are no demo
-- shipments or manifests: shipments arrive from warehouse-outbound-service when an outbound order is staged.
INSERT IGNORE INTO tenant_registry (tenant_id, tenant_code, status, source_version) VALUES
  ('{ACME}', 'ACME', 'ACTIVE', 0),
  ('{GLOBEX}', 'GLOBEX', 'ACTIVE', 0);
""")
print('ok')
