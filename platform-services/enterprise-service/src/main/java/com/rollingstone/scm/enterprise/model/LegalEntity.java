package com.rollingstone.scm.enterprise.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/** A registered company of the enterprise, in one country (jurisdiction); it owns contracts, invoices and tax registrations. */
@Entity
@Table(name = "legal_entity")
public class LegalEntity extends CodedEntity {

    @Column(name = "enterprise_id", nullable = false)
    private Long enterpriseId;

    @Column(name = "registered_name", nullable = false)
    private String registeredName;

    @Column(name = "country_code", nullable = false, columnDefinition = "char(2)")
    private String countryCode;

    @Column(name = "tax_identifier_ref")
    private String taxIdentifierRef;

    @Column(name = "registration_number", length = 100)
    private String registrationNumber;

    protected LegalEntity() {
    }

    public LegalEntity(String tenantId, String code) {
        super(tenantId, code);
    }

    public void update(Long enterpriseId, String registeredName, String countryCode, String taxIdentifierRef, String registrationNumber) {
        this.enterpriseId = enterpriseId;
        this.registeredName = registeredName;
        this.countryCode = countryCode;
        this.taxIdentifierRef = taxIdentifierRef;
        this.registrationNumber = registrationNumber;
    }

    public Long getEnterpriseId() { return enterpriseId; }
    public String getRegisteredName() { return registeredName; }
    public String getCountryCode() { return countryCode; }
    public String getTaxIdentifierRef() { return taxIdentifierRef; }
    public String getRegistrationNumber() { return registrationNumber; }

    public interface Repository extends CodedRepository<LegalEntity> {
        java.util.List<LegalEntity> findByTenantIdAndEnterpriseId(String tenantId, Long enterpriseId);

        long countByTenantIdAndEnterpriseIdAndLifecycleStatus(String tenantId, Long enterpriseId, GovernedEntity.Lifecycle status);

    }
}
