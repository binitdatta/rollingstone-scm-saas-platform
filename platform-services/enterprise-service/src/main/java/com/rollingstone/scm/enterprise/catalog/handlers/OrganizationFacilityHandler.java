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

/** What an organization is responsible for at a facility. Organization and facility must be in the same enterprise. */
@Component
public class OrganizationFacilityHandler extends DetailHandler<OrganizationFacility, Requests.OrganizationFacilityRequest> {

    public static final List<String> RESPONSIBILITIES = List.of("OPERATES", "OWNS", "PLANS", "SERVES", "MAINTAINS");

    private final OrganizationFacility.Repository repository;
    private final Organization.Repository organizations;
    private final Facility.Repository facilities;

    public OrganizationFacilityHandler(Lookups lookups, OrganizationFacility.Repository repository, Organization.Repository organizations,
                                       Facility.Repository facilities) {
        super(lookups);
        this.repository = repository;
        this.organizations = organizations;
        this.facilities = facilities;
    }

    @Override public MasterType type() { return MasterType.ORGANIZATION_FACILITY; }
    @Override public Class<Requests.OrganizationFacilityRequest> requestType() { return Requests.OrganizationFacilityRequest.class; }
    @Override public OrganizationFacility.Repository repository() { return repository; }
    @Override public boolean updatable() { return false; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.ref("organizationCode", "Organization", MasterType.ORGANIZATION, null).fixed(),
                FieldSpec.options("responsibility", "Responsibility", RESPONSIBILITIES, null).fixed(),
                FieldSpec.ref("facilityCode", "Facility", MasterType.FACILITY, null).fixed());
    }

    @Override
    public OrganizationFacility create(String tenantId, Requests.OrganizationFacilityRequest r) {
        Organization o = lookups.require(organizations, tenantId, r.organizationCode(), MasterType.ORGANIZATION, "organizationCode");
        Facility f = lookups.require(facilities, tenantId, r.facilityCode(), MasterType.FACILITY, "facilityCode");
        if (!RESPONSIBILITIES.contains(r.responsibility())) {
            throw new ApiException.BusinessRule("UNKNOWN_RESPONSIBILITY", "responsibility must be one of " + RESPONSIBILITIES);
        }
        Organization operator = organizations.findById(f.getOrganizationId()).orElseThrow();
        if (!operator.getEnterpriseId().equals(o.getEnterpriseId())) {
            throw new ApiException.BusinessRule("ORGANIZATION_OUTSIDE_ENTERPRISE", o.getCode() + " and " + f.getCode() + " belong to different enterprises");
        }
        if (repository.findByTenantIdAndOrganizationIdAndFacilityIdAndResponsibility(tenantId, o.getId(), f.getId(), r.responsibility()).isPresent()) {
            throw new ApiException.Conflict("RESPONSIBILITY_EXISTS", o.getCode() + " " + r.responsibility() + " " + f.getCode() + " already exists");
        }
        OrganizationFacility of = new OrganizationFacility(tenantId);
        of.update(o.getId(), f.getId(), r.responsibility());
        return of;
    }

    @Override
    public void apply(OrganizationFacility of, Requests.OrganizationFacilityRequest r) {
        throw new ApiException.BusinessRule("NOT_UPDATABLE", "A responsibility has nothing to edit; deactivate it and create another");
    }

    @Override
    protected void describe(OrganizationFacility of, Map<String, Object> v) {
        v.put("organizationCode", lookups.code(organizations, of.getOrganizationId()));
        v.put("responsibility", of.getResponsibility());
        v.put("facilityCode", lookups.code(facilities, of.getFacilityId()));
    }

    @Override
    public List<GovernedEntity> parents(OrganizationFacility of) {
        return List.of(organizations.findById(of.getOrganizationId()).orElseThrow(), facilities.findById(of.getFacilityId()).orElseThrow());
    }

    @Override
    public String summary(OrganizationFacility of) {
        return lookups.code(organizations, of.getOrganizationId()) + " " + of.getResponsibility() + " " + lookups.code(facilities, of.getFacilityId());
    }
}
