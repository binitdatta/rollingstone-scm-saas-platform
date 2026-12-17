package com.rollingstone.scm.carrier.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.math.BigDecimal;

/** What a service accepts: weight, length and girth limits, hazardous goods, cold chain. One per service. */
@Entity
@Table(name = "carrier_service_constraint")
public class CarrierServiceConstraint extends GovernedEntity {

    @Column(name = "service_id", nullable = false)
    private Long serviceId;

    @Column(name = "max_weight_kg", precision = 20, scale = 6)
    private BigDecimal maxWeightKg;

    @Column(name = "max_length_cm", precision = 20, scale = 6)
    private BigDecimal maxLengthCm;

    @Column(name = "max_girth_cm", precision = 20, scale = 6)
    private BigDecimal maxGirthCm;

    @Column(name = "hazmat_allowed", nullable = false, columnDefinition = "tinyint unsigned")
    private Boolean hazmatAllowed;

    @Column(name = "cold_chain_allowed", nullable = false, columnDefinition = "tinyint unsigned")
    private Boolean coldChainAllowed;

    protected CarrierServiceConstraint() {
    }

    public CarrierServiceConstraint(String tenantId) {
        super(tenantId);
    }

    public Long getServiceId() { return serviceId; }
    public void setServiceId(Long serviceId) { this.serviceId = serviceId; }
    public BigDecimal getMaxWeightKg() { return maxWeightKg; }
    public void setMaxWeightKg(BigDecimal maxWeightKg) { this.maxWeightKg = maxWeightKg; }
    public BigDecimal getMaxLengthCm() { return maxLengthCm; }
    public void setMaxLengthCm(BigDecimal maxLengthCm) { this.maxLengthCm = maxLengthCm; }
    public BigDecimal getMaxGirthCm() { return maxGirthCm; }
    public void setMaxGirthCm(BigDecimal maxGirthCm) { this.maxGirthCm = maxGirthCm; }
    public Boolean isHazmatAllowed() { return hazmatAllowed; }
    public void setHazmatAllowed(Boolean hazmatAllowed) { this.hazmatAllowed = hazmatAllowed; }
    public Boolean isColdChainAllowed() { return coldChainAllowed; }
    public void setColdChainAllowed(Boolean coldChainAllowed) { this.coldChainAllowed = coldChainAllowed; }

    public interface Repository extends GovernedRepository<CarrierServiceConstraint> {
        java.util.Optional<CarrierServiceConstraint> findByTenantIdAndServiceId(String tenantId, Long serviceId);
    }
}
