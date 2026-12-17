package com.rollingstone.scm.warehouse.tenant;

import java.util.regex.Pattern;

import org.springframework.stereotype.Component;

import com.rollingstone.scm.warehouse.common.error.ApiException;
import com.rollingstone.scm.warehouse.common.security.Actor;
import com.rollingstone.scm.warehouse.common.security.CurrentActor;
import com.rollingstone.scm.warehouse.common.security.Roles;

/**
 * Decides WHICH tenant's warehouse configuration a request works on and WHETHER the caller may read, edit or approve there.
 *
 * <ul>
 *   <li>A caller with a {@code tenant_id} claim always works in that tenant. Asking for another one with
 *       {@code X-Tenant-Id} is refused (403 TENANT_SCOPE_VIOLATION).</li>
 *   <li>A caller without a tenant works on the platform template unless they name a tenant with {@code X-Tenant-Id};
 *       only platform staff (support, platform admins and platform data stewards) may read customer tenants, and
 *       nobody without a tenant may change a customer's data - customers own their warehouse configuration.</li>
 *   <li>Suspended and offboarded tenants are closed to their own users and read-only for platform staff.</li>
 * </ul>
 */
@Component
public class TenantContext {

    public static final String HEADER = "X-Tenant-Id";
    private static final Pattern TENANT_ID = Pattern.compile("^[A-Za-z0-9-]{1,64}$");

    /** The tenant a request works on. {@code template} = the platform template (pseudo-tenant PLATFORM). */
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

    /** Create, edit, deactivate, archive. */
    public Scope write(String requestedTenant) {
        Actor a = currentActor.get();
        Scope scope = resolve(a, requestedTenant);
        if (scope.template()) {
            if (a.tenantId() != null || !(a.hasRole(Roles.MDM_DATA_STEWARD) || a.hasRole(Roles.PLATFORM_ADMIN))) {
                throw new ApiException.Forbidden("STEWARD_ROLE_REQUIRED",
                        "Changing the platform template needs a platform data steward (mdm-data-steward without a tenant) or platform-admin");
            }
        } else {
            if (a.tenantId() == null) {
                throw new ApiException.Forbidden("TENANT_DATA_OWNED_BY_TENANT",
                        "A tenant's warehouse configuration is changed by that tenant's stewards; platform users can read it only");
            }
            if (!(a.hasRole(Roles.MDM_DATA_STEWARD) || a.hasRole(Roles.TENANT_ADMIN))) {
                throw new ApiException.Forbidden("STEWARD_ROLE_REQUIRED", "Changing warehouse configuration needs mdm-data-steward or tenant-admin");
            }
        }
        if (scope.status() != TenantRegistry.Status.ACTIVE) {
            throw closed(scope);
        }
        return scope;
    }

    /** Approve, reject, reactivate. The four-eyes rule (not your own edit) is checked by MasterDataService. */
    public Scope approve(String requestedTenant) {
        Actor a = currentActor.get();
        Scope scope = resolve(a, requestedTenant);
        boolean allowed = scope.template()
                ? a.tenantId() == null && (a.hasRole(Roles.MDM_APPROVER) || a.hasRole(Roles.PLATFORM_ADMIN))
                : a.tenantId() != null && (a.hasRole(Roles.MDM_APPROVER) || a.hasRole(Roles.TENANT_ADMIN));
        if (!allowed) {
            throw new ApiException.Forbidden("APPROVER_ROLE_REQUIRED", scope.template()
                    ? "Approving template changes needs a platform approver (mdm-approver without a tenant) or platform-admin"
                    : a.tenantId() == null ? "A tenant's warehouse configuration is approved by that tenant's approvers"
                    : "Approving warehouse configuration needs mdm-approver or tenant-admin");
        }
        if (scope.status() != TenantRegistry.Status.ACTIVE) {
            throw closed(scope);
        }
        return scope;
    }

    /** Platform-admin operations on the registry (apply the template to a tenant). */
    public void requirePlatformAdmin() {
        Actor a = currentActor.get();
        if (a.tenantId() != null || !a.hasRole(Roles.PLATFORM_ADMIN)) {
            throw new ApiException.Forbidden("PLATFORM_ADMIN_REQUIRED", "Only a platform administrator may do this");
        }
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
                        "Your tenant has no warehouse configuration yet (it is not active on the platform, or provisioning is pending)");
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
