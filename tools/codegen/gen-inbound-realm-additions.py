"""Writes the Keycloak additions of inbound-service (and its client secrets into infrastructure/.env, never printed)."""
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
svc.update(clientId='scm-inbound-service', name='Inbound Service', secret='${SCM_INBOUND_SERVICE_CLIENT_SECRET}',
           description='Inbound service: audience of its API; its own identity (client credentials, role scm-integration) to read enterprise, warehouse-config and purchase-order and to record receipts and putaway moves')
svc['protocolMappers'] = [aud('scm-enterprise-service'), aud('scm-warehouse-config-service'), aud('scm-inventory-service'), aud('scm-purchase-order-service')]

web = copy.deepcopy(cl['scm-inventory-web'])
s = json.dumps(web).replace('17111', '17113').replace('7111', '7113').replace('scm-inventory-service', 'scm-inbound-service')
web = json.loads(s)
web.update(clientId='scm-inbound-web', name='Inbound - Thymeleaf UI', secret='${SCM_INBOUND_WEB_CLIENT_SECRET}',
           description='Confidential OIDC client for the inbound UI (authorization code + PKCE S256). 17113 is the spare port used for smoke tests.')

TESTS = [  # suffix, role, tenant, description
    ('platform-steward', 'mdm-data-steward', None, 'platform data steward (inbound order type template, no tenant)'),
    ('platform-approver', 'mdm-approver', None, 'platform approver (inbound order type template, no tenant)'),
    ('platform-admin', 'platform-admin', None, 'platform admin (template, tenants)'),
    ('platform-support', 'platform-support', None, 'platform support (reads every tenant)'),
    ('acme-admin', 'tenant-admin', ACME, 'ACME tenant admin (everything in ACME)'),
    ('acme-viewer', 'tenant-viewer', ACME, 'ACME viewer (read only)'),
    ('acme-steward', 'mdm-data-steward', ACME, 'ACME data steward (inbound order types)'),
    ('acme-approver', 'mdm-approver', ACME, 'ACME setup approver (inbound order types)'),
    ('acme-buyer', 'procurement-buyer', ACME, 'ACME buyer (keys ASNs for suppliers)'),
    ('acme-associate', 'warehouse-associate', ACME, 'ACME warehouse associate (receipts, putaway)'),
    ('acme-associate2', 'warehouse-associate', ACME, 'ACME second warehouse associate'),
    ('acme-supervisor', 'warehouse-supervisor', ACME, 'ACME warehouse supervisor (close, cancel, resend, discrepancies, ASNs)'),
    ('acme-manager', 'warehouse-manager', ACME, 'ACME warehouse manager (inbound order types)'),
    ('acme-controller', 'inventory-controller', ACME, 'ACME inventory controller (receive, supervise; no putaway)'),
    ('globex-associate', 'warehouse-associate', GLX, 'GLOBEX warehouse associate (tenant isolation)'),
    ('initech-viewer', 'tenant-viewer', INITECH, 'INITECH viewer (tenant without receiving data)'),
]
base = cl['scm-test-inventory-acme-associate']
clients = [svc, web]
users = [{"username": "service-account-scm-inbound-service", "enabled": True, "serviceAccountClientId": "scm-inbound-service",
          "realmRoles": ["platform-support", "scm-integration"]}]
secrets_needed = ['SCM_INBOUND_SERVICE_CLIENT_SECRET', 'SCM_INBOUND_WEB_CLIENT_SECRET']
for suffix, role, tenant, desc in TESTS:
    cid = 'scm-test-inb-' + suffix
    env = 'SCM_TEST_INB_' + suffix.upper().replace('-', '_') + '_SECRET'
    c = copy.deepcopy(base)
    c.update(clientId=cid, name=cid, description='NON-PRODUCTION API test identity: ' + desc, secret='${' + env + '}')
    maps = [aud('scm-inbound-service')]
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
# people: acme.associate, acme.supervisor, acme.manager and acme.buyer already exist (inventory, purchase-order additions)
roles = {"realm": [{"name": "scm-integration", "description": "Trusted service account (inbound-service): may record receipts and putaway moves in "
                    "inventory- and purchase-order-service for the tenant it names (X-Tenant-Id), nothing else. Never give it to a person."}]}
doc = {"realm": "rollingstone-scm", "ifResourceExists": "SKIP", "roles": roles, "clients": clients, "users": users}
out = K + '/realm/rollingstone-scm-inbound-additions.json'
json.dump(doc, open(out, 'w'), indent=2, ensure_ascii=False); open(out, 'a').write('\n')

envp = ROOT + '/infrastructure/.env'
have = open(envp).read()
added = []
with open(envp, 'a') as f:
    if not have.endswith('\n'): f.write('\n')
    new = [k for k in secrets_needed if not re.search(r'^' + k + '=', have, re.M)]
    if new:
        f.write('\n# inbound-service (7113): Keycloak client secrets (generated)\n')
    for k in new:
        f.write(k + '=' + secrets.token_urlsafe(32) + '\n'); added.append(k)
print(len(clients), 'clients,', len(users), 'users; secrets added to .env:', len(added), '(values not printed)')
