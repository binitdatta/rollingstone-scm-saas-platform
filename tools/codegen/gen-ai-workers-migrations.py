#!/usr/bin/env python3
"""Writes the migration files of ai-workers' databases, one folder per worker (db/<worker>/migration and db/<worker>/seed-dev).
Kai: scm_ai_inventory_db, Riley: scm_ai_procurement_db, Morgan: scm_ai_fulfillment_db, Quinn: scm_ai_wave_db. Each: the script in database/, the platform pseudo-tenant, append-only triggers, dev tenants.
Python standard library only.

    python3 tools/codegen/gen-ai-workers-migrations.py
"""
import os, re

ROOT = os.path.abspath(os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', '..')) + '/'
PLATFORM = '00000000-0000-0000-0000-000000000000'
ACME = '7c9e6679-7425-40de-944b-e07fc1f90ae7'
GLOBEX = '3f2b8e1a-5d4c-4b9a-8e7f-1a2b3c4d5e6f'
WORKERS = {'inventory': 'scm_ai_inventory_db', 'procurement': 'scm_ai_procurement_db', 'fulfillment': 'scm_ai_fulfillment_db',
           'wave': 'scm_ai_wave_db'}


def trig(t, why):
    return ''.join(f"CREATE TRIGGER {t}_no_{op.lower()} BEFORE {op} ON {t} FOR EACH ROW\n  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '{t} is append-only: {why}';\n"
                   for op in ('UPDATE', 'DELETE'))


for worker, db in WORKERS.items():
    R = ROOT + 'platform-services/ai-workers/src/ai_workers/db/' + worker + '/'
    for d in ('migration', 'seed-dev'):
        os.makedirs(R + d, exist_ok=True)
    s = open(ROOT + 'database/%s.sql' % db).read()
    assert 'uq_case_subject' in s, 'run tools/codegen/gen-ai-workers-schema-edits.py first'
    s = re.sub(r'^CREATE DATABASE[^\n]*\n|^USE [^\n]*\n|^SET SESSION time_zone[^\n]*\n', '', s, flags=re.M)
    open(R + 'migration/V1__baseline.sql', 'w').write(
        f'-- Rollingstone SCM SaaS | {db}: cases of an AI worker. Identical to database/{db}.sql without its CREATE DATABASE / USE / SET lines.\n\n' + s)
    open(R + 'migration/V2__platform_tenant.sql', 'w').write(
        f"-- The platform pseudo-tenant. Cases always belong to a real tenant; the platform tenant has none.\n"
        f"INSERT INTO tenant_registry (tenant_id, tenant_code, status, source_version) VALUES ('{PLATFORM}', 'PLATFORM', 'ACTIVE', 0);\n")
    open(R + 'migration/V3__append_only.sql', 'w').write(
        "-- What the source said, what the AI employee saw, each step of a case and its result are never rewritten.\n"
        + trig('case_observation', 'kept as received') + trig('case_evidence', 'what the AI employee saw')
        + trig('case_history', 'the steps of a case') + trig('business_outcome', 'the result as confirmed'))
    open(R + 'seed-dev/R__dev_tenants.sql', 'w').write(
        f"-- Local profile only. Re-runnable: rows are inserted only when missing.\n"
        f"INSERT IGNORE INTO tenant_registry (tenant_id, tenant_code, status, source_version) VALUES\n"
        f"  ('{ACME}', 'ACME', 'ACTIVE', 0),\n  ('{GLOBEX}', 'GLOBEX', 'ACTIVE', 0);\n")
print('ok')
