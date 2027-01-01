package com.rollingstone.scm.shipping.common.security;

import java.util.Collection;
import java.util.List;
import java.util.Locale;

import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

/**
 * Keycloak realm roles used by the shipping service. A role such as {@code warehouse-associate} becomes the
 * Spring authority {@code ROLE_WAREHOUSE_ASSOCIATE}. What each role may do is spelled out in {@link Permission}; the tenant
 * rules (own tenant only, platform staff read-only) live in {@link com.rollingstone.scm.shipping.tenant.TenantContext}.
 */
public final class Roles {

    public static final String PLATFORM_ADMIN = "PLATFORM_ADMIN";
    public static final String PLATFORM_SUPPORT = "PLATFORM_SUPPORT";
    public static final String TENANT_ADMIN = "TENANT_ADMIN";
    public static final String TENANT_VIEWER = "TENANT_VIEWER";
    /** A trusted service account (no tenant); this service accepts none. */
    public static final String SCM_INTEGRATION = "SCM_INTEGRATION";
    /** Platform data stewards and approvers (no tenant) read every tenant's shipments, like platform support. */
    public static final String MDM_DATA_STEWARD = "MDM_DATA_STEWARD";
    public static final String MDM_APPROVER = "MDM_APPROVER";
    public static final String WAREHOUSE_MANAGER = "WAREHOUSE_MANAGER";
    public static final String WAREHOUSE_SUPERVISOR = "WAREHOUSE_SUPERVISOR";
    public static final String WAREHOUSE_ASSOCIATE = "WAREHOUSE_ASSOCIATE";

    /** Plans truck loads and follows them. */
    public static final String TRANSPORT_PLANNER = "TRANSPORT_PLANNER";
    /** Decides on carriers' invoices. */
    public static final String FINANCE_ANALYST = "FINANCE_ANALYST";

    /** Roles that may send a write request at all (the URL layer); Permission and TenantContext decide the rest. */
    public static final String[] WRITERS = {PLATFORM_ADMIN, TENANT_ADMIN, WAREHOUSE_MANAGER,
            WAREHOUSE_SUPERVISOR, WAREHOUSE_ASSOCIATE, TRANSPORT_PLANNER, FINANCE_ANALYST};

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
