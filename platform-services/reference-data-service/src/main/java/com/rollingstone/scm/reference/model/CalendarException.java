package com.rollingstone.scm.reference.model;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/** A dated override of the weekly pattern: a holiday (not working) or an extra working day. */
@Entity
@Table(name = "calendar_exception")
public class CalendarException extends GovernedEntity {

    @Column(name = "calendar_id", nullable = false, updatable = false)
    private Long calendarId;

    @Column(name = "exception_date", nullable = false, updatable = false)
    private LocalDate exceptionDate;

    @Column(name = "working_day", nullable = false)
    private Boolean workingDay;

    @Column(name = "reason", nullable = false, length = 255)
    private String reason;

    protected CalendarException() {
    }

    public CalendarException(String tenantId, Long calendarId, LocalDate exceptionDate, boolean workingDay, String reason) {
        super(tenantId);
        this.calendarId = calendarId;
        this.exceptionDate = exceptionDate;
        this.workingDay = workingDay;
        this.reason = reason;
    }

    public void update(boolean workingDay, String reason) {
        this.workingDay = workingDay;
        this.reason = reason;
    }

    public Long getCalendarId() { return calendarId; }
    public LocalDate getExceptionDate() { return exceptionDate; }
    public boolean isWorkingDay() { return Boolean.TRUE.equals(workingDay); }
    public String getReason() { return reason; }

    public interface Repository extends GovernedRepository<CalendarException> {
        List<CalendarException> findByTenantIdAndCalendarIdAndExceptionDateBetweenOrderByExceptionDate(String tenantId,
                Long calendarId, LocalDate from, LocalDate to);

        List<CalendarException> findByTenantIdAndCalendarIdAndLifecycleStatusOrderByExceptionDate(String tenantId, Long calendarId,
                GovernedEntity.Lifecycle status);

        Optional<CalendarException> findByTenantIdAndCalendarIdAndExceptionDate(String tenantId, Long calendarId, LocalDate date);
    }
}
