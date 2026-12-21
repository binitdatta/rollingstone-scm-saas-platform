"""Adds the trusted-service path (scm-integration) to one signed-off service. args: service-dir package perm ops(comma)"""
import sys, os
svc, pkg, perm, ops = sys.argv[1], sys.argv[2], sys.argv[3], sys.argv[4].split(',')
B = f"{svc}/src/main/java/com/rollingstone/scm/{pkg}"
P = f"com.rollingstone.scm.{pkg}"
def patch(path, pairs):
    s = open(path).read()
    for a, b in pairs:
        assert s.count(a) >= 1, (path, a[:80])
        s = s.replace(a, b, 1)
    open(path, 'w').write(s)

patch(f"{B}/common/security/Roles.java", [('    public static final String TENANT_VIEWER = "TENANT_VIEWER";\n',
 '    public static final String TENANT_VIEWER = "TENANT_VIEWER";\n'
 '    /** A trusted service account (no tenant) that records receipts for the tenant it names; see TenantContext. */\n'
 '    public static final String SCM_INTEGRATION = "SCM_INTEGRATION";\n')])

# The trusted service writes (receipts, moves): without it in WRITERS the security filter refuses its POSTs before
# TenantContext sees them. Found by the inbound newman run 2026-12-19.
import re
rp = f"{B}/common/security/Roles.java"
s = open(rp).read()
s, n = re.subn(r'(public static final String\[\] WRITERS = \{[^}]*?)\};',
               r'\1,\n            SCM_INTEGRATION};   // the trusted service path: TenantContext allows it only the listed receipt operations',
               s, count=1)
assert n == 1, "WRITERS not found in " + rp
open(rp, 'w').write(s)

patch(f"{B}/common/security/Actor.java", [('    /** True when this actor wrote',
 '    /** A trusted service (inbound-service): no tenant, a service account with scm-integration. */\n'
 '    public boolean isIntegration() {\n'
 '        return tenantId == null && actorType == ActorType.SERVICE && hasRole(Roles.SCM_INTEGRATION);\n'
 '    }\n\n'
 '    /** True when this actor wrote')])

patch(f"{B}/common/security/CurrentActor.java", [
 # Integration clients have no profile scope, hence no preferred_username "service-account-...": recognise them by
 # client_id (only in service-account tokens). Found by the inbound newman run 2026-12-19.
 ('        boolean serviceAccount = username != null && username.startsWith("service-account-");',
  '        // Keycloak puts client_id only into service-account tokens (scope service_account); the trusted integration\n'
  '        // clients carry no profile scope, so they have no preferred_username to recognise them by\n'
  '        boolean integration = claims.containsKey("client_id") && claims.get("tenant_id") == null && roles.contains(Roles.SCM_INTEGRATION);\n'
  '        boolean serviceAccount = username != null && username.startsWith("service-account-") || integration;'),
 ('        return new Actor(issuer, subject, display, clientId, type, roles, str(claims.get("tenant_id")));',
  '        String tenantId = str(claims.get("tenant_id"));\n'
  '        if (type == Actor.ActorType.SERVICE && tenantId == null && roles.contains(Roles.SCM_INTEGRATION)) {\n'
  '            String who = onBehalfOf();\n'
  '            if (who != null) {\n'
  '                display = display + " for " + who; // audit: which person the trusted service acted for\n'
  '            }\n'
  '        }\n'
  '        return new Actor(issuer, subject, display, clientId, type, roles, tenantId);'),
 ('    private static String str(Object o) {',
  '    /** Header a trusted service sends with the person it acts for (their audit name); ignored for everyone else. */\n'
  '    public static final String ON_BEHALF_OF = "X-On-Behalf-Of";\n\n'
  '    private static String onBehalfOf() {\n'
  '        if (!(org.springframework.web.context.request.RequestContextHolder.getRequestAttributes()\n'
  '                instanceof org.springframework.web.context.request.ServletRequestAttributes sra)) {\n'
  '            return null;\n'
  '        }\n'
  '        String v = sra.getRequest().getHeader(ON_BEHALF_OF);\n'
  '        if (v == null || v.isBlank()) {\n'
  '            return null;\n'
  '        }\n'
  '        v = v.replaceAll("\\\\p{Cntrl}", "").trim();\n'
  '        return v.length() > 100 ? v.substring(0, 100) : v;\n'
  '    }\n\n'
  '    private static String str(Object o) {')])

