"""Writes the Keycloak additions of agent-runtime (and its client secrets into infrastructure/.env, never printed).

Run from anywhere:
    python3 tools/codegen/gen-agent-runtime-realm-additions.py
then python3 infrastructure/keycloak/render-realm.py, then Partial import of
infrastructure/keycloak/generated/rollingstone-scm-agent-runtime-additions.json with "If a resource exists: Overwrite".

Overwrite, not Skip: the file also holds the AI employees that mcp-gateway created (scm-agent-acme-buyer, ...), now with a
second audience, scm-llm-gateway, so their tokens open both gateways. Skip would leave them as they are. Their secrets
and service-account users (realm roles ai-agent + tenant-viewer, attribute tenant_id) stay the same; nothing else in
the realm refers to them.

What it adds:
  scm-agent-runtime        audience of the REST API /api/v1. It calls no SCM service itself: the AI employees call the
                           gateways with their own tokens (client credentials), so it needs no flows of its own.
  scm-agent-runtime-web    OIDC client of the runtime's UI (chat, live run view, employees).
  scm-agent-acme-buyer, scm-agent-acme-order-desk, scm-agent-acme-inventory-controller, scm-agent-globex-buyer
                           the AI employees, with audiences scm-mcp-gateway and scm-llm-gateway.
  scm-test-agentrt-*       NON-PRODUCTION test identities of the REST API (hardcoded tenant claim, audience
                           scm-agent-runtime): AI operator, governor, procurement buyer, order manager, viewer, a client
                           without a role, an AI agent (refused), GLOBEX operator, platform admin and support.
"""
import copy, json, os, re, secrets

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), '..', '..'))
K = ROOT + '/infrastructure/keycloak'
sh = json.load(open(K + '/realm/rollingstone-scm-shipping-additions.json'))
cl = {c['clientId']: c for c in sh['clients']}
mcp = json.load(open(K + '/realm/rollingstone-scm-mcp-gateway-additions.json'))
mcp_clients = {c['clientId']: c for c in mcp['clients']}
mcp_users = {u.get('serviceAccountClientId'): u for u in mcp['users']}
ACME = '7c9e6679-7425-40de-944b-e07fc1f90ae7'
GLX = '3f2b8e1a-5d4c-4b9a-8e7f-1a2b3c4d5e6f'
HARDCODED = [m for m in cl['scm-test-ship-acme-associate']['protocolMappers'] if m['protocolMapper'] == 'oidc-hardcoded-claim-mapper'][0]
EMPLOYEES = ['scm-agent-acme-buyer', 'scm-agent-acme-order-desk', 'scm-agent-acme-inventory-controller', 'scm-agent-globex-buyer']


def aud(target):
    return {"name": "audience " + target, "protocol": "openid-connect", "protocolMapper": "oidc-audience-mapper", "consentRequired": False,
            "config": {"included.client.audience": target, "access.token.claim": "true", "id.token.claim": "false", "introspection.token.claim": "true"}}


def tenant_claim(tenant):
    m = copy.deepcopy(HARDCODED)
    m['config']['claim.value'] = tenant
    return m


runtime = {
    "clientId": "scm-agent-runtime", "name": "Agent Runtime",
    "description": "Agent runtime: audience of /api/v1 (AI employees, their tasks and runs). People give AI employees tasks here; "
                   "the employees reach Claude and the SCM tools with their own client credentials, through llm-gateway and mcp-gateway.",
    "enabled": True, "protocol": "openid-connect", "publicClient": False, "clientAuthenticatorType": "client-secret",
    "secret": "${SCM_AGENT_RUNTIME_CLIENT_SECRET}",
    "standardFlowEnabled": False, "implicitFlowEnabled": False, "directAccessGrantsEnabled": False, "serviceAccountsEnabled": False,
    "frontchannelLogout": False, "fullScopeAllowed": True, "attributes": {"access.token.lifespan": "300"},
    "protocolMappers": [], "defaultClientScopes": ["basic", "acr", "profile", "scm-claims"], "optionalClientScopes": [],
}

