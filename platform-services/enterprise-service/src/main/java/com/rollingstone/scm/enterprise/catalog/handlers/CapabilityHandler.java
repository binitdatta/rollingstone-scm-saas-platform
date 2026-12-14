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

/** What a facility can do (COLD_STORAGE, HAZMAT ...); assigned to facilities with facility-capabilities. Deactivation is refused while an ACTIVE record uses it. */
@Component
public class CapabilityHandler extends CodedHandler<Capability, Requests.SimpleRequest> {

    private final Capability.Repository repository;
    private final FacilityCapability.Repository assignments;

    public CapabilityHandler(Lookups lookups, Capability.Repository repository, FacilityCapability.Repository assignments) {
        super(lookups);
        this.repository = repository;
        this.assignments = assignments;
    }

    @Override public MasterType type() { return MasterType.CAPABILITY; }
    @Override public Class<Requests.SimpleRequest> requestType() { return Requests.SimpleRequest.class; }
    @Override public Capability.Repository repository() { return repository; }
    @Override protected Capability newEntity(String tenantId, String code) { return new Capability(tenantId, code); }
    @Override protected List<FieldSpec> typeFields() { return List.of(); }
    @Override protected void applyFields(Capability e, Requests.SimpleRequest r) { }
    @Override protected void describe(Capability e, Map<String, Object> v) { }

    @Override
    public long activeDependents(Capability e) {
        return assignments.countByTenantIdAndCapabilityIdAndLifecycleStatus(e.getTenantId(), e.getId(), Lifecycle.ACTIVE);
    }
}
