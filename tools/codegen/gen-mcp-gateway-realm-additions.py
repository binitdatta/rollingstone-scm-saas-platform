"""Writes the Keycloak additions of mcp-gateway (and its client secrets into infrastructure/.env, never printed).

Run from anywhere:
    python3 tools/codegen/gen-mcp-gateway-realm-additions.py
then python3 infrastructure/keycloak/render-realm.py, then Partial import of
infrastructure/keycloak/generated/rollingstone-scm-mcp-gateway-additions.json ("If a resource exists: Skip").

What it adds:
  scm-mcp-gateway              the gateway itself: audience of the MCP endpoints and the REST API, and the *requester* of
                               Keycloak standard token exchange (v2). Its own token scopes carry the audiences of the three
                               services it calls (inventory, order-management, purchase-order), so an agent's token can be
                               exchanged for one of them, one audience at a time.
  scm-mcp-gateway-web          OIDC client of the gateway's UI.
  scm-agent-<tenant>-<role>    AI agent identities (client credentials). The four AI employees of agent-runtime also get the
                               audience scm-llm-gateway (they call Claude through it). Realm roles ai-agent + tenant-viewer, tenant_id as
                               an attribute of the service-account user (not a hardcoded claim), because the exchanged token
                               is built from the gateway's client scopes: scm-claims copies the attribute into it.
                               client_credentials.use_refresh_token = true gives each agent token a real user session,
                               which token exchange looks up for the subject token.
  scm-test-mcp-*               NON-PRODUCTION REST test identities (hardcoded tenant claim, audience scm-mcp-gateway).
  acme.ai.governor, acme.ai.operator   people for the UI (ai-governance-admin, ai-agent-operator) in ACME.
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
    "clientId": "scm-mcp-gateway", "name": "MCP Gateway",
    "description": "MCP gateway: audience of /mcp/* and /api/v1; requester client of standard token exchange (agent token -> token "
                   "for inventory, order-management or purchase-order, one audience at a time)",
    "enabled": True, "protocol": "openid-connect", "publicClient": False, "clientAuthenticatorType": "client-secret",
    "secret": "${SCM_MCP_GATEWAY_CLIENT_SECRET}",
    "standardFlowEnabled": False, "implicitFlowEnabled": False, "directAccessGrantsEnabled": False, "serviceAccountsEnabled": False,
    "frontchannelLogout": False, "fullScopeAllowed": True,
    "attributes": {"standard.token.exchange.enabled": "true", "access.token.lifespan": "300"},
    "protocolMappers": [aud('scm-inventory-service'), aud('scm-order-management-service'), aud('scm-purchase-order-service')],
    "defaultClientScopes": ["basic", "acr", "scm-claims"], "optionalClientScopes": [],
}

web = copy.deepcopy(cl['scm-shipping-web'])
web = json.loads(json.dumps(web).replace('17116', '17117').replace('7116', '7117').replace('scm-shipping-service', 'scm-mcp-gateway'))
web.update(clientId='scm-mcp-gateway-web', name='MCP Gateway - UI', secret='${SCM_MCP_GATEWAY_WEB_CLIENT_SECRET}',
           description='Confidential OIDC client for the MCP gateway UI (authorization code + PKCE S256). 17117 is the spare port used for smoke tests.')

AGENTS = [  # suffix, tenant, roles, description
    ('acme-inventory-controller', ACME, ['ai-agent', 'tenant-viewer'], 'ACME AI inventory controller (inventory tools)'),
    ('acme-buyer', ACME, ['ai-agent', 'tenant-viewer'], 'ACME AI buyer (procurement tools, availability)'),
    ('acme-order-desk', ACME, ['ai-agent', 'tenant-viewer'], 'ACME AI order desk clerk (order tools, availability)'),
    ('acme-ungranted', ACME, ['ai-agent', 'tenant-viewer'], 'ACME AI agent with no tool grants (test: every call denied)'),
    ('acme-no-role', ACME, ['tenant-viewer'], 'ACME client without the ai-agent role (test: refused at the door)'),
    ('globex-buyer', GLX, ['ai-agent', 'tenant-viewer'], 'GLOBEX AI buyer (tenant isolation)'),
]
EMPLOYEES = {'acme-inventory-controller', 'acme-buyer', 'acme-order-desk', 'globex-buyer'}   # agent-runtime's AI employees
TESTS = [  # suffix, role, tenant, description
    ('platform-admin', 'platform-admin', None, 'platform admin (every tenant, X-Tenant-Id)'),
    ('platform-support', 'platform-support', None, 'platform support (reads every tenant, X-Tenant-Id)'),
    ('acme-governor', 'ai-governance-admin', ACME, 'ACME AI governance admin (grants, policies, tools on/off)'),
    ('acme-operator', 'ai-agent-operator', ACME, 'ACME AI agent operator (reads, withdraws proposals)'),
    ('acme-admin', 'tenant-admin', ACME, 'ACME tenant admin'),
    ('acme-viewer', 'tenant-viewer', ACME, 'ACME viewer (read only)'),
    ('acme-orders', 'order-manager', ACME, 'ACME order manager (no MCP gateway role: 403)'),
    ('globex-governor', 'ai-governance-admin', GLX, 'GLOBEX AI governance admin (tenant isolation)'),
]

base = cl['scm-test-ship-acme-associate']
clients = [gateway, web]
users = []
secrets_needed = ['SCM_MCP_GATEWAY_CLIENT_SECRET', 'SCM_MCP_GATEWAY_WEB_CLIENT_SECRET']
for suffix, tenant, roles, desc in AGENTS:
    cid = 'scm-agent-' + suffix
    env = 'SCM_AGENT_' + suffix.upper().replace('-', '_') + '_SECRET'
    c = copy.deepcopy(base)
    c.update(clientId=cid, name=cid, description='AI agent identity (client credentials): ' + desc, secret='${' + env + '}')
    c['attributes'] = {"access.token.lifespan": "300", "client_credentials.use_refresh_token": "true"}
    # the AI employees of agent-runtime also call Claude through llm-gateway: both audiences from the first import
    # (a later partial import cannot be relied on to add a mapper to an existing client)
    c['protocolMappers'] = [aud('scm-mcp-gateway')] + ([aud('scm-llm-gateway')] if suffix in EMPLOYEES else [])
    clients.append(c)
    users.append({"username": "service-account-" + cid, "enabled": True, "serviceAccountClientId": cid, "realmRoles": roles,
                  "attributes": {"tenant_id": [tenant]}})
    secrets_needed.append(env)
for suffix, role, tenant, desc in TESTS:
    cid = 'scm-test-mcp-' + suffix
    env = 'SCM_TEST_MCP_' + suffix.upper().replace('-', '_') + '_SECRET'
    c = copy.deepcopy(base)
    c.update(clientId=cid, name=cid, description='NON-PRODUCTION API test identity: ' + desc, secret='${' + env + '}')
    c['protocolMappers'] = [aud('scm-mcp-gateway')] + ([tenant_claim(tenant)] if tenant else [])
    clients.append(c)
    users.append({"username": "service-account-" + cid, "enabled": True, "serviceAccountClientId": cid, "realmRoles": [role]})
    secrets_needed.append(env)

for username, first, last, role in [('acme.ai.governor', 'Grace', 'Okafor', 'ai-governance-admin'),
                                    ('acme.ai.operator', 'Omar', 'Haddad', 'ai-agent-operator')]:
    users.append({"username": username, "enabled": True, "emailVerified": True, "firstName": first, "lastName": last,
                  "email": username + '@rollingstone.local', "realmRoles": [role],
                  "credentials": [{"type": "password", "value": "${SCM_DEMO_USER_PASSWORD}", "temporary": False}],
                  "requiredActions": [], "attributes": {"tenant_id": [ACME]}})

doc = {"realm": "rollingstone-scm", "ifResourceExists": "SKIP", "clients": clients, "users": users}
out = K + '/realm/rollingstone-scm-mcp-gateway-additions.json'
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
        f.write('\n# mcp-gateway (7117): Keycloak client secrets (generated)\n')
    for k in new:
        f.write(k + '=' + secrets.token_urlsafe(32) + '\n')
        added.append(k)
print(len(clients), 'clients,', len(users), 'users; secrets added to .env:', len(added), '(values not printed)')
