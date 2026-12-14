package com.rollingstone.scm.platform.common.security;

import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

/** Who does the platform think I am? The first call to make when debugging a 403 or a 404. */
@RestController
@Tag(name = "Me")
public class MeController {

    public record MeResponse(String issuer, String subject, String displayName, String clientId, Actor.ActorType actorType,
                             Set<String> roles, String tenantId, boolean platformStaff, List<String> capabilities) {
    }

    private final CurrentActor currentActor;

    public MeController(CurrentActor currentActor) {
        this.currentActor = currentActor;
    }

    @GetMapping("/api/v1/me")
    @Operation(summary = "The caller's identity, roles, tenant and resulting capabilities in this service")
    public MeResponse me() {
        Actor a = currentActor.get();
        boolean admin = a.hasRole(Roles.PLATFORM_ADMIN);
        boolean staff = a.isPlatformStaff();
        boolean tenantAdmin = a.hasRole(Roles.TENANT_ADMIN);
        boolean reader = staff || tenantAdmin || a.hasRole(Roles.TENANT_VIEWER);
        List<String> capabilities = new java.util.ArrayList<>();
        if (reader) {
            capabilities.add(staff ? "READ_ALL_TENANTS" : "READ_OWN_TENANT");
        }
        if (admin) {
            capabilities.addAll(List.of("MANAGE_TENANTS", "RUN_LIFECYCLE", "MANAGE_CATALOG", "MANAGE_SUBSCRIPTIONS",
                    "MANAGE_IDENTITY_PROVIDERS", "MANAGE_DATA_PLACEMENT", "RETRY_OUTBOX_EVENTS"));
        }
        if (admin || tenantAdmin) {
            capabilities.addAll(List.of("MANAGE_ORGANIZATIONS", "MANAGE_SETTINGS", "MANAGE_PRINCIPALS"));
        }
        if (staff) {
            capabilities.add("VIEW_OPERATIONS");
        }
        return new MeResponse(a.issuer(), a.subject(), a.displayName(), a.clientId(), a.actorType(), new TreeSet<>(a.roles()),
                a.tenantId(), staff, capabilities);
    }
}
