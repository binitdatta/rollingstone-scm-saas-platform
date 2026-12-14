package com.rollingstone.scm.enterprise.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/** The corporate group at the top of a tenant's structure; amounts are consolidated in its base currency. */
@Entity
@Table(name = "enterprise")
public class Enterprise extends CodedEntity {

    @Column(name = "registration_number", length = 100)
    private String registrationNumber;

    @Column(name = "base_currency", nullable = false, columnDefinition = "char(3)")
    private String baseCurrency;

    protected Enterprise() {
    }

    public Enterprise(String tenantId, String code) {
        super(tenantId, code);
    }

    public void update(String registrationNumber, String baseCurrency) {
        this.registrationNumber = registrationNumber;
        this.baseCurrency = baseCurrency;
    }

    public String getRegistrationNumber() { return registrationNumber; }
    public String getBaseCurrency() { return baseCurrency; }

    public interface Repository extends CodedRepository<Enterprise> {

    }
}
