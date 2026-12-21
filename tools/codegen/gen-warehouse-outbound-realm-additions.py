"""Writes the Keycloak additions of warehouse-outbound-service (and its client secrets into infrastructure/.env, never printed).

Starting point: the order-management additions (same client shapes). Run from anywhere:
    python3 tools/codegen/gen-warehouse-outbound-realm-additions.py
then python3 infrastructure/keycloak/render-realm.py, then Partial import of
infrastructure/keycloak/generated/rollingstone-scm-warehouse-outbound-additions.json ("If a resource exists: Skip").
"""
import json, copy, os, secrets, re
ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), '..', '..'))
K = ROOT + '/infrastructure/keycloak'
om = json.load(open(K + '/realm/rollingstone-scm-order-management-additions.json'))
cl = {c['clientId']: c for c in om['clients']}
ACME = '7c9e6679-7425-40de-944b-e07fc1f90ae7'; GLX = '3f2b8e1a-5d4c-4b9a-8e7f-1a2b3c4d5e6f'
initech = cl['scm-test-om-initech-viewer']
INITECH = [m for m in initech['protocolMappers'] if m['protocolMapper'] == 'oidc-hardcoded-claim-mapper'][0]['config']['claim.value']

def aud(target):
    return {"name": "audience " + target, "protocol": "openid-connect", "protocolMapper": "oidc-audience-mapper", "consentRequired": False,
            "config": {"included.client.audience": target, "access.token.claim": "true", "id.token.claim": "false", "introspection.token.claim": "true"}}

svc = copy.deepcopy(cl['scm-order-management-service'])
svc.update(clientId='scm-warehouse-outbound-service', name='Warehouse Outbound Service', secret='${SCM_WAREHOUSE_OUTBOUND_SERVICE_CLIENT_SECRET}',
           description='Warehouse outbound service: audience of its API; its own identity (client credentials, role scm-integration) to check '
                       'facilities (enterprise) and staging locations (warehouse-config), read allocations and issue / release stock in inventory')
svc['protocolMappers'] = [aud('scm-enterprise-service'), aud('scm-warehouse-config-service'), aud('scm-inventory-service')]

web = copy.deepcopy(cl['scm-order-management-web'])
s = json.dumps(web).replace('17114', '17115').replace('7114', '7115').replace('scm-order-management-service', 'scm-warehouse-outbound-service')
web = json.loads(s)
web.update(clientId='scm-warehouse-outbound-web', name='Warehouse Outbound - Thymeleaf UI', secret='${SCM_WAREHOUSE_OUTBOUND_WEB_CLIENT_SECRET}',
           description='Confidential OIDC client for the warehouse outbound UI (authorization code + PKCE S256). 17115 is the spare port used for smoke tests.')

TESTS = [  # suffix, role, tenant, description
    ('platform-steward', 'mdm-data-steward', None, 'platform data steward (pick strategy template, no tenant)'),
    ('platform-approver', 'mdm-approver', None, 'platform approver (pick strategy template, no tenant)'),
    ('platform-admin', 'platform-admin', None, 'platform admin (template, tenants)'),
    ('platform-support', 'platform-support', None, 'platform support (reads every tenant)'),
    ('acme-admin', 'tenant-admin', ACME, 'ACME tenant admin (everything in ACME)'),
    ('acme-viewer', 'tenant-viewer', ACME, 'ACME viewer (read only)'),
    ('acme-steward', 'mdm-data-steward', ACME, 'ACME data steward (pick strategies)'),
    ('acme-approver', 'mdm-approver', ACME, 'ACME setup approver (pick strategies)'),
    ('acme-manager', 'warehouse-manager', ACME, 'ACME warehouse manager (setup, release, pick, ship, supervise)'),
    ('acme-supervisor', 'warehouse-supervisor', ACME, 'ACME warehouse supervisor (release, holds, assign work, resend)'),
    ('acme-associate', 'warehouse-associate', ACME, 'ACME warehouse associate (picks, hands off, ships)'),
    ('acme-associate2', 'warehouse-associate', ACME, 'ACME second associate (work assigned to someone else)'),
    ('globex-manager', 'warehouse-manager', GLX, 'GLOBEX warehouse manager (tenant isolation)'),
    ('initech-viewer', 'tenant-viewer', INITECH, 'INITECH viewer (tenant without outbound data)'),
]
base = cl['scm-test-om-acme-associate']
clients = [svc, web]
users = [{"username": "service-account-scm-warehouse-outbound-service", "enabled": True, "serviceAccountClientId": "scm-warehouse-outbound-service",
          "realmRoles": ["platform-support", "scm-integration"]}]
secrets_needed = ['SCM_WAREHOUSE_OUTBOUND_SERVICE_CLIENT_SECRET', 'SCM_WAREHOUSE_OUTBOUND_WEB_CLIENT_SECRET']
for suffix, role, tenant, desc in TESTS:
    cid = 'scm-test-wo-' + suffix
    env = 'SCM_TEST_WO_' + suffix.upper().replace('-', '_') + '_SECRET'
    c = copy.deepcopy(base)
    c.update(clientId=cid, name=cid, description='NON-PRODUCTION API test identity: ' + desc, secret='${' + env + '}')
    maps = [aud('scm-warehouse-outbound-service')]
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
# people: acme.associate, acme.supervisor and acme.manager already exist (inventory additions)
users.append(human('acme.picker2', 'Pat', 'Picker', 'warehouse-associate'))
doc = {"realm": "rollingstone-scm", "ifResourceExists": "SKIP", "clients": clients, "users": users}
out = K + '/realm/rollingstone-scm-warehouse-outbound-additions.json'
json.dump(doc, open(out, 'w'), indent=2, ensure_ascii=False); open(out, 'a').write('\n')

envp = ROOT + '/infrastructure/.env'
have = open(envp).read()
added = []
with open(envp, 'a') as f:
    if not have.endswith('\n'): f.write('\n')
    new = [k for k in secrets_needed if not re.search(r'^' + k + '=', have, re.M)]
    if new:
        f.write('\n# warehouse-outbound-service (7115): Keycloak client secrets (generated)\n')
    for k in new:
        f.write(k + '=' + secrets.token_urlsafe(32) + '\n'); added.append(k)
print(len(clients), 'clients,', len(users), 'users; secrets added to .env:', len(added), '(values not printed)')
