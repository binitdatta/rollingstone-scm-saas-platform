package com.rollingstone.scm.reference.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/** ISO 3166-2 subdivision (state, province, Land) of a country. */
@Entity
@Table(name = "subdivision")
public class Subdivision extends CodedEntity {

    @Column(name = "country_id", nullable = false)
    private Long countryId;

    protected Subdivision() {
    }

    public Subdivision(String tenantId, String code) {
        super(tenantId, code);
    }

    public void update(Long countryId) {
        this.countryId = countryId;
    }

    public Long getCountryId() { return countryId; }

    public interface Repository extends CodedRepository<Subdivision> {
        long countByTenantIdAndCountryIdAndLifecycleStatus(String tenantId, Long countryId, GovernedEntity.Lifecycle status);
    }
}
