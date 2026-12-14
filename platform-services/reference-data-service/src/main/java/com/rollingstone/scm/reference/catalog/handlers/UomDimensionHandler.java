package com.rollingstone.scm.reference.catalog.handlers;

import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;
import com.rollingstone.scm.reference.catalog.CodedHandler;
import com.rollingstone.scm.reference.catalog.FieldSpec;
import com.rollingstone.scm.reference.catalog.Lookups;
import com.rollingstone.scm.reference.catalog.RefType;
import com.rollingstone.scm.reference.catalog.Requests;
import com.rollingstone.scm.reference.model.GovernedEntity;
import com.rollingstone.scm.reference.model.UnitOfMeasure;
import com.rollingstone.scm.reference.model.UomDimension;

/** What units measure (COUNT, MASS ...). Conversions are only allowed inside one dimension. */
@Component
public class UomDimensionHandler extends CodedHandler<UomDimension, Requests.UomDimensionRequest> {

    private final UomDimension.Repository repository;
    private final UnitOfMeasure.Repository units;

    public UomDimensionHandler(Lookups lookups, UomDimension.Repository repository, UnitOfMeasure.Repository units) {
        super(lookups);
        this.repository = repository;
        this.units = units;
    }

    @Override
    public RefType type() {
        return RefType.UOM_DIMENSION;
    }

    @Override
    public Class<Requests.UomDimensionRequest> requestType() {
        return Requests.UomDimensionRequest.class;
    }

    @Override
    public UomDimension.Repository repository() {
        return repository;
    }

    @Override
    protected UomDimension newEntity(String tenantId, String code) {
        return new UomDimension(tenantId, code);
    }

    @Override
    protected List<FieldSpec> typeFields() {
        return List.of();
    }

    @Override
    protected void applyFields(UomDimension e, Requests.UomDimensionRequest r) {
    }

    @Override
    protected void describe(UomDimension e, Map<String, Object> v) {
    }

    @Override
    public long activeDependents(UomDimension e) {
        return units.countByTenantIdAndDimensionIdAndLifecycleStatus(e.getTenantId(), e.getId(), GovernedEntity.Lifecycle.ACTIVE);
    }
}
