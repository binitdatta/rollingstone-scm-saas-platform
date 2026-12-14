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
 * MDM-002 Enterprise master: the corporate group. Its base currency is checked against reference data and locked
 * while ACTIVE (every amount of the group is consolidated in it).
 */
@Component
public class EnterpriseHandler extends CodedHandler<Enterprise, Requests.EnterpriseRequest> {

    private final Enterprise.Repository repository;
    private final LegalEntity.Repository legalEntities;
    private final Organization.Repository organizations;
    private final DistributionNetwork.Repository networks;
    private final ReferenceDataClient reference;

    public EnterpriseHandler(Lookups lookups, Enterprise.Repository repository, LegalEntity.Repository legalEntities,
                             Organization.Repository organizations, DistributionNetwork.Repository networks, ReferenceDataClient reference) {
        super(lookups);
        this.repository = repository;
        this.legalEntities = legalEntities;
        this.organizations = organizations;
        this.networks = networks;
        this.reference = reference;
    }

    @Override public MasterType type() { return MasterType.ENTERPRISE; }
    @Override public Class<Requests.EnterpriseRequest> requestType() { return Requests.EnterpriseRequest.class; }
    @Override public Enterprise.Repository repository() { return repository; }
    @Override protected Enterprise newEntity(String tenantId, String code) { return new Enterprise(tenantId, code); }

    @Override
    protected List<FieldSpec> typeFields() {
        return List.of(
                FieldSpec.text("baseCurrency", "Base currency", true, "ISO 4217 code (USD); must be ACTIVE in reference data").locked(),
                FieldSpec.text("registrationNumber", "Group registration number", false, null));
    }

    @Override
    protected void applyFields(Enterprise e, Requests.EnterpriseRequest r) {
        if (!r.baseCurrency().equals(e.getBaseCurrency())) {
            reference.requireActive(e.getTenantId(), List.of(new Ref("CURRENCY", r.baseCurrency(), "baseCurrency")));
        }
        e.update(blankToNull(r.registrationNumber()), r.baseCurrency());
    }

    @Override
    protected void describe(Enterprise e, Map<String, Object> v) {
        v.put("baseCurrency", e.getBaseCurrency());
        v.put("registrationNumber", e.getRegistrationNumber());
    }

    @Override
    public long activeDependents(Enterprise e) {
        return legalEntities.countByTenantIdAndEnterpriseIdAndLifecycleStatus(e.getTenantId(), e.getId(), Lifecycle.ACTIVE)
                + organizations.countByTenantIdAndEnterpriseIdAndLifecycleStatus(e.getTenantId(), e.getId(), Lifecycle.ACTIVE)
                + networks.countByTenantIdAndEnterpriseIdAndLifecycleStatus(e.getTenantId(), e.getId(), Lifecycle.ACTIVE);
    }
}
