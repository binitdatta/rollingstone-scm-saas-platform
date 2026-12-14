package com.rollingstone.scm.gateway.common.security;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

/** Who does the gateway think I am, and what may I do here? The first call when debugging a 403 or 404. */
@RestController
@Tag(name = "Me")
public class MeController {

    public record MeResponse(String issuer, String subject, String displayName, String clientId, Actor.ActorType actorType,
                             Set<String> roles, String tenantId, List<String> capabilities) {
    }

    private final CurrentActor currentActor;

    public MeController(CurrentActor currentActor) {
        this.currentActor = currentActor;
    }

    @GetMapping("/gateway/api/v1/me")
    @Operation(summary = "The caller's identity, roles, tenant scope and resulting capabilities in the gateway")
    public MeResponse me() {
        Actor a = currentActor.get();
        return new MeResponse(a.issuer(), a.subject(), a.displayName(), a.clientId(), a.actorType(), new TreeSet<>(a.roles()),
                a.tenantId(), capabilities(a));
    }

    public static List<String> capabilities(Actor a) {
        List<String> c = new ArrayList<>();
        boolean admin = a.hasRole(Roles.PLATFORM_ADMIN);
        boolean integration = a.hasRole(Roles.INTEGRATION_ADMIN);
        boolean security = a.hasRole(Roles.SECURITY_ADMIN);
        boolean platformStaff = a.tenantId() == null;
        if (admin || integration || security || a.hasRole(Roles.PLATFORM_SUPPORT)) {
            c.add(platformStaff ? "READ_ALL_TENANTS" : "READ_OWN_TENANT");
        } else if (a.hasRole(Roles.TENANT_ADMIN)) {
            c.add("READ_OWN_TENANT");
        }
        if (platformStaff && (admin || integration)) {
            c.addAll(List.of("EDIT_WORKING_COPY", "PROPOSE_REVISION", "PUBLISH_REVISION"));
        }
        if (platformStaff && (admin || security)) {
            c.add("APPROVE_REVISION");
        }
        if (platformStaff && admin) {
            c.add("MANAGE_UPSTREAMS");
        }
        return c;
    }
}
