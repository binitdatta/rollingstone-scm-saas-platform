package com.rollingstone.scm.enterprise.catalog.handlers;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Component;

import com.rollingstone.scm.enterprise.catalog.CodedHandler;
import com.rollingstone.scm.enterprise.catalog.DetailHandler;
import com.rollingstone.scm.enterprise.catalog.FieldSpec;
import com.rollingstone.scm.enterprise.catalog.Lookups;
import com.rollingstone.scm.enterprise.catalog.MasterType;
import com.rollingstone.scm.enterprise.catalog.Requests;
import com.rollingstone.scm.enterprise.common.error.ApiException;
import com.rollingstone.scm.enterprise.model.*;
import com.rollingstone.scm.enterprise.model.GovernedEntity.Lifecycle;
import com.rollingstone.scm.enterprise.reference.ReferenceDataClient;
import com.rollingstone.scm.enterprise.reference.ReferenceDataClient.Ref;

/**
 * MDM-003 Organization master: the operating hierarchy of an enterprise (division > region > operations ...).
 * Parent and legal entity must belong to the same enterprise and the tree may not loop.
 */
@Component
public class OrganizationHandler extends CodedHandler<Organization, Requests.OrganizationRequest> {

    private final Organization.Repository repository;
    private final Enterprise.Repository enterprises;
    private final LegalEntity.Repository legalEntities;
    private final OrganizationType.Repository types;
    private final BusinessUnit.Repository businessUnits;
    private final Facility.Repository facilities;
    private final OrganizationFacility.Repository responsibilities;

    public OrganizationHandler(Lookups lookups, Organization.Repository repository, Enterprise.Repository enterprises,
                               LegalEntity.Repository legalEntities, OrganizationType.Repository types, BusinessUnit.Repository businessUnits,
                               Facility.Repository facilities, OrganizationFacility.Repository responsibilities) {
        super(lookups);
        this.repository = repository;
        this.enterprises = enterprises;
        this.legalEntities = legalEntities;
        this.types = types;
        this.businessUnits = businessUnits;
        this.facilities = facilities;
        this.responsibilities = responsibilities;
    }

    @Override public MasterType type() { return MasterType.ORGANIZATION; }
    @Override public Class<Requests.OrganizationRequest> requestType() { return Requests.OrganizationRequest.class; }
    @Override public Organization.Repository repository() { return repository; }
    @Override protected Organization newEntity(String tenantId, String code) { return new Organization(tenantId, code); }

    @Override
    protected List<FieldSpec> typeFields() {
        return List.of(
                FieldSpec.ref("enterpriseCode", "Enterprise", MasterType.ENTERPRISE, null).fixed(),
                FieldSpec.ref("organizationTypeCode", "Organization type", MasterType.ORGANIZATION_TYPE, "DIVISION, REGION, OPERATIONS ..."),
                FieldSpec.ref("parentCode", "Parent organization", MasterType.ORGANIZATION, "Empty for a top-level unit").optional(),
                FieldSpec.ref("legalEntityCode", "Legal entity", MasterType.LEGAL_ENTITY, "The company that employs and contracts for it").optional());
    }

    @Override
    protected void applyFields(Organization e, Requests.OrganizationRequest r) {
        String t = e.getTenantId();
        Enterprise enterprise = lookups.require(enterprises, t, r.enterpriseCode(), MasterType.ENTERPRISE, "enterpriseCode");
        OrganizationType type = lookups.require(types, t, r.organizationTypeCode(), MasterType.ORGANIZATION_TYPE, "organizationTypeCode");
        Long legalEntityId = null;
        if (r.legalEntityCode() != null && !r.legalEntityCode().isBlank()) {
            LegalEntity le = lookups.require(legalEntities, t, r.legalEntityCode(), MasterType.LEGAL_ENTITY, "legalEntityCode");
            if (!le.getEnterpriseId().equals(enterprise.getId())) {
                throw new ApiException.BusinessRule("LEGAL_ENTITY_OTHER_ENTERPRISE", "Legal entity " + le.getCode() + " belongs to another enterprise");
            }
            legalEntityId = le.getId();
        }
        Long parentId = null;
        if (r.parentCode() != null && !r.parentCode().isBlank()) {
            Organization parent = lookups.require(repository, t, r.parentCode(), MasterType.ORGANIZATION, "parentCode");
            if (!parent.getEnterpriseId().equals(enterprise.getId())) {
                throw new ApiException.BusinessRule("PARENT_OTHER_ENTERPRISE", "Parent " + parent.getCode() + " belongs to another enterprise");
            }
            for (Organization p = parent; p != null; p = p.getParentId() == null ? null : repository.findById(p.getParentId()).orElse(null)) {
                if (p.getId().equals(e.getId()) || p.getCode().equals(e.getCode())) {
                    throw new ApiException.BusinessRule("HIERARCHY_CYCLE", "Organization " + e.getCode() + " cannot be placed under "
                            + parent.getCode() + ": that would make it its own ancestor");
                }
            }
            parentId = parent.getId();
        }
        e.update(enterprise.getId(), legalEntityId, type.getId(), parentId);
    }

    @Override
    protected void describe(Organization e, Map<String, Object> v) {
        v.put("enterpriseCode", lookups.code(enterprises, e.getEnterpriseId()));
        v.put("organizationTypeCode", lookups.code(types, e.getOrganizationTypeId()));
        v.put("parentCode", lookups.code(repository, e.getParentId()));
        v.put("legalEntityCode", lookups.code(legalEntities, e.getLegalEntityId()));
    }

    @Override
    public List<GovernedEntity> parents(Organization e) {
        List<GovernedEntity> p = new ArrayList<>();
        p.add(enterprises.findById(e.getEnterpriseId()).orElseThrow());
        p.add(types.findById(e.getOrganizationTypeId()).orElseThrow());
        if (e.getParentId() != null) {
            p.add(repository.findById(e.getParentId()).orElseThrow());
        }
        if (e.getLegalEntityId() != null) {
            p.add(legalEntities.findById(e.getLegalEntityId()).orElseThrow());
        }
        return p;
    }

    @Override
    public long activeDependents(Organization e) {
        String t = e.getTenantId();
        return repository.countByTenantIdAndParentIdAndLifecycleStatus(t, e.getId(), Lifecycle.ACTIVE)
                + businessUnits.countByTenantIdAndOrganizationIdAndLifecycleStatus(t, e.getId(), Lifecycle.ACTIVE)
                + facilities.countByTenantIdAndOrganizationIdAndLifecycleStatus(t, e.getId(), Lifecycle.ACTIVE)
                + responsibilities.countByTenantIdAndOrganizationIdAndLifecycleStatus(t, e.getId(), Lifecycle.ACTIVE);
    }
}
