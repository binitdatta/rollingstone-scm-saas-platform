package com.rollingstone.scm.reference.model;

import java.util.Optional;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/** ISO 3166-1 country. The code is normally the alpha-2 value. */
@Entity
@Table(name = "country")
public class Country extends CodedEntity {

    @Column(name = "iso2", nullable = false, columnDefinition = "char(2)", length = 2)
    private String iso2;

    @Column(name = "iso3", nullable = false, columnDefinition = "char(3)", length = 3)
    private String iso3;

    protected Country() {
    }

    public Country(String tenantId, String code) {
        super(tenantId, code);
    }

    public void update(String iso2, String iso3) {
        this.iso2 = iso2;
        this.iso3 = iso3;
    }

    public String getIso2() { return iso2; }
    public String getIso3() { return iso3; }

    public interface Repository extends CodedRepository<Country> {
        Optional<Country> findByTenantIdAndIso2(String tenantId, String iso2);

        Optional<Country> findByTenantIdAndIso3(String tenantId, String iso3);
    }
}
