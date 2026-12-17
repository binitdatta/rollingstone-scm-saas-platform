package com.rollingstone.scm.carrier.model;

import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import java.time.LocalDate;

/** The agreement rates belong to: currency and validity. Approved = APPROVED, deactivated = TERMINATED. */
@Entity
@Table(name = "carrier_contract")
public class CarrierContract extends GovernedEntity {

    public enum ContractStatus { DRAFT, APPROVED, TERMINATED, EXPIRED }

    @Column(name = "carrier_id", nullable = false)
    private Long carrierId;

    @Column(name = "contract_number", nullable = false)
    private String contractNumber;

    @Column(name = "currency_code", nullable = false, columnDefinition = "char(3)")
    private String currencyCode;

    @Convert(converter = CalendarDateConverter.class)
    @Column(name = "valid_from", nullable = false, columnDefinition = "date")
    private LocalDate validFrom;

    @Convert(converter = CalendarDateConverter.class)
    @Column(name = "valid_to", nullable = false, columnDefinition = "date")
    private LocalDate validTo;

    @Column(name = "document_ref")
    private String documentRef;

    @Enumerated(EnumType.STRING)
    @Column(name = "contract_status", nullable = false)
    private ContractStatus contractStatus;

    protected CarrierContract() {
    }

    public CarrierContract(String tenantId) {
        super(tenantId);
    }

    public Long getCarrierId() { return carrierId; }
    public void setCarrierId(Long carrierId) { this.carrierId = carrierId; }
    public String getContractNumber() { return contractNumber; }
    public void setContractNumber(String contractNumber) { this.contractNumber = contractNumber; }
    public String getCurrencyCode() { return currencyCode; }
    public void setCurrencyCode(String currencyCode) { this.currencyCode = currencyCode; }
    public LocalDate getValidFrom() { return validFrom; }
    public void setValidFrom(LocalDate validFrom) { this.validFrom = validFrom; }
    public LocalDate getValidTo() { return validTo; }
    public void setValidTo(LocalDate validTo) { this.validTo = validTo; }
    public String getDocumentRef() { return documentRef; }
    public void setDocumentRef(String documentRef) { this.documentRef = documentRef; }
    public ContractStatus getContractStatus() { return contractStatus; }
    public void setContractStatus(ContractStatus contractStatus) { this.contractStatus = contractStatus; }

    public interface Repository extends GovernedRepository<CarrierContract> {
        java.util.List<CarrierContract> findByTenantIdAndCarrierId(String tenantId, Long carrierId);
        java.util.Optional<CarrierContract> findByTenantIdAndCarrierIdAndContractNumber(String tenantId, Long carrierId, String contractNumber);
    }
}
