package com.rollingstone.scm.platform.organization;

import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.rollingstone.scm.platform.common.error.ApiException;
import com.rollingstone.scm.platform.common.security.Roles;
import com.rollingstone.scm.platform.common.web.ETags;
import com.rollingstone.scm.platform.organization.OrganizationDtos.BusinessUnitResponse;
import com.rollingstone.scm.platform.organization.OrganizationDtos.CreateBusinessUnitRequest;
import com.rollingstone.scm.platform.organization.OrganizationDtos.CreateOrganizationRequest;
import com.rollingstone.scm.platform.organization.OrganizationDtos.OrganizationResponse;
import com.rollingstone.scm.platform.organization.OrganizationDtos.UpdateBusinessUnitRequest;
import com.rollingstone.scm.platform.organization.OrganizationDtos.UpdateOrganizationRequest;
import com.rollingstone.scm.platform.organization.OrganizationRepositories.BusinessUnitRepository;
import com.rollingstone.scm.platform.organization.OrganizationRepositories.OrganizationRepository;
import com.rollingstone.scm.platform.outbox.OutboxWriter;
import com.rollingstone.scm.platform.tenant.Tenant;
import com.rollingstone.scm.platform.tenant.TenantScope;

/**
 * Organization hierarchy and business units (MDM-002..005).
 *
 * <p>Hierarchy rules: an ENTERPRISE is always a root; a LEGAL_ENTITY sits under an ENTERPRISE or another
 * LEGAL_ENTITY; a DIVISION always has a parent. No cycles (A under B under A) - checked by walking up the tree,
 * because no database constraint can express it. An organization with active children or business units cannot be
 * deactivated.</p>
 */
@Service
@Transactional(readOnly = true)
public class OrganizationService {

    private final OrganizationRepository organizations;
    private final BusinessUnitRepository businessUnits;
    private final TenantScope scope;
    private final OutboxWriter outbox;

    public OrganizationService(OrganizationRepository organizations, BusinessUnitRepository businessUnits,
                               TenantScope scope, OutboxWriter outbox) {
        this.organizations = organizations;
        this.businessUnits = businessUnits;
        this.scope = scope;
        this.outbox = outbox;
    }

    // ------------------------------------------------------------------ organizations

    @PreAuthorize(Roles.CAN_READ)
    public List<OrganizationResponse> list(String tenantPublicId) {
        Tenant tenant = scope.require(tenantPublicId);
        List<Organization> all = organizations.findByTenantIdOrderByOrganizationCode(tenant.getId());
        Map<Long, String> publicIds = new HashMap<>();
        all.forEach(o -> publicIds.put(o.getId(), o.getPublicId()));
        return all.stream().map(o -> toResponse(o, publicIds.get(o.getParentOrganizationId()))).toList();
    }

    @PreAuthorize(Roles.CAN_READ)
    public OrganizationResponse get(String tenantPublicId, String organizationPublicId) {
        Tenant tenant = scope.require(tenantPublicId);
        return toResponse(tenant, findOrganization(tenant, organizationPublicId));
    }

    @PreAuthorize(Roles.CAN_MANAGE_TENANT_DATA)
    @Transactional
    public OrganizationResponse create(String tenantPublicId, CreateOrganizationRequest request) {
        Tenant tenant = scope.requireWritable(tenantPublicId);
        if (organizations.existsByTenantIdAndOrganizationCode(tenant.getId(), request.organizationCode())) {
            throw new ApiException.Conflict("ORGANIZATION_CODE_EXISTS",
                    "Organization code " + request.organizationCode() + " already exists in this tenant");
        }
        Organization parent = resolveParent(tenant, request.parentOrganizationId());
        validateHierarchy(request.organizationType(), parent);
        Organization org = organizations.saveAndFlush(new Organization(tenant.getId(), UUID.randomUUID().toString(),
                parent == null ? null : parent.getId(), request.organizationCode(), request.organizationName(),
                request.organizationType(), request.taxIdentifier(), request.countryCode()));
        publish(tenant, org, parent, "OrganizationCreated");
        return toResponse(org, parent == null ? null : parent.getPublicId());
    }

    @PreAuthorize(Roles.CAN_MANAGE_TENANT_DATA)
    @Transactional
    public OrganizationResponse update(String tenantPublicId, String organizationPublicId, UpdateOrganizationRequest request,
                                       long expectedVersion) {
        Tenant tenant = scope.requireWritable(tenantPublicId);
        Organization org = findOrganization(tenant, organizationPublicId);
        ETags.check("Organization", expectedVersion, org.getRowVersion());
        Organization parent = resolveParent(tenant, request.parentOrganizationId());
        validateHierarchy(request.organizationType(), parent);
        if (parent != null) {
            assertNoCycle(tenant, org, parent);
        }
        if (request.status() == Organization.Status.INACTIVE && org.getStatus() == Organization.Status.ACTIVE) {
            assertCanDeactivate(tenant, org);
        }
        org.update(parent == null ? null : parent.getId(), request.organizationName(), request.organizationType(),
                request.status(), request.taxIdentifier(), request.countryCode());
        organizations.saveAndFlush(org);
        publish(tenant, org, parent, "OrganizationUpdated");
        return toResponse(org, parent == null ? null : parent.getPublicId());
    }

