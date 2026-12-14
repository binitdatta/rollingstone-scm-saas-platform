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

/** Kind of organization unit; the template brings DIVISION, REGION, OPERATIONS, SALES, PROCUREMENT, SHARED_SERVICES. Deactivation is refused while an ACTIVE record uses it. */
@Component
public class OrganizationTypeHandler extends CodedHandler<OrganizationType, Requests.SimpleRequest> {

    private final OrganizationType.Repository repository;
    private final Organization.Repository organizations;

    public OrganizationTypeHandler(Lookups lookups, OrganizationType.Repository repository, Organization.Repository organizations) {
        super(lookups);
        this.repository = repository;
        this.organizations = organizations;
    }

    @Override public MasterType type() { return MasterType.ORGANIZATION_TYPE; }
    @Override public Class<Requests.SimpleRequest> requestType() { return Requests.SimpleRequest.class; }
    @Override public OrganizationType.Repository repository() { return repository; }
    @Override protected OrganizationType newEntity(String tenantId, String code) { return new OrganizationType(tenantId, code); }
    @Override protected List<FieldSpec> typeFields() { return List.of(); }
    @Override protected void applyFields(OrganizationType e, Requests.SimpleRequest r) { }
    @Override protected void describe(OrganizationType e, Map<String, Object> v) { }

    @Override
    public long activeDependents(OrganizationType e) {
        return organizations.countByTenantIdAndOrganizationTypeIdAndLifecycleStatus(e.getTenantId(), e.getId(), Lifecycle.ACTIVE);
    }
}
