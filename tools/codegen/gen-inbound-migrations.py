"""Writes the Flyway baselines of inbound-service from database/scm_inbound_db.sql and scm_asn_db.sql."""
import os, re
ROOT = os.path.abspath(os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', '..')) + '/'
R = ROOT + 'platform-services/inbound-service/src/main/resources/'
import os
os.makedirs(R + 'db/asn', exist_ok=True)

def baseline(db, title):
    s = open(ROOT + 'database/%s.sql' % db).read()
    s = re.sub(r'^CREATE DATABASE[^\n]*\n|^USE [^\n]*\n|^SET SESSION time_zone[^\n]*\n', '', s, flags=re.M)
    head = ('-- Rollingstone SCM SaaS | %s\n-- Baseline migration (%s) for MySQL 8.0.16+ / 8.4. No destructive statements.\n'
            '-- Identical to database/%s.sql without its CREATE DATABASE / USE / SET lines (Flyway connects to the schema).\n\n') % (db, title, db)
    return head + s

open(R + 'db/migration/V1__baseline_inbound_schema.sql', 'w').write(baseline('scm_inbound_db', 'receiving and putaway'))
open(R + 'db/asn/V1__baseline_asn_schema.sql', 'w').write(baseline('scm_asn_db', 'advance shipping notices'))

W = "'system:inbound-template (V2)'"
open(R + 'db/migration/V2__platform_template.sql', 'w').write(f"""-- Platform template: the inbound order types every tenant starts with (pseudo-tenant PLATFORM, ACTIVE).
-- Copied into each tenant by TemplateProvisioner when it becomes ACTIVE; tenants may add or change their own afterwards.
-- requires_asn: an inbound order of this type is built from an ASN only (not straight from a purchase order).
-- putaway_required: accepted stock gets putaway tasks from the receiving location to storage.
INSERT INTO tenant_registry (tenant_id, tenant_code, status, source_version) VALUES ('00000000-0000-0000-0000-000000000000', 'PLATFORM', 'ACTIVE', 0);
INSERT INTO `inbound_order_type` (tenant_id, code, name, requires_asn, putaway_required, lifecycle_status, created_by, updated_by) VALUES
  ('00000000-0000-0000-0000-000000000000', 'STANDARD', 'Supplier delivery, with or without an ASN', 0, 1, 'ACTIVE', {W}, {W}),
  ('00000000-0000-0000-0000-000000000000', 'ASN_REQUIRED', 'Supplier delivery announced by an ASN', 1, 1, 'ACTIVE', {W}, {W}),
  ('00000000-0000-0000-0000-000000000000', 'DIRECT', 'Received straight into its final location (no putaway)', 0, 0, 'ACTIVE', {W}, {W});
""")

def trig(t, why):
    return (f"CREATE TRIGGER {t}_no_update BEFORE UPDATE ON {t} FOR EACH ROW\n  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '{t} is append-only{why}';\n"
            f"CREATE TRIGGER {t}_no_delete BEFORE DELETE ON {t} FOR EACH ROW\n  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '{t} is append-only{why}';\n")

open(R + 'db/migration/V3__append_only_history.sql', 'w').write(
    "-- What happened at receiving is never rewritten, not even by the service's own database account.\n" + trig('receipt_status_history', ''))
open(R + 'db/asn/V2__append_only_history.sql', 'w').write(
    "-- ASN history and what receiving reported against it are never rewritten.\n" + trig('asn_status_history', '') +
    trig('asn_receipt_projection', ': receipts add rows, they never change one'))
print('ok')
