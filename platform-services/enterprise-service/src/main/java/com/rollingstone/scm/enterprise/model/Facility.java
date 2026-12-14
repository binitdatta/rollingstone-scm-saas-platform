package com.rollingstone.scm.enterprise.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/** A physical site: distribution center, store, plant. Other services store its code as facility_ref. */
@Entity
@Table(name = "facility")
public class Facility extends CodedEntity {

    @Column(name = "organization_id", nullable = false)
    private Long organizationId;

    @Column(name = "facility_type_id", nullable = false)
    private Long facilityTypeId;

    @Column(name = "region_id")
    private Long regionId;

    @Column(name = "time_zone", nullable = false, length = 64)
    private String timeZone;

    @Column(name = "latitude", precision = 9, scale = 6)
    private java.math.BigDecimal latitude;

    @Column(name = "longitude", precision = 9, scale = 6)
    private java.math.BigDecimal longitude;

    protected Facility() {
    }

    public Facility(String tenantId, String code) {
        super(tenantId, code);
    }

    public void update(Long organizationId, Long facilityTypeId, Long regionId, String timeZone, java.math.BigDecimal latitude, java.math.BigDecimal longitude) {
        this.organizationId = organizationId;
        this.facilityTypeId = facilityTypeId;
        this.regionId = regionId;
        this.timeZone = timeZone;
        this.latitude = latitude;
        this.longitude = longitude;
    }

    public Long getOrganizationId() { return organizationId; }
    public Long getFacilityTypeId() { return facilityTypeId; }
    public Long getRegionId() { return regionId; }
    public String getTimeZone() { return timeZone; }
    public java.math.BigDecimal getLatitude() { return latitude; }
    public java.math.BigDecimal getLongitude() { return longitude; }

    public interface Repository extends CodedRepository<Facility> {
        java.util.List<Facility> findByTenantIdAndIdIn(String tenantId, java.util.Collection<Long> ids);

        long countByTenantIdAndOrganizationIdAndLifecycleStatus(String tenantId, Long organizationId, GovernedEntity.Lifecycle status);
        long countByTenantIdAndFacilityTypeIdAndLifecycleStatus(String tenantId, Long facilityTypeId, GovernedEntity.Lifecycle status);
        long countByTenantIdAndRegionIdAndLifecycleStatus(String tenantId, Long regionId, GovernedEntity.Lifecycle status);
        java.util.List<Facility> findByTenantIdAndOrganizationId(String tenantId, Long organizationId);

    }
}
