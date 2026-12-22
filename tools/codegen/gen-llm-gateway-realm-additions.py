"""Writes the Keycloak additions of llm-gateway (and its client secrets into infrastructure/.env, never printed).

Run from anywhere:
    python3 tools/codegen/gen-llm-gateway-realm-additions.py
then python3 infrastructure/keycloak/render-realm.py, then Partial import of
infrastructure/keycloak/generated/rollingstone-scm-llm-gateway-additions.json ("If a resource exists: Skip").

What it adds:
  scm-llm-gateway          audience of POST /v1/messages and of the REST API /api/v1. It calls no SCM service, so it is no
                           token-exchange requester and has no flows of its own.
  scm-llm-gateway-web      OIDC client of the gateway's UI.
  scm-test-llm-*           NON-PRODUCTION test identities (hardcoded tenant claim, audience scm-llm-gateway): two ACME
                           agents (one for the per-agent model and budget tests), a GLOBEX agent, a client without the
                           ai-agent role, and the readers and governors of the REST API.

The AI agents of mcp-gateway (scm-agent-acme-buyer, ...) get the scm-llm-gateway audience when agent-runtime is built:
a partial import with "Skip" does not change clients that already exist.
"""
import copy, json, os, re, secrets

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), '..', '..'))
K = ROOT + '/infrastructure/keycloak'
sh = json.load(open(K + '/realm/rollingstone-scm-shipping-additions.json'))
cl = {c['clientId']: c for c in sh['clients']}
ACME = '7c9e6679-7425-40de-944b-e07fc1f90ae7'
GLX = '3f2b8e1a-5d4c-4b9a-8e7f-1a2b3c4d5e6f'
HARDCODED = [m for m in cl['scm-test-ship-acme-associate']['protocolMappers'] if m['protocolMapper'] == 'oidc-hardcoded-claim-mapper'][0]


def aud(target):
    return {"name": "audience " + target, "protocol": "openid-connect", "protocolMapper": "oidc-audience-mapper", "consentRequired": False,
            "config": {"included.client.audience": target, "access.token.claim": "true", "id.token.claim": "false", "introspection.token.claim": "true"}}


def tenant_claim(tenant):
    m = copy.deepcopy(HARDCODED)
    m['config']['claim.value'] = tenant
    return m


gateway = {
    "clientId": "scm-llm-gateway", "name": "LLM Gateway",
    "description": "LLM gateway: audience of POST /v1/messages (AI agents) and /api/v1 (model routing, budgets, usage). "
                   "The only path from SCM AI agents to the Claude API.",
    "enabled": True, "protocol": "openid-connect", "publicClient": False, "clientAuthenticatorType": "client-secret",
    "secret": "${SCM_LLM_GATEWAY_CLIENT_SECRET}",
    "standardFlowEnabled": False, "implicitFlowEnabled": False, "directAccessGrantsEnabled": False, "serviceAccountsEnabled": False,
    "frontchannelLogout": False, "fullScopeAllowed": True, "attributes": {"access.token.lifespan": "300"},
    "protocolMappers": [], "defaultClientScopes": ["basic", "acr", "profile", "scm-claims"], "optionalClientScopes": [],
}

web = copy.deepcopy(cl['scm-shipping-web'])
web = json.loads(json.dumps(web).replace('17116', '17119').replace('7116', '7119').replace('scm-shipping-service', 'scm-llm-gateway'))
web.update(clientId='scm-llm-gateway-web', name='LLM Gateway - UI', secret='${SCM_LLM_GATEWAY_WEB_CLIENT_SECRET}',
           description='Confidential OIDC client for the LLM gateway UI (authorization code + PKCE S256). 17119 is the spare port used for smoke tests.')

TESTS = [  # suffix, roles, tenant, description
    ('acme-agent-1', ['ai-agent', 'tenant-viewer'], ACME, 'ACME AI agent 1 (calls Claude through the gateway)'),
    ('acme-agent-2', ['ai-agent', 'tenant-viewer'], ACME, 'ACME AI agent 2 (per-agent model and budget tests)'),
    ('acme-no-role', ['tenant-viewer'], ACME, 'ACME client without the ai-agent role (refused at the door)'),
    ('globex-agent', ['ai-agent', 'tenant-viewer'], GLX, 'GLOBEX AI agent (tenant isolation)'),
    ('platform-admin', ['platform-admin'], None, 'platform admin (every tenant, X-Tenant-Id)'),
    ('platform-support', ['platform-support'], None, 'platform support (reads every tenant, X-Tenant-Id)'),
    ('acme-governor', ['ai-governance-admin'], ACME, 'ACME AI governance admin (models per agent, budgets)'),
    ('acme-operator', ['ai-agent-operator'], ACME, 'ACME AI agent operator (reads)'),
    ('acme-admin', ['tenant-admin'], ACME, 'ACME tenant admin'),
    ('acme-finance', ['finance-analyst'], ACME, 'ACME finance analyst (reads costs and budgets)'),
    ('acme-viewer', ['tenant-viewer'], ACME, 'ACME viewer (read only)'),
    ('acme-orders', ['order-manager'], ACME, 'ACME order manager (no LLM gateway role: 403)'),
    ('globex-governor', ['ai-governance-admin'], GLX, 'GLOBEX AI governance admin (tenant isolation)'),
]

base = cl['scm-test-ship-acme-associate']
clients = [gateway, web]
users = []
secrets_needed = ['SCM_LLM_GATEWAY_CLIENT_SECRET', 'SCM_LLM_GATEWAY_WEB_CLIENT_SECRET']
for suffix, roles, tenant, desc in TESTS:
    cid = 'scm-test-llm-' + suffix
    env = 'SCM_TEST_LLM_' + suffix.upper().replace('-', '_') + '_SECRET'
    c = copy.deepcopy(base)
    c.update(clientId=cid, name=cid, description='NON-PRODUCTION API test identity: ' + desc, secret='${' + env + '}')
    c['protocolMappers'] = [aud('scm-llm-gateway')] + ([tenant_claim(tenant)] if tenant else [])
    clients.append(c)
    users.append({"username": "service-account-" + cid, "enabled": True, "serviceAccountClientId": cid, "realmRoles": roles})
    secrets_needed.append(env)

doc = {"realm": "rollingstone-scm", "ifResourceExists": "SKIP", "clients": clients, "users": users}
out = K + '/realm/rollingstone-scm-llm-gateway-additions.json'
json.dump(doc, open(out, 'w'), indent=2, ensure_ascii=False)
open(out, 'a').write('\n')

envp = ROOT + '/infrastructure/.env'
have = open(envp).read()
added = []
with open(envp, 'a') as f:
    new = [k for k in secrets_needed if not re.search(r'^' + k + '=', have, re.M)]
    if new:
        if not have.endswith('\n'):
            f.write('\n')
        f.write('\n# llm-gateway (7119): Keycloak client secrets (generated)\n')
    for k in new:
        f.write(k + '=' + secrets.token_urlsafe(32) + '\n')
        added.append(k)
print(len(clients), 'clients,', len(users), 'users; secrets added to .env:', len(added), '(values not printed)')
