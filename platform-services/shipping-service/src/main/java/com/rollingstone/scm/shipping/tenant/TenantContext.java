package com.rollingstone.scm.shipping.tenant;

import java.util.regex.Pattern;

import org.springframework.stereotype.Component;

import com.rollingstone.scm.shipping.common.error.ApiException;
import com.rollingstone.scm.shipping.common.security.Actor;
import com.rollingstone.scm.shipping.common.security.CurrentActor;
import com.rollingstone.scm.shipping.common.security.Permission;

/**
 * Decides WHICH tenant's shipments and manifests a request works on and WHETHER the caller may read or act there.
 *
 * <ul>
 *   <li>A caller with a {@code tenant_id} claim always works in that tenant. Asking for another one with
 *       {@code X-Tenant-Id} is refused (403 TENANT_SCOPE_VIOLATION).</li>
 *   <li>A caller without a tenant must name one with {@code X-Tenant-Id}; only platform staff (support, platform admins
 *       and platform data stewards) may read customer tenants, and nobody without a tenant may change a tenant's
 *       shipments - tenants own their shipping work.</li>
 *   <li>Suspended and offboarded tenants are closed to their own users and read-only for platform staff.</li>
 * </ul>
 *
 * <p>Shipping has no governed setup: carriers and their services belong to carrier-master-service. The platform
 * pseudo-tenant therefore holds nothing here.</p>
 */
@Component
public class TenantContext {

    public static final String HEADER = "X-Tenant-Id";
    private static final Pattern TENANT_ID = Pattern.compile("^[A-Za-z0-9-]{1,64}$");

    /** The tenant a request works on. {@code template} = the platform pseudo-tenant PLATFORM (no shipments). */
    public record Scope(String tenantId, String tenantCode, TenantRegistry.Status status, boolean template) {
    }

    private final TenantRegistry.Repository registry;
    private final CurrentActor currentActor;

    public TenantContext(TenantRegistry.Repository registry, CurrentActor currentActor) {
        this.registry = registry;
        this.currentActor = currentActor;
    }

    public Scope read(String requestedTenant) {
        Actor a = currentActor.get();
        Scope scope = resolve(a, requestedTenant);
        if (scope.status() != TenantRegistry.Status.ACTIVE && !a.isPlatformStaff()) {
            throw closed(scope);
        }
        return scope;
    }

    /**
     * A shipping command (choose the carrier, weigh, book, void, manifest, close). Shipments exist only inside a tenant,
     * so the platform pseudo-tenant is refused, and only the tenant's own users with the permission may act.
     */
    public Scope operate(String requestedTenant, Permission permission) {
        Actor a = currentActor.get();
        Scope scope = resolve(a, requestedTenant);
        if (scope.template()) {
            throw new ApiException.BusinessRule("NO_SHIPMENTS_IN_TEMPLATE",
                    "The platform holds no shipments; shipments live in a tenant (sign in as a tenant user)");
        }
        if (a.tenantId() == null) {
            throw new ApiException.Forbidden("TENANT_DATA_OWNED_BY_TENANT",
                    "A tenant's shipping work is done by that tenant's people; platform users can read it only");
        }
        if (!permission.allows(a)) {
            throw new ApiException.Forbidden(permission.name() + "_ROLE_REQUIRED", "This needs " + permission.roleNames());
        }
        if (scope.status() != TenantRegistry.Status.ACTIVE) {
            throw closed(scope);
        }
        return scope;
    }

    public boolean canSeeAllTenants() {
        return currentActor.get().isPlatformStaff();
    }

    private Scope resolve(Actor a, String requestedTenant) {
        String requested = requestedTenant == null || requestedTenant.isBlank() ? null : requestedTenant.trim();
        if (requested != null && !TENANT_ID.matcher(requested).matches()) {
            throw new ApiException.BadRequest("INVALID_TENANT_ID", HEADER + " must be a tenant id");
        }
        String tenantId;
        if (a.tenantId() != null) {
            if (requested != null && !requested.equals(a.tenantId())) {
                throw new ApiException.Forbidden("TENANT_SCOPE_VIOLATION", "Your token is bound to another tenant");
            }
            tenantId = a.tenantId();
        } else {
            tenantId = requested == null ? TenantRegistry.PLATFORM : requested;
            if (!TenantRegistry.PLATFORM.equals(tenantId) && !a.isPlatformStaff()) {
                throw new ApiException.Forbidden("TENANT_SCOPE_VIOLATION", "Only platform staff may read other tenants");
            }
        }
        TenantRegistry t = registry.findById(tenantId).orElse(null);
        if (t == null) {
            if (a.tenantId() != null) {
                throw new ApiException.Forbidden("TENANT_NOT_PROVISIONED",
                        "Your tenant has no shipping yet (it is not active on the platform, or provisioning is pending)");
            }
            throw new ApiException.NotFound("Tenant", tenantId);
        }
        return new Scope(t.getTenantId(), t.getTenantCode(), t.getStatus(), t.isTemplate());
    }

    private static ApiException closed(Scope scope) {
        return scope.status() == TenantRegistry.Status.SUSPENDED
                ? new ApiException.Forbidden("TENANT_SUSPENDED", "Tenant " + scope.tenantCode() + " is suspended")
                : new ApiException.Forbidden("TENANT_OFFBOARDED", "Tenant " + scope.tenantCode() + " has been offboarded");
    }
}
