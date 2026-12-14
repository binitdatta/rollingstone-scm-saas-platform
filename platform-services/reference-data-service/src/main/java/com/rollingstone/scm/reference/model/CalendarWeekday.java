package com.rollingstone.scm.reference.model;

import java.util.List;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/** Whether an ISO weekday (1 = Monday ... 7 = Sunday) is a working day in a calendar. */
@Entity
@Table(name = "calendar_weekday")
public class CalendarWeekday extends GovernedEntity {

    @Column(name = "calendar_id", nullable = false, updatable = false)
    private Long calendarId;

    @Column(name = "weekday", nullable = false, updatable = false, columnDefinition = "tinyint unsigned")
    private Integer weekday;

    @Column(name = "working_day", nullable = false)
    private Boolean workingDay;

    protected CalendarWeekday() {
    }

    public CalendarWeekday(String tenantId, Long calendarId, int weekday, boolean workingDay) {
        super(tenantId);
        this.calendarId = calendarId;
        this.weekday = weekday;
        this.workingDay = workingDay;
    }

    public void setWorkingDay(boolean workingDay) {
        this.workingDay = workingDay;
    }

    public Long getCalendarId() { return calendarId; }
    public int getWeekday() { return weekday; }
    public boolean isWorkingDay() { return Boolean.TRUE.equals(workingDay); }

    public interface Repository extends GovernedRepository<CalendarWeekday> {
        List<CalendarWeekday> findByTenantIdAndCalendarIdOrderByWeekday(String tenantId, Long calendarId);
    }
}
