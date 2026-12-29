package com.rollingstone.scm.inventory.common.security;

import java.util.Collection;
import java.util.List;
import java.util.Locale;

import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

/**
 * Keycloak realm roles used by the inventory service. A role such as {@code inventory-controller} becomes the Spring
 * authority {@code ROLE_INVENTORY_CONTROLLER}. What each role may do is spelled out in {@link Permission}; the tenant
 * rules (own tenant only, platform staff read-only) live in {@link com.rollingstone.scm.inventory.tenant.TenantContext}.
 */
public final class Roles {

    public static final String PLATFORM_ADMIN = "PLATFORM_ADMIN";
    public static final String PLATFORM_SUPPORT = "PLATFORM_SUPPORT";
    public static final String TENANT_ADMIN = "TENANT_ADMIN";
    public static final String TENANT_VIEWER = "TENANT_VIEWER";
    /** A trusted service account (no tenant) that records receipts for the tenant it names; see TenantContext. */
    public static final String SCM_INTEGRATION = "SCM_INTEGRATION";
    public static final String MDM_DATA_STEWARD = "MDM_DATA_STEWARD";
    public static final String MDM_APPROVER = "MDM_APPROVER";
    public static final String INVENTORY_CONTROLLER = "INVENTORY_CONTROLLER";
    public static final String WAREHOUSE_MANAGER = "WAREHOUSE_MANAGER";
    public static final String WAREHOUSE_SUPERVISOR = "WAREHOUSE_SUPERVISOR";
    public static final String WAREHOUSE_ASSOCIATE = "WAREHOUSE_ASSOCIATE";
    public static final String QUALITY_INSPECTOR = "QUALITY_INSPECTOR";
    public static final String ORDER_MANAGER = "ORDER_MANAGER";
    /** An AI employee (reads and proposes through mcp-gateway), and ai-workers, which finds and keeps its cases. Neither writes here. */
    public static final String AI_AGENT = "AI_AGENT";
    public static final String AI_WORK_DISPATCHER = "AI_WORK_DISPATCHER";

    /** Roles that may send a write request at all (the URL layer); Permission and TenantContext decide the rest. */
    public static final String[] WRITERS = {PLATFORM_ADMIN, TENANT_ADMIN, MDM_DATA_STEWARD, MDM_APPROVER, INVENTORY_CONTROLLER,
            WAREHOUSE_MANAGER, WAREHOUSE_SUPERVISOR, WAREHOUSE_ASSOCIATE, QUALITY_INSPECTOR, ORDER_MANAGER,
            SCM_INTEGRATION};   // the trusted service path: TenantContext allows it only the listed receipt operations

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
