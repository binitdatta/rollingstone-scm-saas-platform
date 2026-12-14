package com.rollingstone.scm.audit.common.security;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

/** Who does the audit service think I am, and what may I do here? The first call when debugging a 403 or 404. */
@RestController
@Tag(name = "Me")
public class MeController {

    public record MeResponse(String issuer, String subject, String displayName, String clientId, Actor.ActorType actorType,
                             Set<String> roles, String tenantId, boolean globalScope, List<String> capabilities) {
    }

    private final CurrentActor currentActor;
    private final AuditAccessPolicy access;

    public MeController(CurrentActor currentActor, AuditAccessPolicy access) {
        this.currentActor = currentActor;
        this.access = access;
    }

    @GetMapping("/api/v1/me")
    @Operation(summary = "The caller's identity, roles, tenant scope and resulting capabilities in the audit service")
    public MeResponse me() {
        Actor a = currentActor.get();
        return new MeResponse(a.issuer(), a.subject(), a.displayName(), a.clientId(), a.actorType(), new TreeSet<>(a.roles()),
                a.tenantId(), access.readScope().global(), capabilities(a));
    }

    public static List<String> capabilities(Actor a) {
        List<String> c = new ArrayList<>();
        boolean auditor = a.hasRole(Roles.AUDITOR);
        boolean security = a.hasRole(Roles.SECURITY_ADMIN);
        boolean admin = a.hasRole(Roles.PLATFORM_ADMIN);
        if (auditor || security || admin || a.hasRole(Roles.TENANT_ADMIN)) {
            c.add(a.tenantId() == null && (auditor || security || admin) ? "READ_ALL_TENANTS" : "READ_OWN_TENANT");
        }
        if (auditor || security) {
            c.add("READ_RESTRICTED");
        }
        if (auditor || security || admin) {
            c.add("EXPORT_EVIDENCE");
        }
        if ((security || admin) && a.tenantId() == null) {
            c.addAll(List.of("MANAGE_RETENTION", "MANAGE_LEGAL_HOLDS", "OPERATE_INGESTION"));
        }
        if (a.hasRole(Roles.PLATFORM_SUPPORT)) {
            c.add("VIEW_INGESTION");
        }
        if (a.hasRole(Roles.AUDIT_WRITER)) {
            c.add("WRITE_AUDIT_EVENTS");
        }
        return c;
    }
}
