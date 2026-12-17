package com.rollingstone.scm.store.model;

import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.time.LocalDate;
import java.time.LocalTime;

/** A day a store keeps other hours than usual (holiday, closed for stocktake), for one window type. */
@Entity
@Table(name = "store_calendar_exception")
public class StoreCalendarException extends GovernedEntity {

    @Column(name = "store_id", nullable = false)
    private Long storeId;

    @Convert(converter = CalendarDateConverter.class)
    @Column(name = "exception_date", nullable = false, columnDefinition = "date")
    private LocalDate exceptionDate;

    @Column(name = "window_type", nullable = false)
    private String windowType;

    @Column(name = "is_closed", nullable = false, columnDefinition = "tinyint unsigned")
    private Boolean isClosed;

    @Convert(converter = WallClockTimeConverter.class)
    @Column(name = "opens_at", columnDefinition = "time")
    private LocalTime opensAt;

    @Convert(converter = WallClockTimeConverter.class)
    @Column(name = "closes_at", columnDefinition = "time")
    private LocalTime closesAt;

    protected StoreCalendarException() {
    }

    public StoreCalendarException(String tenantId) {
        super(tenantId);
    }

    public Long getStoreId() { return storeId; }
    public void setStoreId(Long storeId) { this.storeId = storeId; }
    public LocalDate getExceptionDate() { return exceptionDate; }
    public void setExceptionDate(LocalDate exceptionDate) { this.exceptionDate = exceptionDate; }
    public String getWindowType() { return windowType; }
    public void setWindowType(String windowType) { this.windowType = windowType; }
    public Boolean isClosed() { return isClosed; }
    public void setIsClosed(Boolean isClosed) { this.isClosed = isClosed; }
    public LocalTime getOpensAt() { return opensAt; }
    public void setOpensAt(LocalTime opensAt) { this.opensAt = opensAt; }
    public LocalTime getClosesAt() { return closesAt; }
    public void setClosesAt(LocalTime closesAt) { this.closesAt = closesAt; }

    public interface Repository extends GovernedRepository<StoreCalendarException> {
        java.util.List<StoreCalendarException> findByTenantIdAndStoreId(String tenantId, Long storeId);
    }
}
