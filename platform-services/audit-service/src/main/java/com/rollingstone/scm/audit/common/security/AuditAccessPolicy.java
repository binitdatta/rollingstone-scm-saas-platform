package com.rollingstone.scm.audit.common.security;

import java.util.EnumSet;
import java.util.Set;

import org.springframework.stereotype.Component;

import com.rollingstone.scm.audit.common.error.ApiException;
import com.rollingstone.scm.audit.event.AuditEvent;
import com.rollingstone.scm.audit.event.AuditTypes.Classification;

/**
 * Attribute-based rules on top of the roles ("enforce tenant scopes in addition to roles", spec §30):
 * <ul>
 *   <li><b>Tenant scope.</b> A caller whose token carries {@code tenant_id} sees only that tenant's events. A caller
 *       without a tenant claim and with a global audit role sees every tenant plus platform-level events
 *       ({@code tenant_id IS NULL}). A tenant-admin is always confined, even if the claim were missing (fail closed).</li>
 *   <li><b>Classification.</b> RESTRICTED events are visible only to auditors and security administrators.</li>
 * </ul>
 * Out-of-scope events are reported as 404, never 403, so their existence is not revealed.
 */
@Component
public class AuditAccessPolicy {

    /** What the current caller may see. {@code tenantId == null && global} means every tenant. */
    public record Scope(boolean global, String tenantId, Set<Classification> classifications) {

        public boolean allows(AuditEvent e) {
            boolean tenantOk = global || (e.getTenantId() != null && e.getTenantId().equals(tenantId));
            return tenantOk && classifications.contains(e.getDataClassification());
        }
    }

    private static final String NO_TENANT = "00000000-0000-0000-0000-000000000000";

    private final CurrentActor currentActor;

    public AuditAccessPolicy(CurrentActor currentActor) {
        this.currentActor = currentActor;
    }

    public Scope readScope() {
        Actor a = currentActor.get();
        boolean globalRole = a.hasRole(Roles.AUDITOR) || a.hasRole(Roles.SECURITY_ADMIN) || a.hasRole(Roles.PLATFORM_ADMIN);
        boolean global = a.actorType() == Actor.ActorType.SYSTEM || (globalRole && a.tenantId() == null);
        String tenant = global ? null : (a.tenantId() != null ? a.tenantId() : NO_TENANT);
        Set<Classification> visible = a.hasRole(Roles.AUDITOR) || a.hasRole(Roles.SECURITY_ADMIN)
                || a.actorType() == Actor.ActorType.SYSTEM
                ? EnumSet.allOf(Classification.class)
                : EnumSet.complementOf(EnumSet.of(Classification.RESTRICTED));
        return new Scope(global, tenant, visible);
    }

    /** Throws 404 when the event is outside the caller's scope. */
    public void assertCanRead(AuditEvent e) {
        if (!readScope().allows(e)) {
            throw new ApiException.NotFound("Audit event", e.getEventId());
        }
    }

    /**
     * Tenant a request may target. Confined callers may only name their own tenant (or none, meaning their own);
     * naming another tenant is a 404 for the same reason as above.
     */
    public String resolveTenantFilter(String requestedTenantId) {
        Scope scope = readScope();
        if (scope.global()) {
            return requestedTenantId;
        }
        if (requestedTenantId != null && !requestedTenantId.equals(scope.tenantId())) {
            throw new ApiException.NotFound("Tenant", requestedTenantId);
        }
        return scope.tenantId();
    }

    /** Governance writes (retention, legal holds) are platform-level only: a tenant-scoped token may not make them. */
    public void assertGlobal() {
        if (!readScope().global()) {
            throw new ApiException.Forbidden("GLOBAL_SCOPE_REQUIRED",
                    "This operation needs a platform-level identity (no tenant_id claim)");
        }
    }
}
