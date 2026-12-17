package com.rollingstone.scm.carrier.model;

import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.LocalDate;

/** An insurance policy of a carrier (cargo, auto liability...) with amount, currency, validity and the certificate on file. */
@Entity
@Table(name = "carrier_insurance")
public class CarrierInsurance extends GovernedEntity {

    @Column(name = "carrier_id", nullable = false)
    private Long carrierId;

    @Column(name = "policy_number", nullable = false)
    private String policyNumber;

    @Column(name = "coverage_type", nullable = false)
    private String coverageType;

    @Column(name = "coverage_amount", nullable = false, precision = 20, scale = 6)
    private BigDecimal coverageAmount;

    @Column(name = "currency_code", nullable = false, columnDefinition = "char(3)")
    private String currencyCode;

    @Convert(converter = CalendarDateConverter.class)
    @Column(name = "valid_from", nullable = false, columnDefinition = "date")
    private LocalDate validFrom;

    @Convert(converter = CalendarDateConverter.class)
    @Column(name = "valid_to", nullable = false, columnDefinition = "date")
    private LocalDate validTo;

    @Column(name = "document_ref", nullable = false)
    private String documentRef;

    protected CarrierInsurance() {
    }

    public CarrierInsurance(String tenantId) {
        super(tenantId);
    }

    public Long getCarrierId() { return carrierId; }
    public void setCarrierId(Long carrierId) { this.carrierId = carrierId; }
    public String getPolicyNumber() { return policyNumber; }
    public void setPolicyNumber(String policyNumber) { this.policyNumber = policyNumber; }
    public String getCoverageType() { return coverageType; }
    public void setCoverageType(String coverageType) { this.coverageType = coverageType; }
    public BigDecimal getCoverageAmount() { return coverageAmount; }
    public void setCoverageAmount(BigDecimal coverageAmount) { this.coverageAmount = coverageAmount; }
    public String getCurrencyCode() { return currencyCode; }
    public void setCurrencyCode(String currencyCode) { this.currencyCode = currencyCode; }
    public LocalDate getValidFrom() { return validFrom; }
    public void setValidFrom(LocalDate validFrom) { this.validFrom = validFrom; }
    public LocalDate getValidTo() { return validTo; }
    public void setValidTo(LocalDate validTo) { this.validTo = validTo; }
    public String getDocumentRef() { return documentRef; }
    public void setDocumentRef(String documentRef) { this.documentRef = documentRef; }

    public interface Repository extends GovernedRepository<CarrierInsurance> {
        java.util.List<CarrierInsurance> findByTenantIdAndCarrierId(String tenantId, Long carrierId);
    }
}
