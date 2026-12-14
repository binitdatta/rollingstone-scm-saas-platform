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

/** MDM-006 Cost center: where costs are booked. Its finance-system code is unique in the tenant. */
@Component
public class CostCenterHandler extends CodedHandler<CostCenter, Requests.CostCenterRequest> {

    private final CostCenter.Repository repository;
    private final BusinessUnit.Repository businessUnits;

    public CostCenterHandler(Lookups lookups, CostCenter.Repository repository, BusinessUnit.Repository businessUnits) {
        super(lookups);
        this.repository = repository;
        this.businessUnits = businessUnits;
    }

    @Override public MasterType type() { return MasterType.COST_CENTER; }
    @Override public Class<Requests.CostCenterRequest> requestType() { return Requests.CostCenterRequest.class; }
    @Override public CostCenter.Repository repository() { return repository; }
    @Override protected CostCenter newEntity(String tenantId, String code) { return new CostCenter(tenantId, code); }

    @Override
    protected List<FieldSpec> typeFields() {
        return List.of(
                FieldSpec.ref("businessUnitCode", "Business unit", MasterType.BUSINESS_UNIT, null).locked(),
                FieldSpec.text("externalFinanceCode", "Finance system code", false, "The cost center id in the ERP / general ledger").locked());
    }

    @Override
    protected void applyFields(CostCenter e, Requests.CostCenterRequest r) {
        BusinessUnit bu = lookups.require(businessUnits, e.getTenantId(), r.businessUnitCode(), MasterType.BUSINESS_UNIT, "businessUnitCode");
        String finance = blankToNull(r.externalFinanceCode());
        if (finance != null) {
            unique(repository.findFirstByTenantIdAndExternalFinanceCode(e.getTenantId(), finance), e, "externalFinanceCode", finance);
        }
        e.update(bu.getId(), finance);
    }

    @Override
    protected void describe(CostCenter e, Map<String, Object> v) {
        v.put("businessUnitCode", lookups.code(businessUnits, e.getBusinessUnitId()));
        v.put("externalFinanceCode", e.getExternalFinanceCode());
    }

    @Override
    public List<GovernedEntity> parents(CostCenter e) {
        return List.of(businessUnits.findById(e.getBusinessUnitId()).orElseThrow());
    }
}
