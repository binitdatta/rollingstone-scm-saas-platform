package com.rollingstone.scm.enterprise.api;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.rollingstone.scm.enterprise.catalog.FieldSpec;
import com.rollingstone.scm.enterprise.catalog.HandlerRegistry;
import com.rollingstone.scm.enterprise.catalog.MasterType;
import com.rollingstone.scm.enterprise.catalog.TypeHandler;
import com.rollingstone.scm.enterprise.change.MasterDataService;
import com.rollingstone.scm.enterprise.common.error.ApiException;
import com.rollingstone.scm.enterprise.common.security.Actor;
import com.rollingstone.scm.enterprise.common.security.CurrentActor;
import com.rollingstone.scm.enterprise.common.security.Roles;
import com.rollingstone.scm.enterprise.model.GovernedEntity;
import com.rollingstone.scm.enterprise.tenant.TemplateProvisioner;
import com.rollingstone.scm.enterprise.tenant.TenantContext;
import com.rollingstone.scm.enterprise.tenant.TenantRegistry;

/** Self-description (catalog, me), the approver's work list, and the tenant registry for platform staff. */
@RestController
@RequestMapping("/api/v1")
@Tag(name = "Platform", description = "Catalog of types, caller capabilities, approvals, tenant registry and template")
public class PlatformController {

    public record TypeInfo(String type, String collection, String label, String group, boolean coded, String identifiedBy,
                           String initialStatus, boolean updatable, List<FieldSpec> fields) {
    }

    public record MeResponse(String issuer, String subject, String displayName, String clientId, Actor.ActorType actorType,
                             Set<String> roles, String tenantId, String scope, List<String> capabilities) {
    }

    public record TenantInfo(String tenantId, String tenantCode, TenantRegistry.Status status, long sourceVersion, Instant synchronizedAt,
                             boolean template, Map<String, Long> activeCounts) {
    }

    private final HandlerRegistry handlers;
    private final MasterDataService references;
    private final TenantRegistry.Repository registry;
    private final TenantContext tenants;
    private final TemplateProvisioner provisioner;
    private final CurrentActor currentActor;

    public PlatformController(HandlerRegistry handlers, MasterDataService references, TenantRegistry.Repository registry, TenantContext tenants,
                              TemplateProvisioner provisioner, CurrentActor currentActor) {
        this.handlers = handlers;
        this.references = references;
        this.registry = registry;
        this.tenants = tenants;
        this.provisioner = provisioner;
        this.currentActor = currentActor;
    }

    @GetMapping("/catalog")
    @Operation(summary = "Every master data type: REST collection, fields, which are locked while ACTIVE")
    public List<TypeInfo> catalog() {
        List<TypeInfo> types = new ArrayList<>();
        for (MasterType t : MasterType.values()) {
            TypeHandler<GovernedEntity, Object> h = handlers.get(t);
            types.add(new TypeInfo(t.name(), t.path(), t.label(), t.group(), t.coded(), t.coded() ? "code" : "id",
                    h.initialStatus().name(), h.updatable(), h.fields()));
        }
        return types;
    }

    @GetMapping("/me")
    @Operation(summary = "The caller's identity, scope and capabilities here - the first call when debugging a 403")
    public MeResponse me() {
        Actor a = currentActor.get();
        return new MeResponse(a.issuer(), a.subject(), a.displayName(), a.clientId(), a.actorType(), new TreeSet<>(a.roles()), a.tenantId(),
                a.tenantId() != null ? "OWN_TENANT" : a.isPlatformStaff() ? "PLATFORM_TEMPLATE_AND_READ_ALL_TENANTS" : "PLATFORM_TEMPLATE",
                capabilities(a));
    }

    public static List<String> capabilities(Actor a) {
        List<String> c = new ArrayList<>();
        boolean tenantUser = a.tenantId() != null;
        c.add(tenantUser ? "READ_OWN_TENANT" : "READ_TEMPLATE");
        if (a.isPlatformStaff()) {
            c.add("READ_ALL_TENANTS");
        }
        boolean steward = a.hasRole(Roles.MDM_DATA_STEWARD) || (tenantUser ? a.hasRole(Roles.TENANT_ADMIN) : a.hasRole(Roles.PLATFORM_ADMIN));
        boolean approver = a.hasRole(Roles.MDM_APPROVER) || (tenantUser ? a.hasRole(Roles.TENANT_ADMIN) : a.hasRole(Roles.PLATFORM_ADMIN));
        if (steward) {
            c.add(tenantUser ? "EDIT_OWN_TENANT" : "EDIT_TEMPLATE");
        }
        if (approver) {
            c.add(tenantUser ? "APPROVE_OWN_TENANT" : "APPROVE_TEMPLATE");
        }
        if (!tenantUser && a.hasRole(Roles.PLATFORM_ADMIN)) {
            c.add("APPLY_TEMPLATE");
        }
        return c;
    }

    @GetMapping("/approvals")
    @Operation(summary = "Every DRAFT in the tenant, oldest first: the approver's work list ('mine' = you made the last change)")
    public List<Map<String, Object>> approvals(@RequestHeader(value = TenantContext.HEADER, required = false) String tenant) {
        return references.pendingApprovals(tenant);
    }

    @GetMapping("/tenants")
    @Operation(summary = "Tenants this service serves, with ACTIVE record counts (platform staff only)")
    @Transactional(readOnly = true)
    public List<TenantInfo> tenants() {
        if (!tenants.canSeeAllTenants()) {
            throw new ApiException.Forbidden("PLATFORM_STAFF_ONLY", "Only platform staff can list tenants");
        }
        return registry.findAllByOrderByTenantCode().stream().map(this::info).toList();
    }

    @PostMapping("/tenants/{tenantId}/apply-template")
    @Operation(summary = "Copy what the tenant is missing from the platform template (additive, never overwrites). Platform admin")
    public Map<String, Integer> applyTemplate(@PathVariable String tenantId) {
        tenants.requirePlatformAdmin();
        return provisioner.apply(tenantId, "requested by " + currentActor.get().auditName());
    }

    private TenantInfo info(TenantRegistry t) {
        Map<String, Long> counts = new LinkedHashMap<>();
        for (MasterType type : List.of(MasterType.ENTERPRISE, MasterType.ORGANIZATION, MasterType.FACILITY, MasterType.FACILITY_TYPE, MasterType.CAPABILITY)) {
            counts.put(type.path(), handlers.get(type).repository().countByTenantIdAndLifecycleStatus(t.getTenantId(),
                    GovernedEntity.Lifecycle.ACTIVE));
        }
        return new TenantInfo(t.getTenantId(), t.getTenantCode(), t.getStatus(), t.getSourceVersion(), t.getSynchronizedAt(),
                t.isTemplate(), counts);
    }
}
