package com.rollingstone.scm.supplier.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

/** A company the tenant buys from: legal identity, registration, category and qualification status. */
@Entity
@Table(name = "supplier")
public class Supplier extends CodedEntity {

    public enum Qualification { PENDING, QUALIFIED, REJECTED, SUSPENDED }

    @Column(name = "category_id", nullable = false)
    private Long categoryId;

    @Column(name = "legal_name", nullable = false)
    private String legalName;

    @Column(name = "registration_country", nullable = false, columnDefinition = "char(2)")
    private String registrationCountry;

    @Column(name = "registration_number")
    private String registrationNumber;

    @Column(name = "tax_identifier_ref")
    private String taxIdentifierRef;

    @Enumerated(EnumType.STRING)
    @Column(name = "qualification_status", nullable = false)
    private Qualification qualificationStatus;

    protected Supplier() {
    }

    public Supplier(String tenantId, String code) {
        super(tenantId, code);
    }

    public void update(Long categoryId, String legalName, String registrationCountry, String registrationNumber, String taxIdentifierRef) {
        this.categoryId = categoryId;
        this.legalName = legalName;
        this.registrationCountry = registrationCountry;
        this.registrationNumber = registrationNumber;
        this.taxIdentifierRef = taxIdentifierRef;
    }

    public void qualify(Qualification status) {
        this.qualificationStatus = status;
    }

    public Long getCategoryId() { return categoryId; }
    public String getLegalName() { return legalName; }
    public String getRegistrationCountry() { return registrationCountry; }
    public String getRegistrationNumber() { return registrationNumber; }
    public String getTaxIdentifierRef() { return taxIdentifierRef; }
    public Qualification getQualificationStatus() { return qualificationStatus; }

    public interface Repository extends CodedRepository<Supplier> {
        long countByTenantIdAndCategoryIdAndLifecycleStatus(String tenantId, Long categoryId, GovernedEntity.Lifecycle status);
        java.util.List<Supplier> findByTenantIdAndIdIn(String tenantId, java.util.Collection<Long> ids);
    }
}
