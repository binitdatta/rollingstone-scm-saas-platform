package com.rollingstone.scm.platform.common.security;

import org.springframework.stereotype.Component;

import com.rollingstone.scm.platform.common.error.ApiException;

/**
 * Attribute-based access control on the tenant dimension ("enforce tenant scopes in addition to roles", spec §30).
 *
 * <p>Roles answer "what may you do"; this policy answers "on whose data". A tenant-admin of ACME holds the same
 * role as a tenant-admin of Globex, so the role check alone would let one customer read another's data - the most
 * damaging bug a SaaS platform can ship. Every tenant-scoped service method calls this policy.</p>
 *
 * <p>Cross-tenant access is reported as 404, not 403: a 403 would confirm to an attacker that the tenant exists.</p>
 */
@Component
public class TenantAccessPolicy {

    private final CurrentActor currentActor;

    public TenantAccessPolicy(CurrentActor currentActor) {
        this.currentActor = currentActor;
    }

    /** Platform staff may access every tenant; everyone else only the tenant in their token. */
    public void assertCanAccess(String tenantPublicId) {
        Actor actor = currentActor.get();
        if (actor.actorType() == Actor.ActorType.SYSTEM || actor.isPlatformStaff()) {
            return;
        }
        if (actor.tenantId() == null || !actor.tenantId().equals(tenantPublicId)) {
            throw new ApiException.NotFound("Tenant", tenantPublicId);
        }
    }

    /** Tenant id the caller is confined to, or null when the caller may see all tenants. */
    public String confinedTenantId() {
        Actor actor = currentActor.get();
        if (actor.actorType() == Actor.ActorType.SYSTEM || actor.isPlatformStaff()) {
            return null;
        }
        if (actor.tenantId() == null) {
            // A tenant role without a tenant claim is a misconfigured identity: fail closed.
            return "00000000-0000-0000-0000-000000000000";
        }
        return actor.tenantId();
    }
}
