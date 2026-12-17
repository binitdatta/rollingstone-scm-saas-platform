package com.rollingstone.scm.customer.model;

import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.time.LocalDate;

/** How an account is taxed in a jurisdiction for a period; exemptions carry their certificate. */
@Entity
@Table(name = "customer_tax_profile")
public class CustomerTaxProfile extends GovernedEntity {

    @Column(name = "account_id", nullable = false)
    private Long accountId;

    @Column(name = "jurisdiction_code", nullable = false)
    private String jurisdictionCode;

    @Column(name = "tax_class_ref", nullable = false)
    private String taxClassRef;

    @Column(name = "exemption_document_ref")
    private String exemptionDocumentRef;

    @Convert(converter = CalendarDateConverter.class)
    @Column(name = "valid_from", nullable = false, columnDefinition = "date")
    private LocalDate validFrom;

    @Convert(converter = CalendarDateConverter.class)
    @Column(name = "valid_to", columnDefinition = "date")
    private LocalDate validTo;

    protected CustomerTaxProfile() {
    }

    public CustomerTaxProfile(String tenantId) {
        super(tenantId);
    }

    public Long getAccountId() { return accountId; }
    public void setAccountId(Long accountId) { this.accountId = accountId; }
    public String getJurisdictionCode() { return jurisdictionCode; }
    public void setJurisdictionCode(String jurisdictionCode) { this.jurisdictionCode = jurisdictionCode; }
    public String getTaxClassRef() { return taxClassRef; }
    public void setTaxClassRef(String taxClassRef) { this.taxClassRef = taxClassRef; }
    public String getExemptionDocumentRef() { return exemptionDocumentRef; }
    public void setExemptionDocumentRef(String exemptionDocumentRef) { this.exemptionDocumentRef = exemptionDocumentRef; }
    public LocalDate getValidFrom() { return validFrom; }
    public void setValidFrom(LocalDate validFrom) { this.validFrom = validFrom; }
    public LocalDate getValidTo() { return validTo; }
    public void setValidTo(LocalDate validTo) { this.validTo = validTo; }

    public interface Repository extends GovernedRepository<CustomerTaxProfile> {
        java.util.List<CustomerTaxProfile> findByTenantIdAndAccountId(String tenantId, Long accountId);
        java.util.List<CustomerTaxProfile> findByTenantIdAndExemptionDocumentRef(String tenantId, String exemptionDocumentRef);
    }
}
