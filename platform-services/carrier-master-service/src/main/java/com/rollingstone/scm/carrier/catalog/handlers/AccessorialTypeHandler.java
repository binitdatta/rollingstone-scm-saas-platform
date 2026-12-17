package com.rollingstone.scm.carrier.catalog.handlers;

import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Component;

import com.rollingstone.scm.carrier.catalog.CodedHandler;
import com.rollingstone.scm.carrier.catalog.FieldSpec;
import com.rollingstone.scm.carrier.catalog.Lookups;
import com.rollingstone.scm.carrier.catalog.MasterType;
import com.rollingstone.scm.carrier.catalog.Requests;
import com.rollingstone.scm.carrier.model.AccessorialType;
import com.rollingstone.scm.carrier.model.CarrierAccessorialRate;
import com.rollingstone.scm.carrier.model.GovernedEntity;

/** An extra service a carrier may charge for (template type): liftgate, residential, appointment, detention ... */
@Component
public class AccessorialTypeHandler extends CodedHandler<AccessorialType, Requests.SimpleRequest> {

    private final AccessorialType.Repository repository;
    private final CarrierAccessorialRate.Repository rates;

    public AccessorialTypeHandler(Lookups lookups, AccessorialType.Repository repository, CarrierAccessorialRate.Repository rates) {
        super(lookups);
        this.repository = repository;
        this.rates = rates;
    }

    @Override public MasterType type() { return MasterType.ACCESSORIAL_TYPE; }
    @Override public Class<Requests.SimpleRequest> requestType() { return Requests.SimpleRequest.class; }
    @Override public AccessorialType.Repository repository() { return repository; }
    @Override protected AccessorialType newEntity(String tenantId, String code) { return new AccessorialType(tenantId, code); }
    @Override protected List<FieldSpec> typeFields() { return List.of(); }
    @Override protected void applyFields(AccessorialType e, Requests.SimpleRequest r) { }
    @Override protected void describe(AccessorialType e, Map<String, Object> v) { }

    @Override
    public long activeDependents(AccessorialType t) {
        return rates.findByTenantIdAndAccessorialId(t.getTenantId(), t.getId()).stream().filter(GovernedEntity::isActive).count();
    }
}
