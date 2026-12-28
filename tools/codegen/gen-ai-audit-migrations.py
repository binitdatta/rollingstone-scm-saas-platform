#!/usr/bin/env python3
"""Writes the migration files of ai-audit: the baseline of scm_ai_audit_db from database/scm_ai_audit_db.sql, the
platform pseudo-tenant, append-only triggers on the evidence, and the local dev seed. Python standard library only.

    python3 tools/codegen/gen-ai-audit-migrations.py

ai-audit's runner (ai_audit/migrations.py, the same as approval-inbox's) applies db/migration/V*.sql once each, in version
order, and db/seed-dev/R__*.sql again whenever their content changes (local profile only).
"""
import os, re

ROOT = os.path.abspath(os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', '..')) + '/'
R = ROOT + 'platform-services/ai-audit/src/ai_audit/db/'
for d in ('migration', 'seed-dev'):
    os.makedirs(R + d, exist_ok=True)

PLATFORM = '00000000-0000-0000-0000-000000000000'
ACME = '7c9e6679-7425-40de-944b-e07fc1f90ae7'
GLOBEX = '3f2b8e1a-5d4c-4b9a-8e7f-1a2b3c4d5e6f'

db = 'scm_ai_audit_db'
s = open(ROOT + 'database/%s.sql' % db).read()
assert '`evidence` JSON' in s, 'run tools/codegen/gen-ai-audit-schema-edits.py first'
s = re.sub(r'^CREATE DATABASE[^\n]*\n|^USE [^\n]*\n|^SET SESSION time_zone[^\n]*\n', '', s, flags=re.M)
head = ('-- Rollingstone SCM SaaS | %s\n-- Baseline migration (AI run traces, evidence, hash chain, integrity) for MySQL 8.0.16+ / 8.4.'
        ' No destructive statements.\n-- Identical to database/%s.sql without its CREATE DATABASE / USE / SET lines.\n\n') % (db, db)
open(R + 'migration/V1__baseline_ai_audit_schema.sql', 'w').write(head + s)

open(R + 'migration/V2__platform_tenant.sql', 'w').write(f"""-- The platform pseudo-tenant. AI evidence always belongs to a real tenant; the platform tenant holds none.
INSERT INTO tenant_registry (tenant_id, tenant_code, status, source_version) VALUES ('{PLATFORM}', 'PLATFORM', 'ACTIVE', 0);
""")


def trig(t, why=''):
    return (f"CREATE TRIGGER {t}_no_update BEFORE UPDATE ON {t} FOR EACH ROW\n  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '{t} is append-only{why}';\n"
            f"CREATE TRIGGER {t}_no_delete BEFORE DELETE ON {t} FOR EACH ROW\n  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '{t} is append-only{why}';\n")


open(R + 'migration/V3__append_only_evidence.sql', 'w').write(
    "-- AI evidence is never rewritten, not even by the service's own database account: each event as received, what it\n"
    "-- says about a model call, a tool call, a policy decision, an approval or a business effect, its place in the hash\n"
    "-- chain, the anchors and every integrity check with its issues. Someone who removes these triggers and edits a row\n"
    "-- is caught by Verify: the content hash, the chain or an anchor no longer matches.\n"
    + trig('audit_event', ': evidence is kept as received')
    + trig('model_event') + trig('tool_event') + trig('policy_event') + trig('approval_event') + trig('business_effect')
    + trig('chain_entry', ': the hash chain is only extended')
    + trig('chain_anchor')
    + trig('integrity_check') + trig('integrity_issue'))

open(R + 'seed-dev/R__dev_tenants.sql', 'w').write(f"""-- Local profile only (db/seed-dev). Re-runnable: rows are inserted only when missing.
--
-- Both demo tenants are registered, so evidence is kept before the platform's tenant events arrive.
INSERT IGNORE INTO tenant_registry (tenant_id, tenant_code, status, source_version) VALUES
  ('{ACME}', 'ACME', 'ACTIVE', 0),
  ('{GLOBEX}', 'GLOBEX', 'ACTIVE', 0);
""")
print('ok')
