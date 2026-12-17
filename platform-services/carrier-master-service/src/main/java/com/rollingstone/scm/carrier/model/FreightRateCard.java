package com.rollingstone.scm.carrier.model;

import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import java.time.LocalDate;

/** The price of a carrier lane under a contract: how it is charged (flat, per kg, per km, per pallet, per zone) and when. */
@Entity
@Table(name = "freight_rate_card")
public class FreightRateCard extends GovernedEntity {

    public enum RateBasis { FLAT, WEIGHT, DISTANCE, PALLET, ZONE }

    @Column(name = "carrier_id", nullable = false)
    private Long carrierId;

    @Column(name = "contract_id", nullable = false)
    private Long contractId;

    @Column(name = "carrier_lane_id", nullable = false)
    private Long carrierLaneId;

    @Column(name = "rate_code", nullable = false)
    private String rateCode;

    @Enumerated(EnumType.STRING)
    @Column(name = "rate_basis", nullable = false)
    private RateBasis rateBasis;

    @Column(name = "currency_code", nullable = false, columnDefinition = "char(3)")
    private String currencyCode;

    @Convert(converter = CalendarDateConverter.class)
    @Column(name = "valid_from", nullable = false, columnDefinition = "date")
    private LocalDate validFrom;

    @Convert(converter = CalendarDateConverter.class)
    @Column(name = "valid_to", columnDefinition = "date")
    private LocalDate validTo;

    protected FreightRateCard() {
    }

    public FreightRateCard(String tenantId) {
        super(tenantId);
    }

    public Long getCarrierId() { return carrierId; }
    public void setCarrierId(Long carrierId) { this.carrierId = carrierId; }
    public Long getContractId() { return contractId; }
    public void setContractId(Long contractId) { this.contractId = contractId; }
    public Long getCarrierLaneId() { return carrierLaneId; }
    public void setCarrierLaneId(Long carrierLaneId) { this.carrierLaneId = carrierLaneId; }
    public String getRateCode() { return rateCode; }
    public void setRateCode(String rateCode) { this.rateCode = rateCode; }
    public RateBasis getRateBasis() { return rateBasis; }
    public void setRateBasis(RateBasis rateBasis) { this.rateBasis = rateBasis; }
    public String getCurrencyCode() { return currencyCode; }
    public void setCurrencyCode(String currencyCode) { this.currencyCode = currencyCode; }
    public LocalDate getValidFrom() { return validFrom; }
    public void setValidFrom(LocalDate validFrom) { this.validFrom = validFrom; }
    public LocalDate getValidTo() { return validTo; }
    public void setValidTo(LocalDate validTo) { this.validTo = validTo; }

    public interface Repository extends GovernedRepository<FreightRateCard> {
        java.util.List<FreightRateCard> findByTenantIdAndContractId(String tenantId, Long contractId);
        java.util.List<FreightRateCard> findByTenantIdAndCarrierLaneId(String tenantId, Long carrierLaneId);
    }
}
