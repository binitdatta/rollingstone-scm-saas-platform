package com.rollingstone.scm.reference.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/** A tax treatment within a country (taxable, exempt for resale, reduced VAT ...). Rates live in the tax engine. */
@Entity
@Table(name = "tax_classification")
public class TaxClassification extends CodedEntity {

    @Column(name = "country_id", nullable = false)
    private Long countryId;

    protected TaxClassification() {
    }

    public TaxClassification(String tenantId, String code) {
        super(tenantId, code);
    }

    public void update(Long countryId) {
        this.countryId = countryId;
    }

    public Long getCountryId() { return countryId; }

    public interface Repository extends CodedRepository<TaxClassification> {
        long countByTenantIdAndCountryIdAndLifecycleStatus(String tenantId, Long countryId, GovernedEntity.Lifecycle status);
    }
}
