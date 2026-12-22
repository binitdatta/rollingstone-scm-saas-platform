#!/usr/bin/env python3
"""Writes the migration files of approval-inbox: the baseline of scm_ai_hitl_db from database/scm_ai_hitl_db.sql, the
platform pseudo-tenant, append-only triggers on the evidence of a decision, and the local dev seed. Python standard
library only.

    python3 tools/codegen/gen-approval-inbox-migrations.py

The inbox's own runner (approval_inbox/migrations.py, the same as mcp-gateway's) applies db/migration/V*.sql once each, in
version order, and db/seed-dev/R__*.sql again whenever their content changes (local profile only).
"""
import os, re

ROOT = os.path.abspath(os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', '..')) + '/'
R = ROOT + 'platform-services/approval-inbox/src/approval_inbox/db/'
for d in ('migration', 'seed-dev'):
    os.makedirs(R + d, exist_ok=True)

PLATFORM = '00000000-0000-0000-0000-000000000000'
ACME = '7c9e6679-7425-40de-944b-e07fc1f90ae7'
GLOBEX = '3f2b8e1a-5d4c-4b9a-8e7f-1a2b3c4d5e6f'

db = 'scm_ai_hitl_db'
s = open(ROOT + 'database/%s.sql' % db).read()
s = re.sub(r'^CREATE DATABASE[^\n]*\n|^USE [^\n]*\n|^SET SESSION time_zone[^\n]*\n', '', s, flags=re.M)
head = ('-- Rollingstone SCM SaaS | %s\n-- Baseline migration (approval policies, requests, stages, decisions, grants, history) for MySQL 8.0.16+ / 8.4.'
        ' No destructive statements.\n-- Identical to database/%s.sql without its CREATE DATABASE / USE / SET lines.\n\n') % (db, db)
open(R + 'migration/V1__baseline_hitl_schema.sql', 'w').write(head + s)

open(R + 'migration/V2__platform_tenant.sql', 'w').write(f"""-- The platform pseudo-tenant. The inbox gives every ACTIVE tenant its default approval policies (approval_inbox/policies.py)
-- when the tenant becomes ACTIVE; the platform tenant itself has no requests.
INSERT INTO tenant_registry (tenant_id, tenant_code, status, source_version) VALUES ('{PLATFORM}', 'PLATFORM', 'ACTIVE', 0);
""")


def trig(t, why=''):
    return (f"CREATE TRIGGER {t}_no_update BEFORE UPDATE ON {t} FOR EACH ROW\n  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '{t} is append-only{why}';\n"
            f"CREATE TRIGGER {t}_no_delete BEFORE DELETE ON {t} FOR EACH ROW\n  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '{t} is append-only{why}';\n")


open(R + 'migration/V3__append_only_evidence.sql', 'w').write(
    "-- The evidence of a human decision is never rewritten, not even by the service's own database account: who decided\n"
    "-- with which roles, the decision bound to the action hash, the grant to carry out exactly that action and its single\n"
    "-- use, and the history of every request.\n"
    + trig('approval_candidate')
    + trig('approval_decision', ': a decision is bound to the action hash it was made on')
    + trig('approval_grant', ': the approved action is fixed by its hash')
    + trig('grant_consumption', ': a grant is used once')
    + trig('approval_history'))

open(R + 'seed-dev/R__dev_tenants.sql', 'w').write(f"""-- Local profile only (db/seed-dev). Re-runnable: rows are inserted only when missing.
--
-- Both demo tenants are registered, so the inbox works before the platform's tenant events arrive. Their default
-- approval policies are written by the inbox itself at start-up.
INSERT IGNORE INTO tenant_registry (tenant_id, tenant_code, status, source_version) VALUES
  ('{ACME}', 'ACME', 'ACTIVE', 0),
  ('{GLOBEX}', 'GLOBEX', 'ACTIVE', 0);
""")
print('ok')
