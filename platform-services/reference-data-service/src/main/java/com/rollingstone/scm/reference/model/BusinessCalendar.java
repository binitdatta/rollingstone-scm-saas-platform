package com.rollingstone.scm.reference.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/** Working days of a site or region: a weekly pattern (calendar_weekday) plus dated exceptions (calendar_exception). */
@Entity
@Table(name = "business_calendar")
public class BusinessCalendar extends CodedEntity {

    @Column(name = "time_zone", nullable = false, length = 64)
    private String timeZone;

    protected BusinessCalendar() {
    }

    public BusinessCalendar(String tenantId, String code) {
        super(tenantId, code);
    }

    public void update(String timeZone) {
        this.timeZone = timeZone;
    }

    public String getTimeZone() { return timeZone; }

    public interface Repository extends CodedRepository<BusinessCalendar> {
    }
}
