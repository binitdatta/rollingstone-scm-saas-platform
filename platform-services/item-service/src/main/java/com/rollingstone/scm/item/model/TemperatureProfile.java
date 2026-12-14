package com.rollingstone.scm.item.model;

import java.math.BigDecimal;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/** The temperature range an item must be stored and moved in. */
@Entity
@Table(name = "temperature_profile")
public class TemperatureProfile extends CodedEntity {

    @Column(name = "minimum_c", nullable = false, precision = 6, scale = 2)
    private BigDecimal minimumC;

    @Column(name = "maximum_c", nullable = false, precision = 6, scale = 2)
    private BigDecimal maximumC;

    protected TemperatureProfile() {
    }

    public TemperatureProfile(String tenantId, String code) {
        super(tenantId, code);
    }

    public void update(BigDecimal minimumC, BigDecimal maximumC) {
        this.minimumC = minimumC;
        this.maximumC = maximumC;
    }

    public BigDecimal getMinimumC() { return minimumC; }
    public BigDecimal getMaximumC() { return maximumC; }

    public interface Repository extends CodedRepository<TemperatureProfile> {
    }
}