    // ------------------------------------------------------------------ business units

    @PreAuthorize(Roles.CAN_READ)
    public List<BusinessUnitResponse> listBusinessUnits(String tenantPublicId, String organizationPublicId) {
        Tenant tenant = scope.require(tenantPublicId);
        Map<Long, String> orgIds = new HashMap<>();
        organizations.findByTenantIdOrderByOrganizationCode(tenant.getId()).forEach(o -> orgIds.put(o.getId(), o.getPublicId()));
        List<BusinessUnit> units = organizationPublicId == null
                ? businessUnits.findByTenantIdOrderByUnitCode(tenant.getId())
                : businessUnits.findByTenantIdAndOrganizationIdOrderByUnitCode(tenant.getId(),
                        findOrganization(tenant, organizationPublicId).getId());
        return units.stream().map(bu -> toResponse(bu, orgIds.get(bu.getOrganizationId()))).toList();
    }

    @PreAuthorize(Roles.CAN_READ)
    public BusinessUnitResponse getBusinessUnit(String tenantPublicId, String businessUnitPublicId) {
        Tenant tenant = scope.require(tenantPublicId);
        BusinessUnit bu = findBusinessUnit(tenant, businessUnitPublicId);
        return toResponse(bu, organizations.findById(bu.getOrganizationId()).map(Organization::getPublicId).orElse(null));
    }

    @PreAuthorize(Roles.CAN_MANAGE_TENANT_DATA)
    @Transactional
    public BusinessUnitResponse createBusinessUnit(String tenantPublicId, String organizationPublicId,
                                                   CreateBusinessUnitRequest request) {
        Tenant tenant = scope.requireWritable(tenantPublicId);
        Organization org = findOrganization(tenant, organizationPublicId);
        if (org.getStatus() != Organization.Status.ACTIVE) {
            throw new ApiException.BusinessRule("ORGANIZATION_INACTIVE",
                    "Business units can only be added to an ACTIVE organization");
        }
        if (businessUnits.existsByTenantIdAndOrganizationIdAndUnitCode(tenant.getId(), org.getId(), request.unitCode())) {
            throw new ApiException.Conflict("BUSINESS_UNIT_CODE_EXISTS",
                    "Business unit " + request.unitCode() + " already exists in organization " + org.getOrganizationCode());
        }
        BusinessUnit bu = businessUnits.saveAndFlush(new BusinessUnit(tenant.getId(), org.getId(), UUID.randomUUID().toString(),
                request.unitCode(), request.unitName()));
        publishUnit(tenant, bu, org, "BusinessUnitCreated");
        return toResponse(bu, org.getPublicId());
    }

    @PreAuthorize(Roles.CAN_MANAGE_TENANT_DATA)
    @Transactional
    public BusinessUnitResponse updateBusinessUnit(String tenantPublicId, String businessUnitPublicId,
                                                   UpdateBusinessUnitRequest request, long expectedVersion) {
        Tenant tenant = scope.requireWritable(tenantPublicId);
        BusinessUnit bu = findBusinessUnit(tenant, businessUnitPublicId);
        ETags.check("Business unit", expectedVersion, bu.getRowVersion());
        bu.update(request.unitName(), request.status());
        businessUnits.saveAndFlush(bu);
        Organization org = organizations.findById(bu.getOrganizationId()).orElseThrow();
        publishUnit(tenant, bu, org, "BusinessUnitUpdated");
        return toResponse(bu, org.getPublicId());
    }

    // ------------------------------------------------------------------ rules

    Organization findOrganization(Tenant tenant, String organizationPublicId) {
        return organizations.findByTenantIdAndPublicId(tenant.getId(), organizationPublicId)
                .orElseThrow(() -> new ApiException.NotFound("Organization", organizationPublicId));
    }

    private BusinessUnit findBusinessUnit(Tenant tenant, String businessUnitPublicId) {
        return businessUnits.findByTenantIdAndPublicId(tenant.getId(), businessUnitPublicId)
                .orElseThrow(() -> new ApiException.NotFound("Business unit", businessUnitPublicId));
    }

    private Organization resolveParent(Tenant tenant, String parentPublicId) {
        if (parentPublicId == null || parentPublicId.isBlank()) {
            return null;
        }
        Organization parent = organizations.findByTenantIdAndPublicId(tenant.getId(), parentPublicId)
                .orElseThrow(() -> new ApiException.BusinessRule("PARENT_NOT_FOUND",
                        "Parent organization " + parentPublicId + " does not exist in this tenant"));
        if (parent.getStatus() != Organization.Status.ACTIVE) {
            throw new ApiException.BusinessRule("PARENT_INACTIVE", "Parent organization " + parent.getOrganizationCode() + " is inactive");
        }
        return parent;
    }

