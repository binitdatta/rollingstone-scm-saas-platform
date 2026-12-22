#!/usr/bin/env python3
"""Writes the migration files of agent-runtime, which owns two databases:

  scm_ai_agent_registry_db   the AI employees: definitions, versions, identities, tool grants, limits, deployments, health
  scm_ai_orchestration_db    their runs: queue, leases, node executions, model and tool calls, approval waits, signals,
                             the timeline, LangGraph checkpoints

For each: V1 = the schema from database/<db>.sql, V2 = the platform pseudo-tenant, V3 = append-only triggers on the
evidence, and the local dev seed. Python standard library only.

    python3 tools/codegen/gen-agent-runtime-migrations.py

The runtime's runner (agent_runtime/migrations.py, the same as llm-gateway's) applies db/<db>/migration/V*.sql once each,
in version order, and db/<db>/seed-dev/R__*.sql again whenever their content changes (local profile only). The AI
employees themselves are written per tenant by the runtime at start-up (agent_runtime/catalog.py).
"""
import os, re

ROOT = os.path.abspath(os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', '..')) + '/'
PKG = ROOT + 'platform-services/agent-runtime/src/agent_runtime/db/'

PLATFORM = '00000000-0000-0000-0000-000000000000'
ACME = '7c9e6679-7425-40de-944b-e07fc1f90ae7'
GLOBEX = '3f2b8e1a-5d4c-4b9a-8e7f-1a2b3c4d5e6f'


def trig(t, why=''):
    return (f"CREATE TRIGGER {t}_no_update BEFORE UPDATE ON {t} FOR EACH ROW\n  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '{t} is append-only{why}';\n"
            f"CREATE TRIGGER {t}_no_delete BEFORE DELETE ON {t} FOR EACH ROW\n  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '{t} is append-only{why}';\n")


DBS = {
    'scm_ai_agent_registry_db': ('registry', 'AI employees: definitions, versions, identities, grants, limits, deployments',
                                 "-- The governance trail of the AI employees is never rewritten: every review of a version, every deployment\n"
                                 "-- change and every health observation stays as it was recorded.\n"
                                 + trig('agent_review') + trig('deployment_history') + trig('agent_health')),
    'scm_ai_orchestration_db': ('orchestration', 'agent runs, queue, leases, model and tool calls, approval waits, timeline, checkpoints',
                                "-- What a run did is never rewritten: its timeline, its status history, the business outcome of its proposals\n"
                                "-- and the index of its checkpoints.\n"
                                + trig('run_event', ': the timeline of a run is fixed once written')
                                + trig('run_history') + trig('business_outcome') + trig('run_checkpoint')),
}

for db, (short, what, evidence) in DBS.items():
    R = PKG + short + '/'
    for d in ('migration', 'seed-dev'):
        os.makedirs(R + d, exist_ok=True)
    s = open(ROOT + 'database/%s.sql' % db).read()
    s = re.sub(r'^CREATE DATABASE[^\n]*\n|^USE [^\n]*\n|^SET SESSION time_zone[^\n]*\n', '', s, flags=re.M)
    head = ('-- Rollingstone SCM SaaS | %s\n-- Baseline migration (%s) for MySQL 8.0.16+ / 8.4. No destructive statements.\n'
            '-- Identical to database/%s.sql without its CREATE DATABASE / USE / SET lines.\n\n') % (db, what, db)
    open(R + 'migration/V1__baseline_%s_schema.sql' % short, 'w').write(head + s)
    open(R + 'migration/V2__platform_tenant.sql', 'w').write(
        "-- The platform pseudo-tenant. Real tenants arrive from scm.platform.events.v1 (and the local dev seed); each ACTIVE tenant\n"
        "-- gets its AI employees from agent_runtime/catalog.py.\n"
        f"INSERT INTO tenant_registry (tenant_id, tenant_code, status, source_version) VALUES ('{PLATFORM}', 'PLATFORM', 'ACTIVE', 0);\n")
    open(R + 'migration/V3__append_only_evidence.sql', 'w').write(evidence)
    open(R + 'seed-dev/R__dev_tenants.sql', 'w').write(f"""-- Local profile only (db/{short}/seed-dev). Re-runnable: rows are inserted only when missing.
--
-- Both demo tenants are registered, so the runtime works before the platform's tenant events arrive. Their AI employees
-- are written by the runtime itself at start-up.
INSERT IGNORE INTO tenant_registry (tenant_id, tenant_code, status, source_version) VALUES
  ('{ACME}', 'ACME', 'ACTIVE', 0),
  ('{GLOBEX}', 'GLOBEX', 'ACTIVE', 0);
""")
print('ok')
