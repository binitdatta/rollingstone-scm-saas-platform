package com.rollingstone.scm.carrier.model;

import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.LocalDate;

/** What an extra service (liftgate, residential, detention) costs under a contract: flat, a percentage or per unit. */
@Entity
@Table(name = "carrier_accessorial_rate")
public class CarrierAccessorialRate extends GovernedEntity {

    public enum RateBasis { FLAT, PERCENT, PER_UNIT }

    @Column(name = "contract_id", nullable = false)
    private Long contractId;

    @Column(name = "accessorial_id", nullable = false)
    private Long accessorialId;

    @Enumerated(EnumType.STRING)
    @Column(name = "rate_basis", nullable = false)
    private RateBasis rateBasis;

    @Column(name = "rate_value", nullable = false, precision = 20, scale = 6)
    private BigDecimal rateValue;

    @Convert(converter = CalendarDateConverter.class)
    @Column(name = "valid_from", nullable = false, columnDefinition = "date")
    private LocalDate validFrom;

    @Convert(converter = CalendarDateConverter.class)
    @Column(name = "valid_to", columnDefinition = "date")
    private LocalDate validTo;

    protected CarrierAccessorialRate() {
    }

    public CarrierAccessorialRate(String tenantId) {
        super(tenantId);
    }

    public Long getContractId() { return contractId; }
    public void setContractId(Long contractId) { this.contractId = contractId; }
    public Long getAccessorialId() { return accessorialId; }
    public void setAccessorialId(Long accessorialId) { this.accessorialId = accessorialId; }
    public RateBasis getRateBasis() { return rateBasis; }
    public void setRateBasis(RateBasis rateBasis) { this.rateBasis = rateBasis; }
    public BigDecimal getRateValue() { return rateValue; }
    public void setRateValue(BigDecimal rateValue) { this.rateValue = rateValue; }
    public LocalDate getValidFrom() { return validFrom; }
    public void setValidFrom(LocalDate validFrom) { this.validFrom = validFrom; }
    public LocalDate getValidTo() { return validTo; }
    public void setValidTo(LocalDate validTo) { this.validTo = validTo; }

    public interface Repository extends GovernedRepository<CarrierAccessorialRate> {
        java.util.List<CarrierAccessorialRate> findByTenantIdAndContractId(String tenantId, Long contractId);
        java.util.List<CarrierAccessorialRate> findByTenantIdAndAccessorialId(String tenantId, Long accessorialId);
    }
}