opsj = ", ".join('"%s"' % o for o in ops)
tc = f"{B}/tenant/TenantContext.java"
patch(tc, [
 ('    public Scope operate(String requestedTenant, Permission permission) {\n        Actor a = currentActor.get();',
  '    public Scope operate(String requestedTenant, Permission permission) {\n        return operate(requestedTenant, permission, null);\n    }\n\n'
  '    /**\n     * As {@link #operate(String, Permission)}, naming the command. A trusted service ({@link Actor#isIntegration()})\n'
  '     * may run only the commands in {@link #INTEGRATION_OPERATIONS}, in the tenant it names with {@value #HEADER}.\n     */\n'
  '    public Scope operate(String requestedTenant, Permission permission, String operation) {\n        Actor a = currentActor.get();'),
 ('        requireTenantUser(a);\n        if (!permission.allows(a)) {\n            throw new ApiException.Forbidden(permission.name() + "_ROLE_REQUIRED", "This needs " + permission.roleNames());\n        }\n        if (scope.status()',
  '        if (a.isIntegration()) {\n            requireIntegrationOperation(permission, operation);\n        } else {\n'
  '            requireTenantUser(a);\n            if (!permission.allows(a)) {\n'
  '                throw new ApiException.Forbidden(permission.name() + "_ROLE_REQUIRED", "This needs " + permission.roleNames());\n            }\n        }\n        if (scope.status()'),
 ('    private static void requireTenantUser(Actor a) {',
  f'    /** What the trusted service (inbound-service) may do inside a tenant: record receipts, nothing else. */\n'
  f'    static final java.util.Set<Permission> INTEGRATION_PERMISSIONS = java.util.EnumSet.of(Permission.{perm});\n'
  f'    /** Command names; one ending in ":" is a prefix (the command carries the record number). */\n'
  f'    static final java.util.List<String> INTEGRATION_OPERATIONS = java.util.List.of({opsj});\n\n'
  '    private static void requireIntegrationOperation(Permission permission, String operation) {\n'
  '        boolean allowed = operation != null && INTEGRATION_PERMISSIONS.contains(permission)\n'
  '                && INTEGRATION_OPERATIONS.stream().anyMatch(o -> o.endsWith(":") ? operation.startsWith(o) : operation.equals(o));\n'
  '        if (!allowed) {\n'
  '            throw new ApiException.Forbidden("INTEGRATION_NOT_ALLOWED",\n'
  f'                    "A trusted service account may only run " + INTEGRATION_OPERATIONS + " here; everything else needs a tenant user");\n'
  '        }\n    }\n\n'
  '    private static void requireTenantUser(Actor a) {'),
 ('if (!TenantRegistry.PLATFORM.equals(tenantId) && !a.isPlatformStaff()) {',
  'if (!TenantRegistry.PLATFORM.equals(tenantId) && !a.isPlatformStaff() && !a.isIntegration()) {')])

cr = f"{B}/engine/CommandRunner.java"
s = open(cr).read()
assert s.count("tenants.operate(tenant, permission);") == 3, s.count("tenants.operate(tenant, permission);")
s = s.replace("tenants.operate(tenant, permission);", "tenants.operate(tenant, permission, operation);", 2)
open(cr, 'w').write(s)

t = f"{svc}/src/test/java/com/rollingstone/scm/{pkg}/tenant/TenantContextTest.java"
s = open(t).read().rstrip()
assert s.endswith("}")
okop = ops[0]
s = s[:-1] + f'''
    @Test
    void theTrustedServiceMayOnlyRecordReceiptsInTheTenantItNames() {{
        when(current.get()).thenReturn(new Actor("iss", "svc-1", "service-account-scm-inbound-service", "scm-inbound-service",
                Actor.ActorType.SERVICE, java.util.Set.of("SCM_INTEGRATION", "PLATFORM_SUPPORT"), null));
        assertThat(code(() -> tenants.operate(ACME, {P}.common.security.Permission.{perm}, "{okop}"))).isEqualTo("OK");
        assertThat(code(() -> tenants.operate(ACME, {P}.common.security.Permission.{perm}, "something-else"))).isEqualTo("INTEGRATION_NOT_ALLOWED");
        assertThat(code(() -> tenants.operate(ACME, {P}.common.security.Permission.{perm}))).isEqualTo("INTEGRATION_NOT_ALLOWED");
        assertThat(code(() -> tenants.operate(GLOBEX, {P}.common.security.Permission.{perm}, "{okop}"))).isNotEqualTo("OK");
        assertThat(code(() -> tenants.write(ACME))).isEqualTo("TENANT_DATA_OWNED_BY_TENANT");
        // a service account without scm-integration is still refused
        when(current.get()).thenReturn(new Actor("iss", "svc-2", "service-account-other", "other",
                Actor.ActorType.SERVICE, java.util.Set.of("PLATFORM_SUPPORT"), null));
        assertThat(code(() -> tenants.operate(ACME, {P}.common.security.Permission.{perm}, "{okop}"))).isEqualTo("TENANT_DATA_OWNED_BY_TENANT");
    }}
}}
'''
open(t, 'w').write(s)
print("patched", svc)
