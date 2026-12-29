"""Writes the Keycloak additions of ai-workers (and its secrets into infrastructure/.env, never printed).

    python3 tools/codegen/gen-ai-workers-realm-additions.py
then python3 infrastructure/keycloak/render-realm.py, then Partial import of
infrastructure/keycloak/generated/rollingstone-scm-ai-workers-additions.json ("If a resource exists: Skip").

What it adds:
  ai-work-dispatcher     realm role: may read, and give an AI employee a task. Only for the service identities below.
  scm-ai-workers         audience of the REST API and of the UI's tokens (no flows of its own).
  scm-ai-workers-web     OIDC client of the UI (authorization code + PKCE S256), port 7122, spare 17122.
  scm-ai-workers-<tenant>  the service's own identity in a tenant: reads inventory, gives tasks at agent-runtime.
  scm-test-aiworkers-*   NON-PRODUCTION API test identities.
"""
import copy, json, os, re, secrets

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), '..', '..'))
K = ROOT + '/infrastructure/keycloak'
cl = {c['clientId']: c for c in json.load(open(K + '/realm/rollingstone-scm-ai-audit-additions.json'))['clients']}
ACME = '7c9e6679-7425-40de-944b-e07fc1f90ae7'
GLX = '3f2b8e1a-5d4c-4b9a-8e7f-1a2b3c4d5e6f'


def aud(target):
    return {"name": "audience " + target, "protocol": "openid-connect", "protocolMapper": "oidc-audience-mapper", "consentRequired": False,
            "config": {"included.client.audience": target, "access.token.claim": "true", "id.token.claim": "false", "introspection.token.claim": "true"}}


def renamed(c):
    return json.loads(json.dumps(c).replace('17121', '17122').replace('7121', '7122').replace('scm-ai-audit', 'scm-ai-workers').replace('SCM_AI_AUDIT', 'SCM_AI_WORKERS'))


api = renamed(cl['scm-ai-audit'])
api.update(name='AI workers', description="ai-workers (7122): audience of /api/v1 and of the UI's tokens. Cases of the AI workers.")
web = renamed(cl['scm-ai-audit-web'])
web.update(name='AI workers - UI', description='Confidential OIDC client for the ai-workers UI (authorization code + PKCE S256). 17122 is the spare port used for smoke tests.')
assert any(m.get('config', {}).get('included.client.audience') == 'scm-ai-workers' for m in web['protocolMappers'])

SERVICE = ['ai-work-dispatcher', 'tenant-viewer']
IDS = [  # client id, env variable, roles, tenant, audiences, description
    ('scm-ai-workers-acme', 'SCM_AI_WORKERS_ACME_SECRET', SERVICE, ACME, ['scm-inventory-service', 'scm-agent-runtime'], 'Service identity of ai-workers in ACME'),
    ('scm-ai-workers-globex', 'SCM_AI_WORKERS_GLOBEX_SECRET', SERVICE, GLX, ['scm-inventory-service', 'scm-agent-runtime'], 'Service identity of ai-workers in GLOBEX')]
for suffix, roles, tenant, desc in [
    ('acme-controller', ['inventory-controller'], ACME, 'ACME inventory controller: looks, asks again, closes'),
    ('acme-governor', ['ai-governance-admin'], ACME, 'ACME AI governance admin: settings'),
    ('acme-auditor', ['auditor'], ACME, 'ACME auditor: reads only'),
    ('acme-viewer', ['tenant-viewer'], ACME, 'ACME viewer (no ai-workers role: 403)'),
    ('globex-admin', ['tenant-admin'], GLX, 'GLOBEX tenant admin (tenant isolation)'),
    ('platform-support', ['platform-support'], None, 'platform support (reads every tenant, X-Tenant-Id)')]:
    IDS.append(('scm-test-aiworkers-' + suffix, 'SCM_TEST_AIWORKERS_' + suffix.upper().replace('-', '_') + '_SECRET', roles, tenant, ['scm-ai-workers'],
                'NON-PRODUCTION API test identity: ' + desc))

base = cl['scm-test-aiaudit-acme-auditor']
clients, users, needed = [api, web], [], ['SCM_AI_WORKERS_CLIENT_SECRET', 'SCM_AI_WORKERS_WEB_CLIENT_SECRET']
for cid, env, roles, tenant, audiences, desc in IDS:
    c = copy.deepcopy(base)
    c.update(clientId=cid, name=cid, description=desc, secret='${' + env + '}', attributes={"access.token.lifespan": "300"}, protocolMappers=[aud(a) for a in audiences])
    clients.append(c)
    u = {"username": "service-account-" + cid, "enabled": True, "serviceAccountClientId": cid, "realmRoles": roles}
    if tenant:
        u["attributes"] = {"tenant_id": [tenant]}
    users.append(u)
    needed.append(env)

role = {"name": "ai-work-dispatcher", "description": "Service identities of ai-workers: read, and give an AI employee a task. Never give it to a person.",
        "composite": False, "clientRole": False}
out = K + '/realm/rollingstone-scm-ai-workers-additions.json'
with open(out, 'w') as f:
    json.dump({"realm": "rollingstone-scm", "ifResourceExists": "SKIP", "roles": {"realm": [role]}, "clients": clients, "users": users}, f, indent=2, ensure_ascii=False)
    f.write('\n')
text = open(out).read()
assert 'aiaudit' not in text and 'ai-audit' not in text.lower() and '7121' not in text, 'something of ai-audit is left'

envp = ROOT + '/infrastructure/.env'
have = open(envp).read()
new = [k for k in needed if not re.search(r'^' + k + '=', have, re.M)]
if new:
    with open(envp, 'a') as f:
        f.write(('' if have.endswith('\n') else '\n') + '\n# ai-workers (7122): Keycloak client secrets (generated)\n')
        f.writelines(k + '=' + secrets.token_urlsafe(32) + '\n' for k in new)
exp = ROOT + '/infrastructure/.env.example'
have = open(exp).read()
if needed[0] + '=' not in have:
    with open(exp, 'a') as f:
        f.write(('' if have.endswith('\n') else '\n') + '\n# ---- ai-workers 7122: Keycloak client secrets (OAuth2 clients, the service identity per tenant and NON-PRODUCTION test clients)\n')
        f.writelines(k + '=\n' for k in needed)
print(len(clients), 'clients,', len(users), 'users, 1 role; secrets added to .env:', len(new), '(values not printed)')
