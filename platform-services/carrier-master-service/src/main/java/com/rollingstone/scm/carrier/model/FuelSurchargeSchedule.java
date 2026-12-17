package com.rollingstone.scm.carrier.model;

import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.time.LocalDate;

/** How a contract's fuel surcharge follows a published fuel price index, for a period. */
@Entity
@Table(name = "fuel_surcharge_schedule")
public class FuelSurchargeSchedule extends GovernedEntity {

    @Column(name = "contract_id", nullable = false)
    private Long contractId;

    @Column(name = "index_code", nullable = false)
    private String indexCode;

    @Convert(converter = CalendarDateConverter.class)
    @Column(name = "valid_from", nullable = false, columnDefinition = "date")
    private LocalDate validFrom;

    @Convert(converter = CalendarDateConverter.class)
    @Column(name = "valid_to", columnDefinition = "date")
    private LocalDate validTo;

    protected FuelSurchargeSchedule() {
    }

    public FuelSurchargeSchedule(String tenantId) {
        super(tenantId);
    }

    public Long getContractId() { return contractId; }
    public void setContractId(Long contractId) { this.contractId = contractId; }
    public String getIndexCode() { return indexCode; }
    public void setIndexCode(String indexCode) { this.indexCode = indexCode; }
    public LocalDate getValidFrom() { return validFrom; }
    public void setValidFrom(LocalDate validFrom) { this.validFrom = validFrom; }
    public LocalDate getValidTo() { return validTo; }
    public void setValidTo(LocalDate validTo) { this.validTo = validTo; }

    public interface Repository extends GovernedRepository<FuelSurchargeSchedule> {
        java.util.List<FuelSurchargeSchedule> findByTenantIdAndContractId(String tenantId, Long contractId);
    }
}
