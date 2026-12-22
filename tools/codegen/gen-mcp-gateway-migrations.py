#!/usr/bin/env python3
"""Writes the migration files of mcp-gateway: the baseline of scm_mcp_registry_db from database/scm_mcp_registry_db.sql,
the platform pseudo-tenant, append-only triggers, and the local dev seed. Python standard library only.

    python3 tools/codegen/gen-mcp-gateway-migrations.py

The gateway's own runner (mcp_gateway/migrations.py) applies db/migration/V*.sql once each, in version order, and
db/seed-dev/R__*.sql again whenever their content changes (local profile only) - the Flyway conventions the Java
services use.
"""
import os, re

ROOT = os.path.abspath(os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', '..')) + '/'
R = ROOT + 'platform-services/mcp-gateway/src/mcp_gateway/db/'
for d in ('migration', 'seed-dev'):
    os.makedirs(R + d, exist_ok=True)

PLATFORM = '00000000-0000-0000-0000-000000000000'
ACME = '7c9e6679-7425-40de-944b-e07fc1f90ae7'
GLOBEX = '3f2b8e1a-5d4c-4b9a-8e7f-1a2b3c4d5e6f'

db = 'scm_mcp_registry_db'
s = open(ROOT + 'database/%s.sql' % db).read()
s = re.sub(r'^CREATE DATABASE[^\n]*\n|^USE [^\n]*\n|^SET SESSION time_zone[^\n]*\n', '', s, flags=re.M)
head = ('-- Rollingstone SCM SaaS | %s\n-- Baseline migration (MCP servers, tools, grants, policies, tool calls, proposals) for MySQL 8.0.16+ / 8.4.'
        ' No destructive statements.\n-- Identical to database/%s.sql without its CREATE DATABASE / USE / SET lines.\n\n') % (db, db)
open(R + 'migration/V1__baseline_mcp_registry_schema.sql', 'w').write(head + s)

open(R + 'migration/V2__platform_tenant.sql', 'w').write(f"""-- The platform pseudo-tenant. Its rows are the template catalog: the MCP servers and tools the gateway offers, which
-- the gateway copies into each tenant when the tenant becomes ACTIVE (and re-versions when the code's catalog changes).
INSERT INTO tenant_registry (tenant_id, tenant_code, status, source_version) VALUES ('{PLATFORM}', 'PLATFORM', 'ACTIVE', 0);
""")


def trig(t, why=''):
    return (f"CREATE TRIGGER {t}_no_update BEFORE UPDATE ON {t} FOR EACH ROW\n  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '{t} is append-only{why}';\n"
            f"CREATE TRIGGER {t}_no_delete BEFORE DELETE ON {t} FOR EACH ROW\n  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '{t} is append-only{why}';\n")


open(R + 'migration/V3__append_only_evidence.sql', 'w').write(
    "-- The evidence of a tool call is never rewritten, not even by the service's own database account: the authorization\n"
    "-- decision, the result, and the binding of a proposal to the exact action a human will approve.\n"
    + trig('authorization_check')
    + trig('tool_result')
    + trig('approval_binding', ': the approved action is fixed by its hash'))

open(R + 'seed-dev/R__dev_tenants.sql', 'w').write(f"""-- Local profile only (db/seed-dev). Re-runnable: rows are inserted only when missing.
--
-- Both demo tenants are registered, so the gateway works before the platform's tenant events arrive. Their servers,
-- tools and the demo agents' grants are written by the gateway itself at start-up (catalog sync + dev grants).
INSERT IGNORE INTO tenant_registry (tenant_id, tenant_code, status, source_version) VALUES
  ('{ACME}', 'ACME', 'ACTIVE', 0),
  ('{GLOBEX}', 'GLOBEX', 'ACTIVE', 0);
""")
print('ok')
