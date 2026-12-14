package com.rollingstone.scm.enterprise.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/** One opening window of a facility on a weekday, in the facility's time zone; nextDay = closes after midnight. */
@Entity
@Table(name = "facility_operating_hours")
public class FacilityOperatingHours extends GovernedEntity {

    @Column(name = "facility_id", nullable = false)
    private Long facilityId;

    @Column(name = "weekday", nullable = false, columnDefinition = "tinyint unsigned")
    private Integer weekday;

    @jakarta.persistence.Convert(converter = WallClockTimeConverter.class)
    @Column(name = "opens_at", nullable = false, columnDefinition = "time")
    private java.time.LocalTime opensAt;

    @jakarta.persistence.Convert(converter = WallClockTimeConverter.class)
    @Column(name = "closes_at", nullable = false, columnDefinition = "time")
    private java.time.LocalTime closesAt;

    @Column(name = "next_day", nullable = false)
    private Boolean nextDay;

    protected FacilityOperatingHours() {
    }

    public FacilityOperatingHours(String tenantId) {
        super(tenantId);
    }

    public void update(Long facilityId, Integer weekday, java.time.LocalTime opensAt, java.time.LocalTime closesAt, Boolean nextDay) {
        this.facilityId = facilityId;
        this.weekday = weekday;
        this.opensAt = opensAt;
        this.closesAt = closesAt;
        this.nextDay = nextDay;
    }

    public Long getFacilityId() { return facilityId; }
    public Integer getWeekday() { return weekday; }
    public java.time.LocalTime getOpensAt() { return opensAt; }
    public java.time.LocalTime getClosesAt() { return closesAt; }
    public Boolean getNextDay() { return nextDay; }

    public interface Repository extends GovernedRepository<FacilityOperatingHours> {
        java.util.List<FacilityOperatingHours> findByTenantIdAndFacilityId(String tenantId, Long facilityId);

    }
}
