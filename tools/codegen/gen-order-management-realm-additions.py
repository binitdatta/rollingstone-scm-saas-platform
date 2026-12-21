"""Writes the Keycloak additions of order-management-service (and its client secrets into infrastructure/.env, never printed).

Starting point: the inventory additions (same client shapes). Run from anywhere:
    python3 tools/codegen/gen-order-management-realm-additions.py
then python3 infrastructure/keycloak/render-realm.py, then Partial import of
infrastructure/keycloak/generated/rollingstone-scm-order-management-additions.json ("If a resource exists: Skip").
"""
import json, copy, os, secrets, re
ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), '..', '..'))
K = ROOT + '/infrastructure/keycloak'
inv = json.load(open(K + '/realm/rollingstone-scm-inventory-additions.json'))
cl = {c['clientId']: c for c in inv['clients']}
ACME = '7c9e6679-7425-40de-944b-e07fc1f90ae7'; GLX = '3f2b8e1a-5d4c-4b9a-8e7f-1a2b3c4d5e6f'
initech = [c for c in inv['clients'] if c['clientId'] == 'scm-test-inventory-initech-viewer'][0]
INITECH = [m for m in initech['protocolMappers'] if m['protocolMapper'] == 'oidc-hardcoded-claim-mapper'][0]['config']['claim.value']

def aud(target):
    return {"name": "audience " + target, "protocol": "openid-connect", "protocolMapper": "oidc-audience-mapper", "consentRequired": False,
            "config": {"included.client.audience": target, "access.token.claim": "true", "id.token.claim": "false", "introspection.token.claim": "true"}}

svc = copy.deepcopy(cl['scm-inventory-service'])
svc.update(clientId='scm-order-management-service', name='Order Management Service', secret='${SCM_ORDER_MANAGEMENT_SERVICE_CLIENT_SECRET}',
           description='Order management service: audience of its API; its own identity (client credentials, role scm-integration) to read '
                       'reference, enterprise, item and customer-master data and to reserve, release and issue stock in inventory')
svc['protocolMappers'] = [aud('scm-reference-service'), aud('scm-enterprise-service'), aud('scm-item-service'),
                          aud('scm-customer-master-service'), aud('scm-inventory-service')]

web = copy.deepcopy(cl['scm-inventory-web'])
s = json.dumps(web).replace('17111', '17114').replace('7111', '7114').replace('scm-inventory-service', 'scm-order-management-service')
web = json.loads(s)
web.update(clientId='scm-order-management-web', name='Order Management - Thymeleaf UI', secret='${SCM_ORDER_MANAGEMENT_WEB_CLIENT_SECRET}',
           description='Confidential OIDC client for the order management UI (authorization code + PKCE S256). 17114 is the spare port used for smoke tests.')

TESTS = [  # suffix, role, tenant, description
    ('platform-steward', 'mdm-data-steward', None, 'platform data steward (sales channel template, no tenant)'),
    ('platform-approver', 'mdm-approver', None, 'platform approver (sales channel template, no tenant)'),
    ('platform-admin', 'platform-admin', None, 'platform admin (template, tenants)'),
    ('platform-support', 'platform-support', None, 'platform support (reads every tenant)'),
    ('acme-admin', 'tenant-admin', ACME, 'ACME tenant admin (everything in ACME)'),
    ('acme-viewer', 'tenant-viewer', ACME, 'ACME viewer (read only)'),
    ('acme-steward', 'mdm-data-steward', ACME, 'ACME data steward (sales channels)'),
    ('acme-approver', 'mdm-approver', ACME, 'ACME setup approver (sales channels)'),
    ('acme-agent', 'customer-service-agent', ACME, 'ACME customer service agent (takes orders)'),
    ('acme-orders', 'order-manager', ACME, 'ACME order manager (place, release, cancel, holds, resend)'),
    ('acme-orders2', 'order-manager', ACME, 'ACME second order manager (four-eyes on sales channels)'),
    ('acme-finance', 'finance-analyst', ACME, 'ACME finance analyst (holds only)'),
    ('acme-associate', 'warehouse-associate', ACME, 'ACME warehouse associate (confirms shipments)'),
    ('globex-orders', 'order-manager', GLX, 'GLOBEX order manager (tenant isolation)'),
    ('initech-viewer', 'tenant-viewer', INITECH, 'INITECH viewer (tenant without order data)'),
]
base = cl['scm-test-inventory-acme-associate']
clients = [svc, web]
users = [{"username": "service-account-scm-order-management-service", "enabled": True, "serviceAccountClientId": "scm-order-management-service",
          "realmRoles": ["platform-support", "scm-integration"]}]
secrets_needed = ['SCM_ORDER_MANAGEMENT_SERVICE_CLIENT_SECRET', 'SCM_ORDER_MANAGEMENT_WEB_CLIENT_SECRET']
for suffix, role, tenant, desc in TESTS:
    cid = 'scm-test-om-' + suffix
    env = 'SCM_TEST_OM_' + suffix.upper().replace('-', '_') + '_SECRET'
    c = copy.deepcopy(base)
    c.update(clientId=cid, name=cid, description='NON-PRODUCTION API test identity: ' + desc, secret='${' + env + '}')
    maps = [aud('scm-order-management-service')]
    if tenant:
        m = copy.deepcopy([x for x in base['protocolMappers'] if x['protocolMapper'] == 'oidc-hardcoded-claim-mapper'][0])
        m['config']['claim.value'] = tenant
        maps.append(m)
    c['protocolMappers'] = maps
    clients.append(c)
    users.append({"username": "service-account-" + cid, "enabled": True, "serviceAccountClientId": cid, "realmRoles": [role]})
    secrets_needed.append(env)

def human(username, first, last, role):
    return {"username": username, "enabled": True, "emailVerified": True, "firstName": first, "lastName": last,
            "email": username + "@rollingstone.local", "realmRoles": [role],
            "credentials": [{"type": "password", "value": "${SCM_DEMO_USER_PASSWORD}", "temporary": False}],
            "requiredActions": [], "attributes": {"tenant_id": [ACME]}}
# people: acme.orders (order-manager), acme.finance and acme.associate already exist (inventory, purchase-order additions)
users.append(human('acme.agent', 'Avery', 'Agent', 'customer-service-agent'))
doc = {"realm": "rollingstone-scm", "ifResourceExists": "SKIP", "clients": clients, "users": users}
out = K + '/realm/rollingstone-scm-order-management-additions.json'
json.dump(doc, open(out, 'w'), indent=2, ensure_ascii=False); open(out, 'a').write('\n')

envp = ROOT + '/infrastructure/.env'
have = open(envp).read()
added = []
with open(envp, 'a') as f:
    if not have.endswith('\n'): f.write('\n')
    new = [k for k in secrets_needed if not re.search(r'^' + k + '=', have, re.M)]
    if new:
        f.write('\n# order-management-service (7114): Keycloak client secrets (generated)\n')
    for k in new:
        f.write(k + '=' + secrets.token_urlsafe(32) + '\n'); added.append(k)
print(len(clients), 'clients,', len(users), 'users; secrets added to .env:', len(added), '(values not printed)')
