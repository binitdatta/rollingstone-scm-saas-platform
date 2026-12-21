package com.rollingstone.scm.shipping.api;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

import com.rollingstone.scm.shipping.common.error.ApiException;
import com.rollingstone.scm.shipping.common.security.Actor;
import com.rollingstone.scm.shipping.common.security.CurrentActor;
import com.rollingstone.scm.shipping.common.security.Permission;
import com.rollingstone.scm.shipping.shipment.CarrierManifest;
import com.rollingstone.scm.shipping.shipment.Shipment;
import com.rollingstone.scm.shipping.tenant.TenantContext;
import com.rollingstone.scm.shipping.tenant.TenantRegistry;

@RestController
@RequestMapping("/api/v1")
@Tag(name = "Platform", description = "Caller capabilities and the tenant registry")
public class PlatformController {

    public record MeResponse(String issuer, String subject, String displayName, String clientId, Actor.ActorType actorType,
                             Set<String> roles, String tenantId, String scope, List<String> capabilities) {
    }

    public record TenantInfo(String tenantId, String tenantCode, TenantRegistry.Status status, long sourceVersion, Instant synchronizedAt,
                             boolean template, Map<String, Long> counts) {
    }

    private final TenantRegistry.Repository registry;
    private final TenantContext tenants;
    private final CurrentActor currentActor;
    private final Shipment.Repository shipments;
    private final CarrierManifest.Repository manifests;

    public PlatformController(TenantRegistry.Repository registry, TenantContext tenants, CurrentActor currentActor, Shipment.Repository shipments,
                              CarrierManifest.Repository manifests) {
        this.registry = registry;
        this.tenants = tenants;
        this.currentActor = currentActor;
        this.shipments = shipments;
        this.manifests = manifests;
    }

    @GetMapping("/me")
    @Operation(summary = "The caller's identity, scope and capabilities here - the first call when debugging a 403")
    public MeResponse me() {
        Actor a = currentActor.get();
        return new MeResponse(a.issuer(), a.subject(), a.displayName(), a.clientId(), a.actorType(), new TreeSet<>(a.roles()), a.tenantId(),
                a.tenantId() != null ? "OWN_TENANT" : a.isPlatformStaff() ? "READ_ALL_TENANTS" : "NONE",
                capabilities(a));
    }

    /** What the caller may do here: read, and inside a tenant every shipping permission it holds. */
    public static List<String> capabilities(Actor a) {
        List<String> c = new ArrayList<>();
        boolean tenantUser = a.tenantId() != null;
        if (tenantUser) {
            c.add("READ_OWN_TENANT");
        }
        if (a.isPlatformStaff()) {
            c.add("READ_ALL_TENANTS");
        }
        if (tenantUser) {
            for (Permission p : Permission.values()) {
                if (p.allows(a)) {
                    c.add(p.name());
                }
            }
        }
        return c;
    }

    @GetMapping("/tenants")
    @Operation(summary = "Tenants this service serves, with shipment and manifest counts (platform staff only)")
    @Transactional(readOnly = true)
    public List<TenantInfo> tenants() {
        if (!tenants.canSeeAllTenants()) {
            throw new ApiException.Forbidden("PLATFORM_STAFF_ONLY", "Only platform staff can list tenants");
        }
        return registry.findAllByOrderByTenantCode().stream().map(this::info).toList();
    }

    private TenantInfo info(TenantRegistry t) {
        Map<String, Long> counts = new LinkedHashMap<>();
        counts.put("shipments", shipments.countByTenantId(t.getTenantId()));
        counts.put("openManifests", manifests.countByTenantIdAndStatus(t.getTenantId(), CarrierManifest.Status.OPEN));
        return new TenantInfo(t.getTenantId(), t.getTenantCode(), t.getStatus(), t.getSourceVersion(), t.getSynchronizedAt(),
                t.isTemplate(), counts);
    }
}
