package com.rollingstone.scm.gateway.management;

import org.springframework.stereotype.Component;

import com.rollingstone.scm.gateway.common.error.ApiException;
import com.rollingstone.scm.gateway.common.security.Actor;
import com.rollingstone.scm.gateway.common.security.CurrentActor;
import com.rollingstone.scm.gateway.common.security.Roles;
import com.rollingstone.scm.gateway.model.TenantGatewayConfig;

/**
 * Layer 3 (ABAC). Platform roles (platform-admin, platform-support, integration-admin, security-admin) without a
 * tenant_id see every tenant. Anyone bound to a tenant sees only that tenant; anything else is "not found", so the
 * existence of other tenants is not revealed.
 */
@Component
public class TenantScope {

    private final CurrentActor currentActor;
    private final TenantGatewayConfig.Repository tenants;

    public TenantScope(CurrentActor currentActor, TenantGatewayConfig.Repository tenants) {
        this.currentActor = currentActor;
        this.tenants = tenants;
    }

    public boolean global() {
        Actor a = currentActor.get();
        return a.tenantId() == null && (a.hasRole(Roles.PLATFORM_ADMIN) || a.hasRole(Roles.PLATFORM_SUPPORT)
                || a.hasRole(Roles.INTEGRATION_ADMIN) || a.hasRole(Roles.SECURITY_ADMIN));
    }

    public boolean canSee(String tenantId) {
        Actor a = currentActor.get();
        return global() || (a.tenantId() != null && a.tenantId().equalsIgnoreCase(tenantId));
    }

    /** The tenant row, if the caller may see it; otherwise 404 TENANT_NOT_FOUND. */
    public TenantGatewayConfig require(String tenantId) {
        if (!canSee(tenantId)) {
            throw new ApiException.NotFound("Tenant", tenantId);
        }
        return tenants.findById(tenantId).orElseThrow(() -> new ApiException.NotFound("Tenant", tenantId));
    }

    /** Writes are platform-level duties: a tenant-bound token never changes gateway configuration. */
    public TenantGatewayConfig requireForWrite(String tenantId) {
        if (!global()) {
            throw new ApiException.NotFound("Tenant", tenantId);
        }
        return require(tenantId);
    }
}