web = copy.deepcopy(cl['scm-shipping-web'])
web = json.loads(json.dumps(web).replace('17116', '17120').replace('7116', '7120').replace('scm-shipping-service', 'scm-agent-runtime'))
web.update(clientId='scm-agent-runtime-web', name='Agent Runtime - UI', secret='${SCM_AGENT_RUNTIME_WEB_CLIENT_SECRET}',
           description='Confidential OIDC client for the agent runtime UI (authorization code + PKCE S256). 17120 is the spare port used for smoke tests.')

clients = [runtime, web]
users = []
secrets_needed = ['SCM_AGENT_RUNTIME_CLIENT_SECRET', 'SCM_AGENT_RUNTIME_WEB_CLIENT_SECRET']

for cid in EMPLOYEES:          # the AI employees: as mcp-gateway defined them, plus the llm-gateway audience
    c = copy.deepcopy(mcp_clients[cid])
    names = [m['name'] for m in c['protocolMappers']]
    if 'audience scm-llm-gateway' not in names:
        c['protocolMappers'].append(aud('scm-llm-gateway'))
    c['description'] = c.get('description', '').split(' Audiences:')[0] + ' Audiences: scm-mcp-gateway (tools) and scm-llm-gateway (Claude).'
    clients.append(c)
    users.append(copy.deepcopy(mcp_users[cid]))

TESTS = [  # suffix, roles, tenant, description
    ('acme-operator', ['ai-agent-operator'], ACME, 'ACME AI agent operator (gives any employee tasks)'),
    ('acme-governor', ['ai-governance-admin'], ACME, 'ACME AI governance admin (pauses, resumes, changes employees)'),
    ('acme-buyer', ['procurement-buyer'], ACME, 'ACME procurement buyer (gives the AI Buyer tasks, no one else)'),
    ('acme-orders', ['order-manager'], ACME, 'ACME order manager (gives the AI Order Desk tasks)'),
    ('acme-viewer', ['tenant-viewer'], ACME, 'ACME viewer (reads, gives no tasks)'),
    ('acme-no-role', ['offline_access'], ACME, 'ACME client without a runtime role (403)'),
    ('acme-agent', ['ai-agent', 'tenant-viewer'], ACME, 'an AI agent calling the API (refused: agents work inside the runtime)'),
    ('globex-operator', ['ai-agent-operator'], GLX, 'GLOBEX AI agent operator (tenant isolation)'),
    ('platform-admin', ['platform-admin'], None, 'platform admin (every tenant, X-Tenant-Id)'),
    ('platform-support', ['platform-support'], None, 'platform support (reads every tenant, X-Tenant-Id)'),
]
base = cl['scm-test-ship-acme-associate']
for suffix, roles, tenant, desc in TESTS:
    cid = 'scm-test-agentrt-' + suffix
    env = 'SCM_TEST_AGENTRT_' + suffix.upper().replace('-', '_') + '_SECRET'
    c = copy.deepcopy(base)
    c.update(clientId=cid, name=cid, description='NON-PRODUCTION API test identity: ' + desc, secret='${' + env + '}')
    c['protocolMappers'] = [aud('scm-agent-runtime')] + ([tenant_claim(tenant)] if tenant else [])
    clients.append(c)
    users.append({"username": "service-account-" + cid, "enabled": True, "serviceAccountClientId": cid, "realmRoles": roles})
    secrets_needed.append(env)

doc = {"realm": "rollingstone-scm", "ifResourceExists": "OVERWRITE", "clients": clients, "users": users}
out = K + '/realm/rollingstone-scm-agent-runtime-additions.json'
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
        f.write('\n# agent-runtime (7120): Keycloak client secrets (generated)\n')
    for k in new:
        f.write(k + '=' + secrets.token_urlsafe(32) + '\n')
        added.append(k)
print(len(clients), 'clients,', len(users), 'users; secrets added to .env:', len(added), '(values not printed)')
