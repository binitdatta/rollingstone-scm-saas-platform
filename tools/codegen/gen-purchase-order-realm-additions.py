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
svc.update(clientId='scm-purchase-order-service', name='Purchase Order Service', secret='${SCM_PURCHASE_ORDER_SERVICE_CLIENT_SECRET}',
           description='Purchase order service: audience of its API, and its own identity when it calls reference-data-, enterprise-, item- and supplier-service (client credentials)')
svc['protocolMappers'] = [aud('scm-reference-service'), aud('scm-enterprise-service'), aud('scm-item-service'), aud('scm-supplier-service')]

web = copy.deepcopy(cl['scm-inventory-web'])
s = json.dumps(web).replace('17111', '17112').replace('7111', '7112').replace('scm-inventory-service', 'scm-purchase-order-service')
web = json.loads(s)
web.update(clientId='scm-purchase-order-web', name='Purchase Order - Thymeleaf UI', secret='${SCM_PURCHASE_ORDER_WEB_CLIENT_SECRET}',
           description='Confidential OIDC client for the purchase order UI (authorization code + PKCE S256). 17112 is the spare port used for smoke tests.')

TESTS = [  # suffix, role, tenant, description
    ('platform-steward', 'mdm-data-steward', None, 'platform data steward (order type template, no tenant)'),
    ('platform-approver', 'mdm-approver', None, 'platform approver (order type template, no tenant)'),
    ('platform-admin', 'platform-admin', None, 'platform admin (template, tenants)'),
    ('platform-support', 'platform-support', None, 'platform support (reads every tenant)'),
    ('acme-admin', 'tenant-admin', ACME, 'ACME tenant admin (everything in ACME)'),
    ('acme-viewer', 'tenant-viewer', ACME, 'ACME viewer (read only)'),
    ('acme-steward', 'mdm-data-steward', ACME, 'ACME data steward (order types)'),
    ('acme-approver', 'mdm-approver', ACME, 'ACME setup approver (order types)'),
    ('acme-buyer', 'procurement-buyer', ACME, 'ACME buyer (create, submit, issue; approve stage 1 of others)'),
    ('acme-buyer2', 'procurement-buyer', ACME, 'ACME second buyer (four-eyes partner)'),
    ('acme-manager', 'procurement-manager', ACME, 'ACME procurement manager (stage 2, cancellations, order types)'),
    ('acme-manager2', 'procurement-manager', ACME, 'ACME second procurement manager (stage 2 after another manager)'),
    ('acme-finance', 'finance-analyst', ACME, 'ACME finance analyst (holds)'),
    ('acme-receiver', 'warehouse-associate', ACME, 'ACME warehouse associate (receipts)'),
    ('globex-buyer', 'procurement-buyer', GLX, 'GLOBEX buyer (tenant isolation)'),
    ('initech-viewer', 'tenant-viewer', INITECH, 'INITECH viewer (tenant without purchasing data)'),
]
base = cl['scm-test-inventory-acme-associate']
clients = [svc, web]
users = [{"username": "service-account-scm-purchase-order-service", "enabled": True, "serviceAccountClientId": "scm-purchase-order-service",
          "realmRoles": ["platform-support"]}]
secrets_needed = ['SCM_PURCHASE_ORDER_SERVICE_CLIENT_SECRET', 'SCM_PURCHASE_ORDER_WEB_CLIENT_SECRET']
for suffix, role, tenant, desc in TESTS:
    cid = 'scm-test-po-' + suffix
    env = 'SCM_TEST_PO_' + suffix.upper().replace('-', '_') + '_SECRET'
    c = copy.deepcopy(base)
    c.update(clientId=cid, name=cid, description='NON-PRODUCTION API test identity: ' + desc, secret='${' + env + '}')
    maps = [aud('scm-purchase-order-service')]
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
users += [human('acme.buyer', 'Bianca', 'Okafor', 'procurement-buyer'), human('acme.buyer2', 'Daniel', 'Reyes', 'procurement-buyer'),
          human('acme.procurement', 'Priya', 'Nair', 'procurement-manager'), human('acme.procurement2', 'Tomasz', 'Kowalski', 'procurement-manager'),
          human('acme.finance', 'Grace', 'Liu', 'finance-analyst')]
doc = {"realm": "rollingstone-scm", "ifResourceExists": "SKIP", "clients": clients, "users": users}
out = K + '/realm/rollingstone-scm-purchase-order-additions.json'
json.dump(doc, open(out, 'w'), indent=2, ensure_ascii=False); open(out, 'a').write('\n')

envp = ROOT + '/infrastructure/.env'
have = open(envp).read()
added = []
with open(envp, 'a') as f:
    if not have.endswith('\n'): f.write('\n')
    new = [k for k in secrets_needed if not re.search(r'^' + k + '=', have, re.M)]
    if new:
        f.write('\n# purchase-order-service (7112): Keycloak client secrets (generated)\n')
    for k in new:
        f.write(k + '=' + secrets.token_urlsafe(32) + '\n'); added.append(k)
print(len(clients), 'clients,', len(users), 'users; secrets added to .env:', len(added), '(values not printed)')
