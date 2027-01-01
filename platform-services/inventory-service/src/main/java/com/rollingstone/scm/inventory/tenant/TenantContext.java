package com.rollingstone.scm.inventory.tenant;

import java.util.regex.Pattern;

import org.springframework.stereotype.Component;

import com.rollingstone.scm.inventory.common.error.ApiException;
import com.rollingstone.scm.inventory.common.security.Actor;
import com.rollingstone.scm.inventory.common.security.CurrentActor;
import com.rollingstone.scm.inventory.common.security.Permission;
import com.rollingstone.scm.inventory.common.security.Roles;

/**
 * Decides WHICH tenant's inventory a request works on and WHETHER the caller may read, change or approve there.
 *
 * <ul>
 *   <li>A caller with a {@code tenant_id} claim always works in that tenant. Asking for another one with
 *       {@code X-Tenant-Id} is refused (403 TENANT_SCOPE_VIOLATION).</li>
 *   <li>A caller without a tenant works on the platform template unless they name a tenant with {@code X-Tenant-Id};
 *       only platform staff (support, platform admins and platform data stewards) may read customer tenants, and
 *       nobody without a tenant may change a tenant's data - tenants own their stock.</li>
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

    /** Create, edit, deactivate, archive owners and stock statuses (the platform template holds stock statuses). */
    public Scope write(String requestedTenant) {
        return write(requestedTenant, Permission.SETUP_EDIT);
    }

    /**
     * Create, edit, deactivate, archive a governed record. {@code permission} is what the type needs inside a tenant:
     * SETUP_EDIT for owners and stock statuses, HANDLE_STOCK for lots and handling units.
     */
    public Scope write(String requestedTenant, Permission permission) {
        Actor a = currentActor.get();
        Scope scope = resolve(a, requestedTenant);
        if (scope.template()) {
            if (a.tenantId() != null || !(a.hasRole(Roles.MDM_DATA_STEWARD) || a.hasRole(Roles.PLATFORM_ADMIN))) {
                throw new ApiException.Forbidden("STEWARD_ROLE_REQUIRED",
                        "Changing the platform template needs a platform data steward (mdm-data-steward without a tenant) or platform-admin");
            }
        } else {
            requireTenantUser(a);
            if (!permission.allows(a)) {
                throw new ApiException.Forbidden(permission.name() + "_ROLE_REQUIRED", "This needs " + permission.roleNames());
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
                : a.tenantId() != null && Permission.SETUP_APPROVE.allows(a);
        if (!allowed) {
            throw new ApiException.Forbidden("APPROVER_ROLE_REQUIRED", scope.template()
                    ? "Approving template changes needs a platform approver (mdm-approver without a tenant) or platform-admin"
                    : a.tenantId() == null ? "A tenant's inventory setup is approved by that tenant's people"
                    : "Approving inventory setup needs " + Permission.SETUP_APPROVE.roleNames());
        }
        if (scope.status() != TenantRegistry.Status.ACTIVE) {
            throw closed(scope);
        }
        return scope;
    }

    /**
     * A stock command (receive, move, allocate, hold, adjust, count, recall ...). Stock exists only inside a tenant, so
     * the platform template is refused, and only the tenant's own users with the permission may act.
     */
    public Scope operate(String requestedTenant, Permission permission) {
        return operate(requestedTenant, permission, null);
    }

    /**
     * As {@link #operate(String, Permission)}, naming the command. A trusted service ({@link Actor#isIntegration()})
     * may run only the commands in {@link #INTEGRATION_OPERATIONS}, in the tenant it names with {@value #HEADER}.
     */
    public Scope operate(String requestedTenant, Permission permission, String operation) {
        Actor a = currentActor.get();
        Scope scope = resolve(a, requestedTenant);
        if (scope.template()) {
            throw new ApiException.BusinessRule("NO_STOCK_IN_TEMPLATE",
                    "The platform template holds stock statuses only; stock lives in a tenant (sign in as a tenant user)");
        }
        if (a.isIntegration()) {
            requireIntegrationOperation(a, permission, operation);
        } else {
            requireTenantUser(a);
            if (!permission.allows(a)) {
                throw new ApiException.Forbidden(permission.name() + "_ROLE_REQUIRED", "This needs " + permission.roleNames());
            }
        }
        if (scope.status() != TenantRegistry.Status.ACTIVE) {
            throw closed(scope);
        }
        return scope;
    }

    /**
     * What the trusted services may do inside a tenant: inbound-service records receipts and putaway moves;
     * order-management-service reserves stock for order lines, gives it back and issues it when shipped. Nothing else.
     * The list is shared by every scm-integration client.
     */
    static final java.util.Set<Permission> INTEGRATION_PERMISSIONS = java.util.EnumSet.of(Permission.HANDLE_STOCK, Permission.ALLOCATE, Permission.HOLD);
    /** Command names; one ending in ":" is a prefix (the command carries the record number). */
    static final java.util.List<String> INTEGRATION_OPERATIONS = java.util.List.of("receive", "move", "move-confirm:", "move-unit:",
            "allocate", "release:", "issue:");
    /**
     * Operations on customer returns, for order-management-service alone (it runs the returns): grading puts RETURNED
     * stock into another status or takes it off hand. QualityService refuses them on any other stock.
     */
    static final String RETURNS_CLIENT = "scm-order-management-service";
    static final java.util.List<String> RETURNS_OPERATIONS = java.util.List.of("status-change", "scrap-returned");

    private static void requireIntegrationOperation(Actor a, Permission permission, String operation) {
        boolean allowed = operation != null && INTEGRATION_PERMISSIONS.contains(permission)
                && (INTEGRATION_OPERATIONS.stream().anyMatch(o -> o.endsWith(":") ? operation.startsWith(o) : operation.equals(o))
                || RETURNS_CLIENT.equals(a.clientId()) && RETURNS_OPERATIONS.contains(operation));
        if (!allowed) {
            throw new ApiException.Forbidden("INTEGRATION_NOT_ALLOWED",
                    "A trusted service account may only run " + INTEGRATION_OPERATIONS + " here; everything else needs a tenant user");
        }
    }

    private static void requireTenantUser(Actor a) {
        if (a.tenantId() == null) {
            throw new ApiException.Forbidden("TENANT_DATA_OWNED_BY_TENANT",
                    "A tenant's inventory is changed by that tenant's people; platform users can read it only");
        }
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
            if (!TenantRegistry.PLATFORM.equals(tenantId) && !a.isPlatformStaff() && !a.isIntegration()) {
                throw new ApiException.Forbidden("TENANT_SCOPE_VIOLATION", "Only platform staff may read other tenants");
            }
        }
        TenantRegistry t = registry.findById(tenantId).orElse(null);
        if (t == null) {
            if (a.tenantId() != null) {
                throw new ApiException.Forbidden("TENANT_NOT_PROVISIONED",
                        "Your tenant has no inventory yet (it is not active on the platform, or provisioning is pending)");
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
