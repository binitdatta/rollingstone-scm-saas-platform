"""Writes the Keycloak additions of shipping-service (and its client secrets into infrastructure/.env, never printed).

Starting point: the warehouse-outbound additions (same client shapes). Run from anywhere:
    python3 tools/codegen/gen-shipping-realm-additions.py
then python3 infrastructure/keycloak/render-realm.py, then Partial import of
infrastructure/keycloak/generated/rollingstone-scm-shipping-additions.json ("If a resource exists: Skip").
The people (acme.associate, acme.supervisor, acme.manager, acme.viewer, platform.support) already exist.
"""
import json, copy, os, secrets, re
ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), '..', '..'))
K = ROOT + '/infrastructure/keycloak'
wo = json.load(open(K + '/realm/rollingstone-scm-warehouse-outbound-additions.json'))
cl = {c['clientId']: c for c in wo['clients']}
ACME = '7c9e6679-7425-40de-944b-e07fc1f90ae7'; GLX = '3f2b8e1a-5d4c-4b9a-8e7f-1a2b3c4d5e6f'
initech = cl['scm-test-wo-initech-viewer']
INITECH = [m for m in initech['protocolMappers'] if m['protocolMapper'] == 'oidc-hardcoded-claim-mapper'][0]['config']['claim.value']

def aud(target):
    return {"name": "audience " + target, "protocol": "openid-connect", "protocolMapper": "oidc-audience-mapper", "consentRequired": False,
            "config": {"included.client.audience": target, "access.token.claim": "true", "id.token.claim": "false", "introspection.token.claim": "true"}}

svc = copy.deepcopy(cl['scm-warehouse-outbound-service'])
svc.update(clientId='scm-shipping-service', name='Shipping Service', secret='${SCM_SHIPPING_SERVICE_CLIENT_SECRET}',
           description='Shipping service: audience of its API; its own identity (client credentials, roles platform-support + scm-integration) '
                       'to read carriers and their services in carrier-master')
svc['protocolMappers'] = [aud('scm-carrier-master-service')]

web = copy.deepcopy(cl['scm-warehouse-outbound-web'])
s = json.dumps(web).replace('17115', '17116').replace('7115', '7116').replace('scm-warehouse-outbound-service', 'scm-shipping-service')
web = json.loads(s)
web.update(clientId='scm-shipping-web', name='Shipping - Thymeleaf UI', secret='${SCM_SHIPPING_WEB_CLIENT_SECRET}',
           description='Confidential OIDC client for the shipping UI (authorization code + PKCE S256). 17116 is the spare port used for smoke tests.')

TESTS = [  # suffix, role, tenant, description
    ('platform-support', 'platform-support', None, 'platform support (reads every tenant)'),
    ('platform-admin', 'platform-admin', None, 'platform admin (no tenant: reads, no shipping work)'),
    ('acme-admin', 'tenant-admin', ACME, 'ACME tenant admin (everything in ACME)'),
    ('acme-viewer', 'tenant-viewer', ACME, 'ACME viewer (read only)'),
    ('acme-manager', 'warehouse-manager', ACME, 'ACME warehouse manager (ship, supervise)'),
    ('acme-supervisor', 'warehouse-supervisor', ACME, 'ACME warehouse supervisor (void, resolve, close manifests)'),
    ('acme-associate', 'warehouse-associate', ACME, 'ACME warehouse associate (carrier, weigh, book, manifest)'),
    ('acme-orders', 'order-manager', ACME, 'ACME order manager (no shipping role)'),
    ('globex-manager', 'warehouse-manager', GLX, 'GLOBEX warehouse manager (tenant isolation)'),
    ('initech-viewer', 'tenant-viewer', INITECH, 'INITECH viewer (tenant without shipping data)'),
]
base = cl['scm-test-wo-acme-associate']
clients = [svc, web]
users = [{"username": "service-account-scm-shipping-service", "enabled": True, "serviceAccountClientId": "scm-shipping-service",
          "realmRoles": ["platform-support", "scm-integration"]}]
secrets_needed = ['SCM_SHIPPING_SERVICE_CLIENT_SECRET', 'SCM_SHIPPING_WEB_CLIENT_SECRET']
for suffix, role, tenant, desc in TESTS:
    cid = 'scm-test-ship-' + suffix
    env = 'SCM_TEST_SHIP_' + suffix.upper().replace('-', '_') + '_SECRET'
    c = copy.deepcopy(base)
    c.update(clientId=cid, name=cid, description='NON-PRODUCTION API test identity: ' + desc, secret='${' + env + '}')
    maps = [aud('scm-shipping-service')]
    if tenant:
        m = copy.deepcopy([x for x in base['protocolMappers'] if x['protocolMapper'] == 'oidc-hardcoded-claim-mapper'][0])
        m['config']['claim.value'] = tenant
        maps.append(m)
    c['protocolMappers'] = maps
    clients.append(c)
    users.append({"username": "service-account-" + cid, "enabled": True, "serviceAccountClientId": cid, "realmRoles": [role]})
    secrets_needed.append(env)

doc = {"realm": "rollingstone-scm", "ifResourceExists": "SKIP", "clients": clients, "users": users}
out = K + '/realm/rollingstone-scm-shipping-additions.json'
json.dump(doc, open(out, 'w'), indent=2, ensure_ascii=False); open(out, 'a').write('\n')

envp = ROOT + '/infrastructure/.env'
have = open(envp).read()
added = []
with open(envp, 'a') as f:
    if not have.endswith('\n'): f.write('\n')
    new = [k for k in secrets_needed if not re.search(r'^' + k + '=', have, re.M)]
    if new:
        f.write('\n# shipping-service (7116): Keycloak client secrets (generated)\n')
    for k in new:
        f.write(k + '=' + secrets.token_urlsafe(32) + '\n'); added.append(k)
print(len(clients), 'clients,', len(users), 'users; secrets added to .env:', len(added), '(values not printed)')
