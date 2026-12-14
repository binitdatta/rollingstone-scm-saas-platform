package com.rollingstone.scm.reference.catalog.handlers;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Component;

import com.rollingstone.scm.reference.catalog.FieldSpec;
import com.rollingstone.scm.reference.catalog.Lookups;
import com.rollingstone.scm.reference.catalog.RefType;
import com.rollingstone.scm.reference.catalog.ReferenceHandler;
import com.rollingstone.scm.reference.catalog.Requests;
import com.rollingstone.scm.reference.common.error.ApiException;
import com.rollingstone.scm.reference.model.GovernedEntity;
import com.rollingstone.scm.reference.model.UnitOfMeasure;
import com.rollingstone.scm.reference.model.UomConversion;

/**
 * Conversion factors between two units of the same dimension, stored as an exact fraction
 * (1 LB = 45359237 / 100000000 KG). Only one direction is stored: the reverse is derived, so the two can never
 * disagree. The units are fixed after create; the factor is locked once ACTIVE.
 */
@Component
public class UomConversionHandler extends ReferenceHandler<UomConversion, Requests.UomConversionRequest> {

    private final UomConversion.Repository repository;
    private final UnitOfMeasure.Repository units;
    private final Lookups lookups;

    public UomConversionHandler(UomConversion.Repository repository, UnitOfMeasure.Repository units, Lookups lookups) {
        this.repository = repository;
        this.units = units;
        this.lookups = lookups;
    }

    @Override
    public RefType type() {
        return RefType.UOM_CONVERSION;
    }

    @Override
    public Class<Requests.UomConversionRequest> requestType() {
        return Requests.UomConversionRequest.class;
    }

    @Override
    public UomConversion.Repository repository() {
        return repository;
    }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.ref("fromUom", "From unit", RefType.UNIT_OF_MEASURE, "1 of this unit ...").fixed(),
                FieldSpec.ref("toUom", "To unit", RefType.UNIT_OF_MEASURE, "... equals numerator / denominator of this unit").fixed(),
                FieldSpec.decimal("numerator", "Numerator", true, "e.g. 45359237 for LB -> KG").locked(),
                FieldSpec.decimal("denominator", "Denominator", true, "e.g. 100000000 (keeps the factor exact)").locked());
    }

    @Override
    public UomConversion create(String tenantId, Requests.UomConversionRequest r) {
        UnitOfMeasure from = lookups.require(units, tenantId, r.fromUom(), RefType.UNIT_OF_MEASURE, "fromUom");
        UnitOfMeasure to = lookups.require(units, tenantId, r.toUom(), RefType.UNIT_OF_MEASURE, "toUom");
        if (from.getId().equals(to.getId())) {
            throw new ApiException.BusinessRule("SAME_UNIT", "A conversion needs two different units");
        }
        if (!from.getDimensionId().equals(to.getDimensionId())) {
            throw new ApiException.BusinessRule("DIMENSION_MISMATCH",
                    from.getCode() + " and " + to.getCode() + " measure different things and cannot be converted");
        }
        if (repository.findByTenantIdAndFromUomIdAndToUomId(tenantId, from.getId(), to.getId()).isPresent()) {
            throw new ApiException.Conflict("CONVERSION_EXISTS", "A conversion " + from.getCode() + " -> " + to.getCode() + " already exists");
        }
        if (repository.findByTenantIdAndFromUomIdAndToUomId(tenantId, to.getId(), from.getId()).isPresent()) {
            throw new ApiException.Conflict("CONVERSION_EXISTS_IN_REVERSE", "A conversion " + to.getCode() + " -> " + from.getCode()
                    + " already exists; the reverse is derived from it");
        }
        UomConversion c = new UomConversion(tenantId);
        c.update(from.getId(), to.getId(), r.numerator(), r.denominator());
        return c;
    }

    @Override
    public void apply(UomConversion c, Requests.UomConversionRequest r) {
        String from = lookups.code(units, c.getFromUomId());
        String to = lookups.code(units, c.getToUomId());
        if ((r.fromUom() != null && !r.fromUom().equals(from)) || (r.toUom() != null && !r.toUom().equals(to))) {
            throw new ApiException.BusinessRule("FIELD_IMMUTABLE", "The units of a conversion cannot change; create a new conversion");
        }
        c.update(c.getFromUomId(), c.getToUomId(), r.numerator(), r.denominator());
    }

    @Override
    protected void describe(UomConversion c, Map<String, Object> v) {
        v.put("fromUom", lookups.code(units, c.getFromUomId()));
        v.put("toUom", lookups.code(units, c.getToUomId()));
        v.put("numerator", c.getNumerator() == null ? null : c.getNumerator().stripTrailingZeros().toPlainString());
        v.put("denominator", c.getDenominator() == null ? null : c.getDenominator().stripTrailingZeros().toPlainString());
    }

    @Override
    public List<GovernedEntity> parents(UomConversion c) {
        return List.of(units.findById(c.getFromUomId()).orElseThrow(), units.findById(c.getToUomId()).orElseThrow());
    }

    @Override
    public Optional<UomConversion> find(String tenantId, String key) {
        return parseId(key).flatMap(id -> repository.findByTenantIdAndId(tenantId, id));
    }

    @Override
    public Page<UomConversion> search(String tenantId, GovernedEntity.Lifecycle status, String q, Pageable pageable) {
        Pageable sorted = PageRequest.of(pageable.getPageNumber(), pageable.getPageSize(), Sort.by("id"));
        return status == null ? repository.findByTenantId(tenantId, sorted)
                : repository.findByTenantIdAndLifecycleStatus(tenantId, status, sorted);
    }

    @Override
    public String key(UomConversion c) {
        return String.valueOf(c.getId());
    }

    @Override
    public String summary(UomConversion c) {
        return "1 " + lookups.code(units, c.getFromUomId()) + " = " + c.getNumerator().stripTrailingZeros().toPlainString()
                + "/" + c.getDenominator().stripTrailingZeros().toPlainString() + " " + lookups.code(units, c.getToUomId());
    }

    static Optional<Long> parseId(String key) {
        try {
            return Optional.of(Long.parseLong(key));
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
    }
}
