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

/** Kind of facility; the template brings DC, WAREHOUSE, CROSS_DOCK, STORE, PLANT, RETURNS_CENTER, OFFICE. Deactivation is refused while an ACTIVE record uses it. */
@Component
public class FacilityTypeHandler extends CodedHandler<FacilityType, Requests.SimpleRequest> {

    private final FacilityType.Repository repository;
    private final Facility.Repository facilities;

    public FacilityTypeHandler(Lookups lookups, FacilityType.Repository repository, Facility.Repository facilities) {
        super(lookups);
        this.repository = repository;
        this.facilities = facilities;
    }

    @Override public MasterType type() { return MasterType.FACILITY_TYPE; }
    @Override public Class<Requests.SimpleRequest> requestType() { return Requests.SimpleRequest.class; }
    @Override public FacilityType.Repository repository() { return repository; }
    @Override protected FacilityType newEntity(String tenantId, String code) { return new FacilityType(tenantId, code); }
    @Override protected List<FieldSpec> typeFields() { return List.of(); }
    @Override protected void applyFields(FacilityType e, Requests.SimpleRequest r) { }
    @Override protected void describe(FacilityType e, Map<String, Object> v) { }

    @Override
    public long activeDependents(FacilityType e) {
        return facilities.countByTenantIdAndFacilityTypeIdAndLifecycleStatus(e.getTenantId(), e.getId(), Lifecycle.ACTIVE);
    }
}
