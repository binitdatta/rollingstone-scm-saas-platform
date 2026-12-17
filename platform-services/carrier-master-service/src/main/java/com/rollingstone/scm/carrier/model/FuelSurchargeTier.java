package com.rollingstone.scm.carrier.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.math.BigDecimal;

/** A band of the fuel index (e.g. 3.50-4.00 USD/gal) and the surcharge in percent of the line haul. */
@Entity
@Table(name = "fuel_surcharge_tier")
public class FuelSurchargeTier extends GovernedEntity {

    @Column(name = "schedule_id", nullable = false)
    private Long scheduleId;

    @Column(name = "index_lower", nullable = false, precision = 20, scale = 6)
    private BigDecimal indexLower;

    @Column(name = "index_upper", precision = 20, scale = 6)
    private BigDecimal indexUpper;

    @Column(name = "surcharge_percent", nullable = false, precision = 9, scale = 4)
    private BigDecimal surchargePercent;

    protected FuelSurchargeTier() {
    }

    public FuelSurchargeTier(String tenantId) {
        super(tenantId);
    }

    public Long getScheduleId() { return scheduleId; }
    public void setScheduleId(Long scheduleId) { this.scheduleId = scheduleId; }
    public BigDecimal getIndexLower() { return indexLower; }
    public void setIndexLower(BigDecimal indexLower) { this.indexLower = indexLower; }
    public BigDecimal getIndexUpper() { return indexUpper; }
    public void setIndexUpper(BigDecimal indexUpper) { this.indexUpper = indexUpper; }
    public BigDecimal getSurchargePercent() { return surchargePercent; }
    public void setSurchargePercent(BigDecimal surchargePercent) { this.surchargePercent = surchargePercent; }

    public interface Repository extends GovernedRepository<FuelSurchargeTier> {
        java.util.List<FuelSurchargeTier> findByTenantIdAndScheduleId(String tenantId, Long scheduleId);
    }
}
