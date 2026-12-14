package com.rollingstone.scm.reference.model;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/** Exact conversion factor: quantity in {@code to} = quantity in {@code from} x numerator / denominator. */
@Entity
@Table(name = "uom_conversion")
public class UomConversion extends GovernedEntity {

    @Column(name = "from_uom_id", nullable = false)
    private Long fromUomId;

    @Column(name = "to_uom_id", nullable = false)
    private Long toUomId;

    @Column(name = "numerator", nullable = false, precision = 24, scale = 9)
    private BigDecimal numerator;

    @Column(name = "denominator", nullable = false, precision = 24, scale = 9)
    private BigDecimal denominator;

    protected UomConversion() {
    }

    public UomConversion(String tenantId) {
        super(tenantId);
    }

    public void update(Long fromUomId, Long toUomId, BigDecimal numerator, BigDecimal denominator) {
        this.fromUomId = fromUomId;
        this.toUomId = toUomId;
        this.numerator = numerator;
        this.denominator = denominator;
    }

    public Long getFromUomId() { return fromUomId; }
    public Long getToUomId() { return toUomId; }
    public BigDecimal getNumerator() { return numerator; }
    public BigDecimal getDenominator() { return denominator; }

    public interface Repository extends GovernedRepository<UomConversion> {
        Optional<UomConversion> findByTenantIdAndFromUomIdAndToUomId(String tenantId, Long fromUomId, Long toUomId);

        List<UomConversion> findByTenantId(String tenantId);

        @org.springframework.data.jpa.repository.Query("select count(c) from UomConversion c where c.tenantId = :tenantId"
                + " and (c.fromUomId = :uomId or c.toUomId = :uomId) and c.lifecycleStatus = :status")
        long countUsing(@org.springframework.data.repository.query.Param("tenantId") String tenantId,
                        @org.springframework.data.repository.query.Param("uomId") Long uomId,
                        @org.springframework.data.repository.query.Param("status") GovernedEntity.Lifecycle status);
    }
}
