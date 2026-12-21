package com.rollingstone.scm.warehouseoutbound.tenant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.Optional;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.rollingstone.scm.warehouseoutbound.common.error.ApiException;
import com.rollingstone.scm.warehouseoutbound.common.security.Actor;
import com.rollingstone.scm.warehouseoutbound.common.security.CurrentActor;
import com.rollingstone.scm.warehouseoutbound.common.security.Permission;

class TenantContextTest {

    static final String ACME = "7c9e6679-7425-40de-944b-e07fc1f90ae7";
    static final String GLOBEX = "3f2b8e1a-5d4c-4b9a-8e7f-1a2b3c4d5e6f";

    TenantRegistry.Repository registry = mock(TenantRegistry.Repository.class);
    CurrentActor current = mock(CurrentActor.class);
    TenantContext tenants = new TenantContext(registry, current);

    @BeforeEach
    void tenants() {
        Instant now = Instant.parse("2026-12-13T00:00:00Z");
        when(registry.findById(TenantRegistry.PLATFORM)).thenReturn(Optional.of(
                new TenantRegistry(TenantRegistry.PLATFORM, "PLATFORM", TenantRegistry.Status.ACTIVE, 0, now)));
        when(registry.findById(ACME)).thenReturn(Optional.of(new TenantRegistry(ACME, "ACME", TenantRegistry.Status.ACTIVE, 3, now)));
        when(registry.findById(GLOBEX)).thenReturn(Optional.of(new TenantRegistry(GLOBEX, "GLOBEX", TenantRegistry.Status.SUSPENDED, 5, now)));
    }

    void as(String tenantId, String... roles) {
        when(current.get()).thenReturn(new Actor("iss", "sub-1", "Test", "client", Actor.ActorType.USER, java.util.Arrays.stream(roles).map(r -> r.toUpperCase().replace('-', '_')).collect(java.util.stream.Collectors.toSet()), tenantId));
    }

    String code(Runnable r) {
        try {
            r.run();
            return "OK";
        } catch (ApiException e) {
            return e.errorCode();
        }
    }

    @Test
    void aTenantUserAlwaysWorksInTheirOwnTenant() {
        as(ACME, "mdm-data-steward");
        assertThat(tenants.read(null).tenantCode()).isEqualTo("ACME");
        assertThat(tenants.write(ACME).tenantCode()).isEqualTo("ACME");
    }

    @Test
    void aTenantUserCannotPointAtAnotherTenant() {
        as(ACME, "tenant-admin");
        assertThat(code(() -> tenants.read(GLOBEX))).isEqualTo("TENANT_SCOPE_VIOLATION");
    }

    @Test
    void platformStaffReadAnyTenantButNeverWriteIt() {
        as(null, "mdm-data-steward");
        assertThat(tenants.read(ACME).tenantCode()).isEqualTo("ACME");
        assertThat(tenants.read(GLOBEX).status()).isEqualTo(TenantRegistry.Status.SUSPENDED); // staff may look at a closed tenant
        assertThat(code(() -> tenants.write(ACME))).isEqualTo("TENANT_DATA_OWNED_BY_TENANT");
        assertThat(tenants.write(null).template()).isTrue();
    }

    @Test
    void approvingNeedsTheApproverRoleForThatScope() {
        as(ACME, "mdm-data-steward");
        assertThat(code(() -> tenants.approve(null))).isEqualTo("APPROVER_ROLE_REQUIRED");
        as(null, "mdm-approver");
        assertThat(tenants.approve(null).template()).isTrue();
        assertThat(code(() -> tenants.approve(ACME))).isEqualTo("APPROVER_ROLE_REQUIRED");
    }

    @Test
    void aViewerCannotChangeAnything() {
        as(ACME, "tenant-viewer");
        assertThat(code(() -> tenants.write(null))).isEqualTo("SETUP_EDIT_ROLE_REQUIRED");
        assertThat(code(() -> tenants.operate(null, Permission.PICK))).isEqualTo("PICK_ROLE_REQUIRED");
    }

