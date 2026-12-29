#!/usr/bin/env python3
"""Keycloak additions for Riley, the second worker of ai-workers. Import them with "Overwrite".

  scm-mcp-gateway                       EXISTING client, one audience more: scm-supplier-service. The gateway may then
                                        exchange an AI employee's token for one that supplier-service accepts. It has no
                                        service account and keeps its secret, so nothing is lost by replacing it.
  scm-ai-workers-procurement-<tenant>   Riley's service identity: reads stock, orders and suppliers, gives Riley a task.
                                        Kai keeps an identity of its own: each worker reaches only what it needs.
  scm-test-aiworkers-acme-buyer         NON-PRODUCTION API test identity.

Secrets go to infrastructure/.env, names to .env.example. Python standard library only.

    python3 tools/codegen/gen-ai-workers-riley-realm-additions.py
"""
import copy, json, os, re, secrets

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), '..', '..'))
K = ROOT + '/infrastructure/keycloak/realm/rollingstone-scm-'
ACME, GLX = '7c9e6679-7425-40de-944b-e07fc1f90ae7', '3f2b8e1a-5d4c-4b9a-8e7f-1a2b3c4d5e6f'
workers = {c['clientId']: c for c in json.load(open(K + 'ai-workers-additions.json'))['clients']}
gateway = next(c for c in json.load(open(K + 'mcp-gateway-additions.json'))['clients'] if c['clientId'] == 'scm-mcp-gateway')


def aud(target):
    return {"name": "audience " + target, "protocol": "openid-connect", "protocolMapper": "oidc-audience-mapper", "consentRequired": False,
            "config": {"included.client.audience": target, "access.token.claim": "true", "id.token.claim": "false", "introspection.token.claim": "true"}}


assert not gateway.get('serviceAccountsEnabled'), 'replacing the client would drop its service account'
gateway = copy.deepcopy(gateway)
gateway['protocolMappers'].append(aud('scm-supplier-service'))
clients, users, needed = [gateway], [], []
SERVICES = ['scm-inventory-service', 'scm-purchase-order-service', 'scm-supplier-service', 'scm-agent-runtime']
for cid, env, roles, tenant, audiences, desc in [
    ('scm-ai-workers-procurement-acme', 'SCM_AI_WORKERS_PROCUREMENT_ACME_SECRET', ['ai-work-dispatcher', 'tenant-viewer'], ACME, SERVICES, 'Service identity of ai-workers for Riley in ACME'),
    ('scm-ai-workers-procurement-globex', 'SCM_AI_WORKERS_PROCUREMENT_GLOBEX_SECRET', ['ai-work-dispatcher', 'tenant-viewer'], GLX, SERVICES, 'Service identity of ai-workers for Riley in GLOBEX'),
    ('scm-test-aiworkers-acme-buyer', 'SCM_TEST_AIWORKERS_ACME_BUYER_SECRET', ['procurement-buyer'], ACME, ['scm-ai-workers'], 'NON-PRODUCTION API test identity: ACME buyer: reorder points, looks, asks again')]:
    c = copy.deepcopy(workers['scm-test-aiworkers-acme-auditor'])
    c.update(clientId=cid, name=cid, description=desc, secret='${' + env + '}', attributes={"access.token.lifespan": "300"}, protocolMappers=[aud(a) for a in audiences])
    clients.append(c)
    users.append({"username": "service-account-" + cid, "enabled": True, "serviceAccountClientId": cid, "realmRoles": roles, "attributes": {"tenant_id": [tenant]}})
    needed.append(env)
with open(K + 'ai-workers-riley-additions.json', 'w') as f:
    json.dump({"realm": "rollingstone-scm", "ifResourceExists": "OVERWRITE", "clients": clients, "users": users}, f, indent=2, ensure_ascii=False)
    f.write('\n')
for path, value in ((ROOT + '/infrastructure/.env', lambda: secrets.token_urlsafe(32)), (ROOT + '/infrastructure/.env.example', lambda: '')):
    have = open(path).read()
    new = [k for k in needed if not re.search('^' + k + '=', have, re.M)]
    if new:
        with open(path, 'a') as f:
            f.write(('' if have.endswith('\n') else '\n') + "\n# ---- ai-workers 7122, Riley: service identity per tenant and a NON-PRODUCTION test client\n")
            f.writelines(k + '=' + value() + '\n' for k in new)
print(len(clients), 'clients,', len(users), 'users (values not printed)')
