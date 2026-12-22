"""Writes the Keycloak additions of approval-inbox (and its client secrets into infrastructure/.env, never printed).

Run from anywhere:
    python3 tools/codegen/gen-approval-inbox-realm-additions.py
then python3 infrastructure/keycloak/render-realm.py, then Partial import of
infrastructure/keycloak/generated/rollingstone-scm-approval-inbox-additions.json ("If a resource exists: Skip").

What it adds:
  scm-approval-inbox        the inbox itself: audience of its REST API and of its UI's tokens, and the *requester* of Keycloak
                            standard token exchange (v2). When a person's approval completes a request, the inbox exchanges
                            that person's own token for one whose audience is the service that carries the action out
                            (purchase-order, inventory or order-management): the service sees the approver as the caller and
                            applies its own role checks to them.
  scm-approval-inbox-web    OIDC client of the inbox UI (its tokens name the audience scm-approval-inbox, so they can be
                            exchanged).
  scm-test-hitl-*           NON-PRODUCTION API test identities. Like people, they carry tenant_id as a user attribute (not a
                            hardcoded claim: the exchanged token is built from the inbox's client scopes, and scm-claims
                            copies the attribute) and get a session with their client-credentials token
                            (client_credentials.use_refresh_token), which token exchange needs for the subject token.
The demo people who approve already exist: acme.buyer / acme.buyer2 (procurement-buyer), acme.procurement /
acme.procurement2 (procurement-manager), acme.controller (inventory-controller), acme.manager (warehouse-manager),
acme.orders (order-manager), acme.finance (finance-analyst); acme.ai.governor (ai-governance-admin) edits policies.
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


inbox = {
    "clientId": "scm-approval-inbox", "name": "Approval inbox",
    "description": "Approval inbox: audience of /api/v1 and of the UI's tokens; requester client of standard token exchange (approver's "
                   "token -> token for purchase-order, inventory or order-management, one audience at a time)",
    "enabled": True, "protocol": "openid-connect", "publicClient": False, "clientAuthenticatorType": "client-secret",
    "secret": "${SCM_APPROVAL_INBOX_CLIENT_SECRET}",
    "standardFlowEnabled": False, "implicitFlowEnabled": False, "directAccessGrantsEnabled": False, "serviceAccountsEnabled": False,
    "frontchannelLogout": False, "fullScopeAllowed": True,
    "attributes": {"standard.token.exchange.enabled": "true", "access.token.lifespan": "300"},
    "protocolMappers": [aud('scm-inventory-service'), aud('scm-order-management-service'), aud('scm-purchase-order-service')],
    # profile: the exchanged token is built from this client's scopes, and the domain services name the actor by
    # name / preferred_username. Without it they would record "scm-approval-inbox (<subject>)" instead of the approver.
    "defaultClientScopes": ["basic", "acr", "profile", "scm-claims"], "optionalClientScopes": [],
}

web = copy.deepcopy(cl['scm-shipping-web'])
web = json.loads(json.dumps(web).replace('17116', '17118').replace('7116', '7118').replace('scm-shipping-service', 'scm-approval-inbox'))
web.update(clientId='scm-approval-inbox-web', name='Approval inbox - UI', secret='${SCM_APPROVAL_INBOX_WEB_CLIENT_SECRET}',
           description='Confidential OIDC client for the approval inbox UI (authorization code + PKCE S256). 17118 is the spare port used for smoke tests.')
assert any(m.get('config', {}).get('included.client.audience') == 'scm-approval-inbox' for m in web.get('protocolMappers', [])), \
    'the web client must put scm-approval-inbox in the audience'

TESTS = [  # suffix, roles, tenant, description
    ('platform-admin', ['platform-admin'], None, 'platform admin (every tenant, X-Tenant-Id)'),
    ('platform-support', ['platform-support'], None, 'platform support (reads every tenant, X-Tenant-Id)'),
    ('acme-buyer', ['procurement-buyer'], ACME, 'ACME buyer: approves purchase orders (stage 1)'),
    ('acme-buyer2', ['procurement-buyer'], ACME, 'ACME second buyer (quorum of two)'),
    ('acme-procurement', ['procurement-manager'], ACME, 'ACME procurement manager: approves large purchase orders (stage 2)'),
    ('acme-controller', ['inventory-controller'], ACME, 'ACME inventory controller: approves adjustments'),
    ('acme-manager', ['warehouse-manager'], ACME, 'ACME warehouse manager: approves large adjustments (stage 2)'),
    ('acme-orders', ['order-manager'], ACME, 'ACME order manager: approves order holds'),
    ('acme-governor', ['ai-governance-admin'], ACME, 'ACME AI governance admin (policies)'),
    ('acme-viewer', ['tenant-viewer'], ACME, 'ACME viewer (read only)'),
    ('acme-warehouse-associate', ['warehouse-associate'], ACME, 'ACME warehouse associate (no inbox role: 403)'),
    ('globex-buyer', ['procurement-buyer'], GLX, 'GLOBEX buyer (tenant isolation)'),
]

base = cl['scm-test-ship-acme-associate']
clients = [inbox, web]
users = []
secrets_needed = ['SCM_APPROVAL_INBOX_CLIENT_SECRET', 'SCM_APPROVAL_INBOX_WEB_CLIENT_SECRET']
for suffix, roles, tenant, desc in TESTS:
    cid = 'scm-test-hitl-' + suffix
    env = 'SCM_TEST_HITL_' + suffix.upper().replace('-', '_') + '_SECRET'
    c = copy.deepcopy(base)
    c.update(clientId=cid, name=cid, description='NON-PRODUCTION API test identity: ' + desc, secret='${' + env + '}')
    c['attributes'] = {"access.token.lifespan": "300", "client_credentials.use_refresh_token": "true"}
    c['protocolMappers'] = [aud('scm-approval-inbox')]
    clients.append(c)
    u = {"username": "service-account-" + cid, "enabled": True, "serviceAccountClientId": cid, "realmRoles": roles}
    if tenant:
        u["attributes"] = {"tenant_id": [tenant]}
    users.append(u)
    secrets_needed.append(env)

doc = {"realm": "rollingstone-scm", "ifResourceExists": "SKIP", "clients": clients, "users": users}
out = K + '/realm/rollingstone-scm-approval-inbox-additions.json'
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
        f.write('\n# approval-inbox (7118): Keycloak client secrets (generated)\n')
    for k in new:
        f.write(k + '=' + secrets.token_urlsafe(32) + '\n')
        added.append(k)
print(len(clients), 'clients,', len(users), 'users; secrets added to .env:', len(added), '(values not printed)')
