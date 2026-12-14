package com.rollingstone.scm.platform.tenant;

import java.util.regex.Pattern;

import org.springframework.stereotype.Component;

import com.rollingstone.scm.platform.common.error.ApiException;
import com.rollingstone.scm.platform.common.security.TenantAccessPolicy;

/**
 * Entry point for every tenant-scoped operation: resolves the tenant from its public id AND enforces that the
 * caller may access it. Services never load a tenant any other way.
 */
@Component
public class TenantScope {

    private static final Pattern UUID = Pattern.compile("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$");

    private final TenantRepository tenants;
    private final TenantAccessPolicy accessPolicy;

    public TenantScope(TenantRepository tenants, TenantAccessPolicy accessPolicy) {
        this.tenants = tenants;
        this.accessPolicy = accessPolicy;
    }

    /** Tenant the caller may read; 404 when it does not exist or belongs to someone else. */
    public Tenant require(String tenantPublicId) {
        if (tenantPublicId == null || !UUID.matcher(tenantPublicId).matches()) {
            throw new ApiException.NotFound("Tenant", tenantPublicId);
        }
        accessPolicy.assertCanAccess(tenantPublicId);
        return tenants.findByPublicId(tenantPublicId).orElseThrow(() -> new ApiException.NotFound("Tenant", tenantPublicId));
    }

    /** Tenant whose data may still change: decommissioned tenants are read-only forever. */
    public Tenant requireWritable(String tenantPublicId) {
        Tenant tenant = require(tenantPublicId);
        if (tenant.getStatus() == Tenant.Status.DECOMMISSIONED) {
            throw new ApiException.BusinessRule("TENANT_DECOMMISSIONED",
                    "Tenant " + tenant.getTenantCode() + " is decommissioned; its data is read-only");
        }
        return tenant;
    }
}