    @Test
    void warehouseWorkFollowsTheWarehouseRoles() {
        as(ACME, "warehouse-associate");
        assertThat(code(() -> tenants.operate(null, Permission.PICK))).isEqualTo("OK");
        assertThat(code(() -> tenants.operate(null, Permission.SHIP))).isEqualTo("OK");
        assertThat(code(() -> tenants.operate(null, Permission.RELEASE))).isEqualTo("RELEASE_ROLE_REQUIRED");
        assertThat(code(() -> tenants.operate(null, Permission.SUPERVISE))).isEqualTo("SUPERVISE_ROLE_REQUIRED");
        assertThat(code(() -> tenants.write(null))).isEqualTo("SETUP_EDIT_ROLE_REQUIRED");              // pick strategies
        as(ACME, "warehouse-supervisor");
        assertThat(code(() -> tenants.operate(null, Permission.RELEASE))).isEqualTo("OK");
        assertThat(code(() -> tenants.operate(null, Permission.SUPERVISE))).isEqualTo("OK");
        assertThat(code(() -> tenants.operate(null, Permission.PICK))).isEqualTo("OK");
        assertThat(code(() -> tenants.write(null))).isEqualTo("SETUP_EDIT_ROLE_REQUIRED");
        as(ACME, "warehouse-manager");
        assertThat(code(() -> tenants.operate(null, Permission.RELEASE))).isEqualTo("OK");
        assertThat(code(() -> tenants.write(null))).isEqualTo("OK");
        assertThat(code(() -> tenants.approve(null))).isEqualTo("OK");
        as(ACME, "order-manager");
        assertThat(code(() -> tenants.operate(null, Permission.PICK))).isEqualTo("PICK_ROLE_REQUIRED");
        assertThat(code(() -> tenants.operate(null, Permission.RELEASE))).isEqualTo("RELEASE_ROLE_REQUIRED");
    }

    @Test
    void outboundWorkLivesOnlyInTenants() {
        as(null, "platform-admin");
        assertThat(code(() -> tenants.operate(null, Permission.PICK))).isEqualTo("NO_ORDERS_IN_TEMPLATE");
        assertThat(code(() -> tenants.operate(ACME, Permission.PICK))).isEqualTo("TENANT_DATA_OWNED_BY_TENANT");
        as(GLOBEX, "tenant-admin");
        assertThat(code(() -> tenants.operate(null, Permission.PICK))).isEqualTo("TENANT_SUSPENDED");
    }

    @Test
    void aSuspendedTenantIsClosedToItsOwnUsers() {
        as(GLOBEX, "tenant-admin");
        assertThat(code(() -> tenants.read(null))).isEqualTo("TENANT_SUSPENDED");
    }

    @Test
    void theTemplateIsChangedOnlyByPlatformStewardsOrAdmins() {
        as(null, "platform-support");
        assertThat(code(() -> tenants.write(null))).isEqualTo("STEWARD_ROLE_REQUIRED");
        as(null, "platform-admin");
        assertThat(code(() -> tenants.write(null))).isEqualTo("OK");
    }

    @Test
    void garbageTenantIdsAreRejected() {
        as(null, "platform-admin");
        assertThat(code(() -> tenants.read("acme'; drop"))).isEqualTo("INVALID_TENANT_ID");
    }

    @Test
    void noServiceAccountWritesHere() {
        // warehouse-outbound-service calls the trusted path of inventory; it offers none itself
        when(current.get()).thenReturn(new Actor("iss", "svc-1", "service-account-x", "x",
                Actor.ActorType.SERVICE, java.util.Set.of("SCM_INTEGRATION", "PLATFORM_SUPPORT"), null));
        assertThat(code(() -> tenants.operate(ACME, Permission.PICK, "pick-confirm:PR-1-01"))).isEqualTo("INTEGRATION_NOT_ALLOWED");
        assertThat(code(() -> tenants.read(ACME).tenantCode())).isEqualTo("OK");
    }
}
