package com.rollingstone.scm.reference.model;

import java.util.Optional;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/** ISO 4217 currency with its number of minor units (decimals) used for rounding money. */
@Entity
@Table(name = "currency")
public class Currency extends CodedEntity {

    @Column(name = "iso_code", nullable = false, columnDefinition = "char(3)", length = 3)
    private String isoCode;

    @Column(name = "minor_units", nullable = false, columnDefinition = "tinyint unsigned")
    private Integer minorUnits;

    protected Currency() {
    }

    public Currency(String tenantId, String code) {
        super(tenantId, code);
    }

    public void update(String isoCode, int minorUnits) {
        this.isoCode = isoCode;
        this.minorUnits = minorUnits;
    }

    public String getIsoCode() { return isoCode; }
    public int getMinorUnits() { return minorUnits; }

    public interface Repository extends CodedRepository<Currency> {
        Optional<Currency> findByTenantIdAndIsoCode(String tenantId, String isoCode);
    }
}
