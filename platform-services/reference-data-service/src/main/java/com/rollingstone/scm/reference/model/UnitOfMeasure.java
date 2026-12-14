package com.rollingstone.scm.reference.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/** A unit of measure such as EA, KG or L, with the decimals a quantity in this unit may carry. */
@Entity
@Table(name = "unit_of_measure")
public class UnitOfMeasure extends CodedEntity {

    @Column(name = "dimension_id", nullable = false)
    private Long dimensionId;

    @Column(name = "symbol", nullable = false, length = 24)
    private String symbol;

    @Column(name = "decimal_places", nullable = false, columnDefinition = "tinyint unsigned")
    private Integer decimalPlaces;

    protected UnitOfMeasure() {
    }

    public UnitOfMeasure(String tenantId, String code) {
        super(tenantId, code);
    }

    public void update(Long dimensionId, String symbol, int decimalPlaces) {
        this.dimensionId = dimensionId;
        this.symbol = symbol;
        this.decimalPlaces = decimalPlaces;
    }

    public Long getDimensionId() { return dimensionId; }
    public String getSymbol() { return symbol; }
    public int getDecimalPlaces() { return decimalPlaces; }

    public interface Repository extends CodedRepository<UnitOfMeasure> {
        long countByTenantIdAndDimensionIdAndLifecycleStatus(String tenantId, Long dimensionId, GovernedEntity.Lifecycle status);
    }
}
