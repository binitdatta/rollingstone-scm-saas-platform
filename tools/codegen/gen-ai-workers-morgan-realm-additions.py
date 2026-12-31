#!/usr/bin/env python3
"""Keycloak additions for Morgan, the third worker of ai-workers. New clients only; import them with "Skip" or "Overwrite".

  scm-ai-workers-fulfillment-<tenant>   Morgan's service identity: reads orders, stock and expected deliveries, gives Morgan a
                                        task. Each worker keeps an identity of its own and reaches only what it needs.
  scm-test-aiworkers-acme-orders        NON-PRODUCTION API test identity: an order manager.

Secrets go to infrastructure/.env, names to .env.example. Python standard library only.

    python3 tools/codegen/gen-ai-workers-morgan-realm-additions.py
"""
import copy, json, os, re, secrets

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), '..', '..'))
K = ROOT + '/infrastructure/keycloak/realm/rollingstone-scm-'
ACME, GLX = '7c9e6679-7425-40de-944b-e07fc1f90ae7', '3f2b8e1a-5d4c-4b9a-8e7f-1a2b3c4d5e6f'
workers = {c['clientId']: c for c in json.load(open(K + 'ai-workers-additions.json'))['clients']}


def aud(target):
    return {"name": "audience " + target, "protocol": "openid-connect", "protocolMapper": "oidc-audience-mapper", "consentRequired": False,
            "config": {"included.client.audience": target, "access.token.claim": "true", "id.token.claim": "false", "introspection.token.claim": "true"}}


clients, users, needed = [], [], []
SERVICES = ['scm-inventory-service', 'scm-purchase-order-service', 'scm-order-management-service', 'scm-agent-runtime']
for cid, env, roles, tenant, audiences, desc in [
    ('scm-ai-workers-fulfillment-acme', 'SCM_AI_WORKERS_FULFILLMENT_ACME_SECRET', ['ai-work-dispatcher', 'tenant-viewer'], ACME, SERVICES, 'Service identity of ai-workers for Morgan in ACME'),
    ('scm-ai-workers-fulfillment-globex', 'SCM_AI_WORKERS_FULFILLMENT_GLOBEX_SECRET', ['ai-work-dispatcher', 'tenant-viewer'], GLX, SERVICES, 'Service identity of ai-workers for Morgan in GLOBEX'),
    ('scm-test-aiworkers-acme-orders', 'SCM_TEST_AIWORKERS_ACME_ORDERS_SECRET', ['order-manager'], ACME, ['scm-ai-workers'], 'NON-PRODUCTION API test identity: ACME order manager: looks, asks again, closes')]:
    c = copy.deepcopy(workers['scm-test-aiworkers-acme-auditor'])
    c.update(clientId=cid, name=cid, description=desc, secret='${' + env + '}', attributes={"access.token.lifespan": "300"}, protocolMappers=[aud(a) for a in audiences])
    clients.append(c)
    users.append({"username": "service-account-" + cid, "enabled": True, "serviceAccountClientId": cid, "realmRoles": roles, "attributes": {"tenant_id": [tenant]}})
    needed.append(env)
with open(K + 'ai-workers-morgan-additions.json', 'w') as f:
    json.dump({"realm": "rollingstone-scm", "ifResourceExists": "SKIP", "clients": clients, "users": users}, f, indent=2, ensure_ascii=False)
    f.write('\n')
for path, value in ((ROOT + '/infrastructure/.env', lambda: secrets.token_urlsafe(32)), (ROOT + '/infrastructure/.env.example', lambda: '')):
    have = open(path).read()
    new = [k for k in needed if not re.search('^' + k + '=', have, re.M)]
    if new:
        with open(path, 'a') as f:
            f.write(('' if have.endswith('\n') else '\n') + "\n# ---- ai-workers 7122, Morgan: service identity per tenant and a NON-PRODUCTION test client\n")
            f.writelines(k + '=' + value() + '\n' for k in new)
print(len(clients), 'clients,', len(users), 'users (values not printed)')
