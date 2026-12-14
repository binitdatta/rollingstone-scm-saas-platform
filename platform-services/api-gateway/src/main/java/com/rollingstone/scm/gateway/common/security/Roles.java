package com.rollingstone.scm.gateway.common.security;

import java.util.Collection;
import java.util.List;
import java.util.Locale;

import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

/**
 * Keycloak realm roles for managing the gateway, and the SpEL used in {@code @PreAuthorize}.
 * A role such as {@code integration-admin} becomes the Spring authority {@code ROLE_INTEGRATION_ADMIN}.
 *
 * <table>
 *   <caption>Who may manage the gateway (P = every tenant, T = own tenant only)</caption>
 *   <tr><th>Capability</th><th>platform-admin</th><th>integration-admin</th><th>security-admin</th><th>platform-support</th><th>tenant-admin</th></tr>
 *   <tr><td>Read configuration, revisions, runtime</td><td>P</td><td>P</td><td>P</td><td>P</td><td>T</td></tr>
 *   <tr><td>Edit working copy, propose a revision</td><td>P</td><td>P</td><td>-</td><td>-</td><td>-</td></tr>
 *   <tr><td>Approve / reject a revision (not your own)</td><td>P</td><td>-</td><td>P</td><td>-</td><td>-</td></tr>
 *   <tr><td>Publish an approved revision, roll back</td><td>P</td><td>P</td><td>-</td><td>-</td><td>-</td></tr>
 *   <tr><td>Upstream service registry (write)</td><td>P</td><td>-</td><td>-</td><td>-</td><td>-</td></tr>
 * </table>
 *
 * <p>Proxied traffic is NOT authorized with these roles: it is authorized by the tenant's published configuration
 * (trusted issuers, registered consumers, route grants, scopes, network rules), and the upstream service then applies
 * its own role checks on the same token.</p>
 */
public final class Roles {

    public static final String PLATFORM_ADMIN = "PLATFORM_ADMIN";
    public static final String PLATFORM_SUPPORT = "PLATFORM_SUPPORT";
    public static final String INTEGRATION_ADMIN = "INTEGRATION_ADMIN";
    public static final String SECURITY_ADMIN = "SECURITY_ADMIN";
    public static final String TENANT_ADMIN = "TENANT_ADMIN";

    public static final String CAN_READ = "hasAnyRole('PLATFORM_ADMIN','INTEGRATION_ADMIN','SECURITY_ADMIN','PLATFORM_SUPPORT','TENANT_ADMIN')";
    public static final String CAN_EDIT = "hasAnyRole('PLATFORM_ADMIN','INTEGRATION_ADMIN')";
    public static final String CAN_APPROVE = "hasAnyRole('PLATFORM_ADMIN','SECURITY_ADMIN')";
    public static final String CAN_PUBLISH = "hasAnyRole('PLATFORM_ADMIN','INTEGRATION_ADMIN')";
    public static final String CAN_MANAGE_UPSTREAMS = "hasRole('PLATFORM_ADMIN')";

    private Roles() {
    }

    public static Collection<GrantedAuthority> toAuthorities(Collection<String> keycloakRoles) {
        if (keycloakRoles == null) {
            return List.of();
        }
        return keycloakRoles.stream()
                .map(r -> (GrantedAuthority) new SimpleGrantedAuthority("ROLE_" + r.toUpperCase(Locale.ROOT).replace('-', '_')))
                .toList();
    }
}
