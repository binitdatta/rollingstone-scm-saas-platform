package com.rollingstone.scm.enterprise.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/** A sales or operations region (e.g. US Midwest); a tree via parent, optionally inside one country. */
@Entity
@Table(name = "geographic_region")
public class GeographicRegion extends CodedEntity {

    @Column(name = "parent_id")
    private Long parentId;

    @Column(name = "country_code", columnDefinition = "char(2)")
    private String countryCode;

    protected GeographicRegion() {
    }

    public GeographicRegion(String tenantId, String code) {
        super(tenantId, code);
    }

    public void update(Long parentId, String countryCode) {
        this.parentId = parentId;
        this.countryCode = countryCode;
    }

    public Long getParentId() { return parentId; }
    public String getCountryCode() { return countryCode; }

    public interface Repository extends CodedRepository<GeographicRegion> {
        long countByTenantIdAndParentIdAndLifecycleStatus(String tenantId, Long parentId, GovernedEntity.Lifecycle status);

    }
}
