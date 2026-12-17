package com.rollingstone.scm.warehouse.common.security;

import java.util.Collection;
import java.util.List;
import java.util.Locale;

import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

/**
 * Keycloak realm roles used by the warehouse configuration service. A role such as {@code mdm-data-steward} becomes the
 * Spring authority {@code ROLE_MDM_DATA_STEWARD}.
 *
 * <table>
 *   <caption>Who may do what (T = own tenant, P = platform template, R = read any tenant)</caption>
 *   <tr><th>Capability</th><th>mdm-data-steward</th><th>mdm-approver</th><th>tenant-admin</th><th>tenant-viewer</th><th>platform-admin</th><th>platform-support</th></tr>
 *   <tr><td>Read warehouse configuration</td><td>T / P+R</td><td>T / P+R</td><td>T</td><td>T</td><td>R</td><td>R</td></tr>
 *   <tr><td>Create, edit, deactivate, archive</td><td>T / P</td><td>-</td><td>T</td><td>-</td><td>P</td><td>-</td></tr>
 *   <tr><td>Approve, reject, reactivate (not your own edit)</td><td>-</td><td>T / P</td><td>T</td><td>-</td><td>P</td><td>-</td></tr>
 *   <tr><td>Apply the template to a tenant</td><td>-</td><td>-</td><td>-</td><td>-</td><td>P</td><td>-</td></tr>
 * </table>
 * "T / P" = a user with a tenant_id claim acts in that tenant; a user without one acts on the platform template.
 * The fine-grained rules live in {@link com.rollingstone.scm.warehouse.tenant.TenantContext}.
 */
public final class Roles {

    public static final String PLATFORM_ADMIN = "PLATFORM_ADMIN";
    public static final String PLATFORM_SUPPORT = "PLATFORM_SUPPORT";
    public static final String TENANT_ADMIN = "TENANT_ADMIN";
    public static final String TENANT_VIEWER = "TENANT_VIEWER";
    public static final String MDM_DATA_STEWARD = "MDM_DATA_STEWARD";
    public static final String MDM_APPROVER = "MDM_APPROVER";

    /** Roles that may send a write request at all (the URL layer); TenantContext decides the rest. */
    public static final String[] WRITERS = {PLATFORM_ADMIN, TENANT_ADMIN, MDM_DATA_STEWARD, MDM_APPROVER};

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
