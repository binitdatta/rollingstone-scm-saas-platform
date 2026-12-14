package com.rollingstone.scm.platform.common.security;

import java.util.Collection;
import java.util.List;
import java.util.Locale;

import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

/**
 * Keycloak realm roles relevant to this service and the SpEL expressions used in {@code @PreAuthorize}.
 *
 * <p>Keycloak puts realm roles in a flat {@code roles} claim (client scope {@code scm-claims}). A role such as
 * {@code platform-admin} becomes the Spring authority {@code ROLE_PLATFORM_ADMIN}.</p>
 *
 * <table>
 *   <caption>Authorization matrix</caption>
 *   <tr><th>Capability</th><th>platform-admin</th><th>platform-support</th><th>tenant-admin</th><th>tenant-viewer</th></tr>
 *   <tr><td>Create tenant, lifecycle, tenant core fields</td><td>write</td><td>read</td><td>read own</td><td>read own</td></tr>
 *   <tr><td>Module / plan catalog</td><td>write</td><td>read</td><td>read</td><td>read</td></tr>
 *   <tr><td>Subscriptions, entitlements, feature flags, IdPs</td><td>write</td><td>read</td><td>read own</td><td>read own</td></tr>
 *   <tr><td>Organizations, business units, configuration, principals</td><td>write</td><td>read</td><td>write own</td><td>read own</td></tr>
 *   <tr><td>Data placements, outbox operations</td><td>write</td><td>read</td><td>-</td><td>-</td></tr>
 * </table>
 */
public final class Roles {

    public static final String PLATFORM_ADMIN = "PLATFORM_ADMIN";
    public static final String PLATFORM_SUPPORT = "PLATFORM_SUPPORT";
    public static final String TENANT_ADMIN = "TENANT_ADMIN";
    public static final String TENANT_VIEWER = "TENANT_VIEWER";

    /** Platform staff: may see every tenant. */
    public static final String IS_PLATFORM_STAFF = "hasAnyRole('PLATFORM_ADMIN','PLATFORM_SUPPORT')";
    public static final String IS_PLATFORM_ADMIN = "hasRole('PLATFORM_ADMIN')";
    /** Anyone with a role in this service; tenant scoping is then enforced by {@link TenantAccessPolicy}. */
    public static final String CAN_READ = "hasAnyRole('PLATFORM_ADMIN','PLATFORM_SUPPORT','TENANT_ADMIN','TENANT_VIEWER')";
    /** Writers of tenant-owned operational data (organizations, configuration, principals). */
    public static final String CAN_MANAGE_TENANT_DATA = "hasAnyRole('PLATFORM_ADMIN','TENANT_ADMIN')";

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
