#!/usr/bin/env python3
"""Writes the migration files of llm-gateway, which owns two databases:

  scm_llm_gateway_db   model catalog, routing, model requests, attempts, usage, errors, metrics
  scm_ai_cost_db       price book, budgets and their periods, reservations, usage events, rated charges, alerts

For each: V1 = the schema from database/<db>.sql, V2 = the platform pseudo-tenant, V3 = append-only triggers on the
evidence (what was decided, used and charged), and the local dev seed. Python standard library only.

    python3 tools/codegen/gen-llm-gateway-migrations.py

The gateway's runner (llm_gateway/migrations.py, the same as approval-inbox's) applies db/<db>/migration/V*.sql once each,
in version order, and db/<db>/seed-dev/R__*.sql again whenever their content changes (local profile only). The model
catalog, the price book and the default budgets are written per tenant by the gateway itself (llm_gateway/provisioning.py).
"""
import os, re

ROOT = os.path.abspath(os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', '..')) + '/'
PKG = ROOT + 'platform-services/llm-gateway/src/llm_gateway/db/'

PLATFORM = '00000000-0000-0000-0000-000000000000'
ACME = '7c9e6679-7425-40de-944b-e07fc1f90ae7'
GLOBEX = '3f2b8e1a-5d4c-4b9a-8e7f-1a2b3c4d5e6f'


def trig(t, why=''):
    return (f"CREATE TRIGGER {t}_no_update BEFORE UPDATE ON {t} FOR EACH ROW\n  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '{t} is append-only{why}';\n"
            f"CREATE TRIGGER {t}_no_delete BEFORE DELETE ON {t} FOR EACH ROW\n  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '{t} is append-only{why}';\n")


DBS = {
    'scm_llm_gateway_db': ('gateway', 'model catalog, routing, model requests, attempts, usage, errors, metrics',
                           "-- What the gateway decided and measured is never rewritten, not even by its own database account: the routing\n"
                           "-- decision of each request, the usage the provider reported for each attempt, and the provider's answer.\n"
                           + trig('routing_decision', ': the model chosen for a request is fixed')
                           + trig('model_usage', ': usage is what the provider reported')
                           + trig('model_response')),
    'scm_ai_cost_db': ('cost', 'price book, budgets, periods, reservations, usage events, rated charges, alerts',
                       "-- Money evidence is never rewritten: each movement of a reservation, the usage that was rated, the charges and\n"
                       "-- their allocation to budgets, and the alerts raised. Corrections are new rows (usage_correction).\n"
                       + trig('reservation_event')
                       + trig('usage_event', ': usage is corrected with usage_correction')
                       + trig('usage_component')
                       + trig('rated_charge', ': a charge is fixed once rated')
                       + trig('charge_commitment')
                       + trig('budget_charge')
                       + trig('budget_alert')),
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
        "-- gets its model catalog, price book and default budgets from llm_gateway/provisioning.py.\n"
        f"INSERT INTO tenant_registry (tenant_id, tenant_code, status, source_version) VALUES ('{PLATFORM}', 'PLATFORM', 'ACTIVE', 0);\n")
    open(R + 'migration/V3__append_only_evidence.sql', 'w').write(evidence)
    open(R + 'seed-dev/R__dev_tenants.sql', 'w').write(f"""-- Local profile only (db/{short}/seed-dev). Re-runnable: rows are inserted only when missing.
--
-- Both demo tenants are registered, so the gateway works before the platform's tenant events arrive. Their catalog,
-- prices and budgets are written by the gateway itself at start-up.
INSERT IGNORE INTO tenant_registry (tenant_id, tenant_code, status, source_version) VALUES
  ('{ACME}', 'ACME', 'ACTIVE', 0),
  ('{GLOBEX}', 'GLOBEX', 'ACTIVE', 0);
""")
print('ok')
