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
import com.rollingstone.scm.reference.model.UomConversion;
import com.rollingstone.scm.reference.model.UomDimension;

/** Units of measure. Dimension and decimals are locked once ACTIVE (stored quantities depend on them). */
@Component
public class UnitOfMeasureHandler extends CodedHandler<UnitOfMeasure, Requests.UnitOfMeasureRequest> {

    private final UnitOfMeasure.Repository repository;
    private final UomDimension.Repository dimensions;
    private final UomConversion.Repository conversions;

    public UnitOfMeasureHandler(Lookups lookups, UnitOfMeasure.Repository repository, UomDimension.Repository dimensions, UomConversion.Repository conversions) {
        super(lookups);
        this.repository = repository;
        this.dimensions = dimensions;
        this.conversions = conversions;
    }

    @Override
    public RefType type() {
        return RefType.UNIT_OF_MEASURE;
    }

    @Override
    public Class<Requests.UnitOfMeasureRequest> requestType() {
        return Requests.UnitOfMeasureRequest.class;
    }

    @Override
    public UnitOfMeasure.Repository repository() {
        return repository;
    }

    @Override
    protected UnitOfMeasure newEntity(String tenantId, String code) {
        return new UnitOfMeasure(tenantId, code);
    }

    @Override
    protected List<FieldSpec> typeFields() {
        return List.of(
                FieldSpec.ref("dimensionCode", "Dimension", RefType.UOM_DIMENSION, "What the unit measures").locked(),
                FieldSpec.text("symbol", "Symbol", true, "Shown next to quantities, e.g. kg"),
                FieldSpec.number("decimalPlaces", "Decimal places", true, "0-9: how precise a quantity in this unit may be").locked());
    }

    @Override
    protected void applyFields(UnitOfMeasure e, Requests.UnitOfMeasureRequest r) {
        UomDimension dimension = lookups.require(dimensions, e.getTenantId(), r.dimensionCode(), RefType.UOM_DIMENSION, "dimensionCode");
        e.update(dimension.getId(), r.symbol().trim(), r.decimalPlaces());
    }

    @Override
    protected void describe(UnitOfMeasure e, Map<String, Object> v) {
        v.put("dimensionCode", lookups.code(dimensions, e.getDimensionId()));
        v.put("symbol", e.getSymbol());
        v.put("decimalPlaces", e.getDecimalPlaces());
    }

    @Override
    public List<GovernedEntity> parents(UnitOfMeasure e) {
        return List.of(dimensions.findById(e.getDimensionId()).orElseThrow());
    }

    @Override
    public long activeDependents(UnitOfMeasure e) {
        return conversions.countUsing(e.getTenantId(), e.getId(), GovernedEntity.Lifecycle.ACTIVE);
    }
}
