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

/** A named set of facilities that work together; members are added with network-facilities. */
@Component
public class DistributionNetworkHandler extends CodedHandler<DistributionNetwork, Requests.DistributionNetworkRequest> {

    private final DistributionNetwork.Repository repository;
    private final Enterprise.Repository enterprises;
    private final NetworkFacility.Repository members;

    public DistributionNetworkHandler(Lookups lookups, DistributionNetwork.Repository repository, Enterprise.Repository enterprises,
                                      NetworkFacility.Repository members) {
        super(lookups);
        this.repository = repository;
        this.enterprises = enterprises;
        this.members = members;
    }

    @Override public MasterType type() { return MasterType.DISTRIBUTION_NETWORK; }
    @Override public Class<Requests.DistributionNetworkRequest> requestType() { return Requests.DistributionNetworkRequest.class; }
    @Override public DistributionNetwork.Repository repository() { return repository; }
    @Override protected DistributionNetwork newEntity(String tenantId, String code) { return new DistributionNetwork(tenantId, code); }

    @Override
    protected List<FieldSpec> typeFields() {
        return List.of(FieldSpec.ref("enterpriseCode", "Enterprise", MasterType.ENTERPRISE, null).fixed());
    }

    @Override
    protected void applyFields(DistributionNetwork e, Requests.DistributionNetworkRequest r) {
        e.update(lookups.require(enterprises, e.getTenantId(), r.enterpriseCode(), MasterType.ENTERPRISE, "enterpriseCode").getId());
    }

    @Override
    protected void describe(DistributionNetwork e, Map<String, Object> v) {
        v.put("enterpriseCode", lookups.code(enterprises, e.getEnterpriseId()));
    }

    @Override
    public List<GovernedEntity> parents(DistributionNetwork e) {
        return List.of(enterprises.findById(e.getEnterpriseId()).orElseThrow());
    }

    @Override
    public long activeDependents(DistributionNetwork e) {
        return members.countByTenantIdAndNetworkIdAndLifecycleStatus(e.getTenantId(), e.getId(), Lifecycle.ACTIVE);
    }
}