    static void validateHierarchy(Organization.Type type, Organization parent) {
        switch (type) {
            case ENTERPRISE -> {
                if (parent != null) {
                    throw new ApiException.BusinessRule("ENTERPRISE_MUST_BE_ROOT", "An ENTERPRISE cannot have a parent organization");
                }
            }
            case LEGAL_ENTITY -> {
                if (parent == null || parent.getOrganizationType() == Organization.Type.DIVISION) {
                    throw new ApiException.BusinessRule("INVALID_PARENT",
                            "A LEGAL_ENTITY must sit under an ENTERPRISE or another LEGAL_ENTITY");
                }
            }
            case DIVISION -> {
                if (parent == null) {
                    throw new ApiException.BusinessRule("INVALID_PARENT", "A DIVISION must have a parent organization");
                }
            }
        }
    }

    /** Walks from the proposed parent up to the root; meeting the organization itself means a cycle. */
    private void assertNoCycle(Tenant tenant, Organization org, Organization proposedParent) {
        Set<Long> visited = new HashSet<>();
        Organization cursor = proposedParent;
        while (cursor != null) {
            if (cursor.getId().equals(org.getId())) {
                throw new ApiException.BusinessRule("ORGANIZATION_CYCLE",
                        "Organization " + org.getOrganizationCode() + " cannot be placed under itself or one of its descendants");
            }
            if (!visited.add(cursor.getId())) {
                throw new IllegalStateException("Corrupt organization hierarchy in tenant " + tenant.getTenantCode());
            }
            Long parentId = cursor.getParentOrganizationId();
            cursor = parentId == null ? null : organizations.findByTenantIdAndId(tenant.getId(), parentId).orElse(null);
        }
    }

    private void assertCanDeactivate(Tenant tenant, Organization org) {
        boolean activeChild = organizations.findByTenantIdOrderByOrganizationCode(tenant.getId()).stream()
                .anyMatch(o -> org.getId().equals(o.getParentOrganizationId()) && o.getStatus() == Organization.Status.ACTIVE);
        boolean activeUnit = businessUnits.findByTenantIdAndOrganizationIdOrderByUnitCode(tenant.getId(), org.getId()).stream()
                .anyMatch(bu -> bu.getStatus() == Organization.Status.ACTIVE);
        if (activeChild || activeUnit) {
            throw new ApiException.BusinessRule("ORGANIZATION_HAS_ACTIVE_CHILDREN",
                    "Deactivate the child organizations and business units of " + org.getOrganizationCode() + " first");
        }
    }

    private OrganizationResponse toResponse(Tenant tenant, Organization o) {
        String parent = o.getParentOrganizationId() == null ? null
                : organizations.findByTenantIdAndId(tenant.getId(), o.getParentOrganizationId()).map(Organization::getPublicId).orElse(null);
        return toResponse(o, parent);
    }

    private static OrganizationResponse toResponse(Organization o, String parentPublicId) {
        return new OrganizationResponse(o.getPublicId(), o.getOrganizationCode(), o.getOrganizationName(),
                o.getOrganizationType(), o.getStatus(), parentPublicId, o.getTaxIdentifier(), o.getCountryCode(),
                o.getCreatedAt(), o.getUpdatedAt(), o.getRowVersion());
    }

    private static BusinessUnitResponse toResponse(BusinessUnit bu, String organizationPublicId) {
        return new BusinessUnitResponse(bu.getPublicId(), organizationPublicId, bu.getUnitCode(), bu.getUnitName(),
                bu.getStatus(), bu.getCreatedAt(), bu.getRowVersion());
    }

    private void publish(Tenant tenant, Organization org, Organization parent, String eventType) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("organizationId", org.getPublicId());
        payload.put("organizationCode", org.getOrganizationCode());
        payload.put("organizationName", org.getOrganizationName());
        payload.put("organizationType", org.getOrganizationType().name());
        payload.put("status", org.getStatus().name());
        payload.put("parentOrganizationId", parent == null ? null : parent.getPublicId());
        payload.put("countryCode", org.getCountryCode());
        outbox.append(tenant.getPublicId(), "Organization", org.getPublicId(), org.getRowVersion(), eventType, payload);
    }

    private void publishUnit(Tenant tenant, BusinessUnit bu, Organization org, String eventType) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("businessUnitId", bu.getPublicId());
        payload.put("organizationId", org.getPublicId());
        payload.put("unitCode", bu.getUnitCode());
        payload.put("unitName", bu.getUnitName());
        payload.put("status", bu.getStatus().name());
        outbox.append(tenant.getPublicId(), "BusinessUnit", bu.getPublicId(), bu.getRowVersion(), eventType, payload);
    }
}
