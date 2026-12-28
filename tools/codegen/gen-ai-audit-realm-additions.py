"""Writes the Keycloak additions of ai-audit (and its secrets into infrastructure/.env, never printed).

Run from anywhere:
    python3 tools/codegen/gen-ai-audit-realm-additions.py
then python3 infrastructure/keycloak/render-realm.py, then Partial import of
infrastructure/keycloak/generated/rollingstone-scm-ai-audit-additions.json ("If a resource exists: Skip").

What it adds:
  scm-ai-audit          audience of ai-audit's REST API and of its UI's tokens (no flows of its own: ai-audit calls nobody).
  scm-ai-audit-web      OIDC client of the ai-audit UI (authorization code + PKCE S256), port 7121, spare 17121.
  scm-test-aiaudit-*    NON-PRODUCTION API test identities (client credentials, tenant_id as a user attribute).
And SCM_AI_AUDIT_ANCHOR_KEY in .env: the key of the anchors' HMAC signature, separate from every client secret.
The demo people who read the evidence already exist: acme.auditor (auditor), acme.ai.governor (ai-governance-admin),
acme.ai.operator (ai-agent-operator), acme.admin (tenant-admin), security.admin, platform.admin, platform.support.
"""
import copy, json, os, re, secrets

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), '..', '..'))
K = ROOT + '/infrastructure/keycloak'
sh = json.load(open(K + '/realm/rollingstone-scm-shipping-additions.json'))
cl = {c['clientId']: c for c in sh['clients']}
ACME = '7c9e6679-7425-40de-944b-e07fc1f90ae7'
GLX = '3f2b8e1a-5d4c-4b9a-8e7f-1a2b3c4d5e6f'


def aud(target):
    return {"name": "audience " + target, "protocol": "openid-connect", "protocolMapper": "oidc-audience-mapper", "consentRequired": False,
            "config": {"included.client.audience": target, "access.token.claim": "true", "id.token.claim": "false", "introspection.token.claim": "true"}}


api = {
    "clientId": "scm-ai-audit", "name": "AI audit",
    "description": "ai-audit (7121): audience of /api/v1 and of the UI's tokens. Tamper-evident evidence of AI runs.",
    "enabled": True, "protocol": "openid-connect", "publicClient": False, "clientAuthenticatorType": "client-secret",
    "secret": "${SCM_AI_AUDIT_CLIENT_SECRET}",
    "standardFlowEnabled": False, "implicitFlowEnabled": False, "directAccessGrantsEnabled": False, "serviceAccountsEnabled": False,
    "frontchannelLogout": False, "fullScopeAllowed": True, "attributes": {"access.token.lifespan": "300"},
    "defaultClientScopes": ["basic", "acr", "profile", "scm-claims"], "optionalClientScopes": [],
}

web = copy.deepcopy(cl['scm-shipping-web'])
web = json.loads(json.dumps(web).replace('17116', '17121').replace('7116', '7121').replace('scm-shipping-service', 'scm-ai-audit'))
web.update(clientId='scm-ai-audit-web', name='AI audit - UI', secret='${SCM_AI_AUDIT_WEB_CLIENT_SECRET}',
           description='Confidential OIDC client for the ai-audit UI (authorization code + PKCE S256). 17121 is the spare port used for smoke tests.')
assert any(m.get('config', {}).get('included.client.audience') == 'scm-ai-audit' for m in web.get('protocolMappers', [])), \
    'the web client must put scm-ai-audit in the audience'

TESTS = [  # suffix, roles, tenant, description
    ('platform-admin', ['platform-admin'], None, 'platform admin (every tenant, X-Tenant-Id; verifies and anchors)'),
    ('platform-support', ['platform-support'], None, 'platform support (reads every tenant, X-Tenant-Id; cannot verify)'),
    ('security-admin', ['security-admin'], None, 'security admin (every tenant, X-Tenant-Id; verifies and anchors)'),
    ('acme-auditor', ['auditor'], ACME, 'ACME auditor: reads, verifies and anchors'),
    ('acme-governor', ['ai-governance-admin'], ACME, 'ACME AI governance admin: reads, verifies and anchors'),
    ('acme-operator', ['ai-agent-operator'], ACME, 'ACME AI agent operator: reads only'),
    ('acme-viewer', ['tenant-viewer'], ACME, 'ACME viewer (no ai-audit role: 403)'),
    ('globex-auditor', ['auditor'], GLX, 'GLOBEX auditor (tenant isolation)'),
]

base = cl['scm-test-ship-acme-associate']
clients = [api, web]
users = []
secrets_needed = ['SCM_AI_AUDIT_CLIENT_SECRET', 'SCM_AI_AUDIT_WEB_CLIENT_SECRET', 'SCM_AI_AUDIT_ANCHOR_KEY']
for suffix, roles, tenant, desc in TESTS:
    cid = 'scm-test-aiaudit-' + suffix
    env = 'SCM_TEST_AIAUDIT_' + suffix.upper().replace('-', '_') + '_SECRET'
    c = copy.deepcopy(base)
    c.update(clientId=cid, name=cid, description='NON-PRODUCTION API test identity: ' + desc, secret='${' + env + '}')
    c['attributes'] = {"access.token.lifespan": "300"}
    c['protocolMappers'] = [aud('scm-ai-audit')]
    clients.append(c)
    u = {"username": "service-account-" + cid, "enabled": True, "serviceAccountClientId": cid, "realmRoles": roles}
    if tenant:
        u["attributes"] = {"tenant_id": [tenant]}
    users.append(u)
    secrets_needed.append(env)

doc = {"realm": "rollingstone-scm", "ifResourceExists": "SKIP", "clients": clients, "users": users}
out = K + '/realm/rollingstone-scm-ai-audit-additions.json'
json.dump(doc, open(out, 'w'), indent=2, ensure_ascii=False)
open(out, 'a').write('\n')

envp = ROOT + '/infrastructure/.env'
have = open(envp).read()
added = []
with open(envp, 'a') as f:
    if not have.endswith('\n'):
        f.write('\n')
    new = [k for k in secrets_needed if not re.search(r'^' + k + '=', have, re.M)]
    if new:
        f.write('\n# ai-audit (7121): Keycloak client secrets and the anchor signing key (generated)\n')
    for k in new:
        f.write(k + '=' + secrets.token_urlsafe(32) + '\n')
        added.append(k)
print(len(clients), 'clients,', len(users), 'users; secrets added to .env:', len(added), '(values not printed)')
