package com.rollingstone.scm.carrier.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.math.BigDecimal;

/** A bracket of a rate card: from a lower bound (kg, km or pallets) the unit rate and the minimum charge. */
@Entity
@Table(name = "freight_rate_tier")
public class FreightRateTier extends GovernedEntity {

    @Column(name = "rate_card_id", nullable = false)
    private Long rateCardId;

    @Column(name = "lower_bound", nullable = false, precision = 20, scale = 6)
    private BigDecimal lowerBound;

    @Column(name = "upper_bound", precision = 20, scale = 6)
    private BigDecimal upperBound;

    @Column(name = "unit_rate", nullable = false, precision = 20, scale = 6)
    private BigDecimal unitRate;

    @Column(name = "minimum_charge", nullable = false, precision = 20, scale = 6)
    private BigDecimal minimumCharge;

    protected FreightRateTier() {
    }

    public FreightRateTier(String tenantId) {
        super(tenantId);
    }

    public Long getRateCardId() { return rateCardId; }
    public void setRateCardId(Long rateCardId) { this.rateCardId = rateCardId; }
    public BigDecimal getLowerBound() { return lowerBound; }
    public void setLowerBound(BigDecimal lowerBound) { this.lowerBound = lowerBound; }
    public BigDecimal getUpperBound() { return upperBound; }
    public void setUpperBound(BigDecimal upperBound) { this.upperBound = upperBound; }
    public BigDecimal getUnitRate() { return unitRate; }
    public void setUnitRate(BigDecimal unitRate) { this.unitRate = unitRate; }
    public BigDecimal getMinimumCharge() { return minimumCharge; }
    public void setMinimumCharge(BigDecimal minimumCharge) { this.minimumCharge = minimumCharge; }

    public interface Repository extends GovernedRepository<FreightRateTier> {
        java.util.List<FreightRateTier> findByTenantIdAndRateCardId(String tenantId, Long rateCardId);
    }
}
