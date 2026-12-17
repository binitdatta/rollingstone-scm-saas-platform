package com.rollingstone.scm.warehouse.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/**
 * A warehouse as operations sees it: the WMS configuration of one facility (enterprise-service owns the facility
 * itself - address, type, opening hours). One warehouse per facility; its time zone drives shifts, cut-offs and
 * strategy effective dates, its business calendar (reference-data-service) the working days.
 */
@Entity
@Table(name = "warehouse")
public class Warehouse extends CodedEntity {

    @Column(name = "facility_ref", nullable = false, length = 64)
    private String facilityRef;

    @Column(name = "calendar_ref", length = 64)
    private String calendarRef;

    @Column(name = "time_zone", nullable = false, length = 64)
    private String timeZone;

    protected Warehouse() {
    }

    public Warehouse(String tenantId, String code) {
        super(tenantId, code);
    }

    public void update(String facilityRef, String calendarRef, String timeZone) {
        this.facilityRef = facilityRef;
        this.calendarRef = calendarRef;
        this.timeZone = timeZone;
    }

    public String getFacilityRef() { return facilityRef; }
    public String getCalendarRef() { return calendarRef; }
    public String getTimeZone() { return timeZone; }

    public interface Repository extends CodedRepository<Warehouse> {
        java.util.Optional<Warehouse> findByTenantIdAndFacilityRef(String tenantId, String facilityRef);
    }
}
