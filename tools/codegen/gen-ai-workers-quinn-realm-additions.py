#!/usr/bin/env python3
"""Keycloak additions for Quinn, the fourth worker of ai-workers. Import them with "Overwrite".

  scm-mcp-gateway, scm-approval-inbox   EXISTING clients, one audience more: scm-warehouse-outbound-service. The gateway may then
                                        read the warehouse for an AI employee, and the inbox may carry out an approved wave
                                        with the approver's own sign-in. Neither has a service account and both keep their
                                        secret, so nothing is lost by replacing them.
  scm-agent-acme-wave-planner           Quinn's identity as an AI employee: tools and model, nothing else.
  scm-ai-workers-wave-<tenant>          the worker's service identity: reads waiting orders and waves, gives Quinn a task.
  scm-test-aiworkers-acme-supervisor    NON-PRODUCTION API test identity: a warehouse supervisor.

Secrets go to infrastructure/.env, names to .env.example. Python standard library only.

    python3 tools/codegen/gen-ai-workers-quinn-realm-additions.py
"""
import copy, json, os, re, secrets

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), '..', '..'))
K = ROOT + '/infrastructure/keycloak/realm/rollingstone-scm-'
ACME, GLX = '7c9e6679-7425-40de-944b-e07fc1f90ae7', '3f2b8e1a-5d4c-4b9a-8e7f-1a2b3c4d5e6f'
workers = {c['clientId']: c for c in json.load(open(K + 'ai-workers-additions.json'))['clients']}


def client(file, cid):
    return copy.deepcopy(next(c for c in json.load(open(K + file + '-additions.json'))['clients'] if c['clientId'] == cid))


def aud(target):
    return {"name": "audience " + target, "protocol": "openid-connect", "protocolMapper": "oidc-audience-mapper", "consentRequired": False,
            "config": {"included.client.audience": target, "access.token.claim": "true", "id.token.claim": "false", "introspection.token.claim": "true"}}


WAREHOUSE = 'scm-warehouse-outbound-service'
clients, users, needed = [], [], []
for c in (client('ai-workers-riley', 'scm-mcp-gateway'), client('approval-inbox', 'scm-approval-inbox')):   # Riley's file holds the gateway as it is now
    assert not c.get('serviceAccountsEnabled'), 'replacing the client would drop its service account'
    c['protocolMappers'].append(aud(WAREHOUSE))
    clients.append(c)
SERVICES = [WAREHOUSE, 'scm-agent-runtime']
AGENT = client('mcp-gateway', 'scm-agent-acme-order-desk')
TEST = workers['scm-test-aiworkers-acme-auditor']
LIFE = {"access.token.lifespan": "300"}
for cid, env, like, attributes, roles, tenant, audiences, desc in [
    ('scm-agent-acme-wave-planner', 'SCM_AGENT_ACME_WAVE_PLANNER_SECRET', AGENT, AGENT['attributes'], ['ai-agent', 'tenant-viewer'], ACME, ['scm-mcp-gateway', 'scm-llm-gateway'], 'AI employee Quinn, wave planner of ACME'),
    ('scm-ai-workers-wave-acme', 'SCM_AI_WORKERS_WAVE_ACME_SECRET', TEST, LIFE, ['ai-work-dispatcher', 'tenant-viewer'], ACME, SERVICES, 'Service identity of ai-workers for Quinn in ACME'),
    ('scm-ai-workers-wave-globex', 'SCM_AI_WORKERS_WAVE_GLOBEX_SECRET', TEST, LIFE, ['ai-work-dispatcher', 'tenant-viewer'], GLX, SERVICES, 'Service identity of ai-workers for Quinn in GLOBEX'),
    ('scm-test-aiworkers-acme-supervisor', 'SCM_TEST_AIWORKERS_ACME_SUPERVISOR_SECRET', TEST, LIFE, ['warehouse-supervisor'], ACME, ['scm-ai-workers'], 'NON-PRODUCTION API test identity: ACME warehouse supervisor: looks, asks again, closes')]:
    c = copy.deepcopy(like)
    c.update(clientId=cid, name=cid, description=desc, secret='${' + env + '}', attributes=dict(attributes), protocolMappers=[aud(a) for a in audiences])
    clients.append(c)
    users.append({"username": "service-account-" + cid, "enabled": True, "serviceAccountClientId": cid, "realmRoles": roles, "attributes": {"tenant_id": [tenant]}})
    needed.append(env)
with open(K + 'ai-workers-quinn-additions.json', 'w') as f:
    json.dump({"realm": "rollingstone-scm", "ifResourceExists": "OVERWRITE", "clients": clients, "users": users}, f, indent=2, ensure_ascii=False)
    f.write('\n')
for path, value in ((ROOT + '/infrastructure/.env', lambda: secrets.token_urlsafe(32)), (ROOT + '/infrastructure/.env.example', lambda: '')):
    have = open(path).read()
    new = [k for k in needed if not re.search('^' + k + '=', have, re.M)]
    if new:
        with open(path, 'a') as f:
            f.write(('' if have.endswith('\n') else '\n') + "\n# ---- ai-workers 7122, Quinn: the AI employee, a service identity per tenant and a NON-PRODUCTION test client\n")
            f.writelines(k + '=' + value() + '\n' for k in new)
print(len(clients), 'clients,', len(users), 'users (values not printed)')
