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

/** MDM-004 Business unit: a division or profit center inside an organization. Moving it to another organization is locked while ACTIVE. */
@Component
public class BusinessUnitHandler extends CodedHandler<BusinessUnit, Requests.BusinessUnitRequest> {

    private final BusinessUnit.Repository repository;
    private final Organization.Repository organizations;
    private final CostCenter.Repository costCenters;

    public BusinessUnitHandler(Lookups lookups, BusinessUnit.Repository repository, Organization.Repository organizations,
                               CostCenter.Repository costCenters) {
        super(lookups);
        this.repository = repository;
        this.organizations = organizations;
        this.costCenters = costCenters;
    }

    @Override public MasterType type() { return MasterType.BUSINESS_UNIT; }
    @Override public Class<Requests.BusinessUnitRequest> requestType() { return Requests.BusinessUnitRequest.class; }
    @Override public BusinessUnit.Repository repository() { return repository; }
    @Override protected BusinessUnit newEntity(String tenantId, String code) { return new BusinessUnit(tenantId, code); }

    @Override
    protected List<FieldSpec> typeFields() {
        return List.of(FieldSpec.ref("organizationCode", "Organization", MasterType.ORGANIZATION, null).locked());
    }

    @Override
    protected void applyFields(BusinessUnit e, Requests.BusinessUnitRequest r) {
        e.update(lookups.require(organizations, e.getTenantId(), r.organizationCode(), MasterType.ORGANIZATION, "organizationCode").getId());
    }

    @Override
    protected void describe(BusinessUnit e, Map<String, Object> v) {
        v.put("organizationCode", lookups.code(organizations, e.getOrganizationId()));
    }

    @Override
    public List<GovernedEntity> parents(BusinessUnit e) {
        return List.of(organizations.findById(e.getOrganizationId()).orElseThrow());
    }

    @Override
    public long activeDependents(BusinessUnit e) {
        return costCenters.countByTenantIdAndBusinessUnitIdAndLifecycleStatus(e.getTenantId(), e.getId(), Lifecycle.ACTIVE);
    }
}
