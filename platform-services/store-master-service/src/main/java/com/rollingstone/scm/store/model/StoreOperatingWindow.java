package com.rollingstone.scm.store.model;

import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import java.time.LocalTime;

/** When a store is open for customers, fulfils orders or receives deliveries, per weekday (1 = Monday), local time. */
@Entity
@Table(name = "store_operating_window")
public class StoreOperatingWindow extends GovernedEntity {

    public enum WindowType { CUSTOMER, FULFILLMENT, RECEIVING }

    @Column(name = "store_id", nullable = false)
    private Long storeId;

    @Column(name = "weekday", nullable = false, columnDefinition = "int unsigned")
    private Integer weekday;

    @Convert(converter = WallClockTimeConverter.class)
    @Column(name = "opens_at", nullable = false, columnDefinition = "time")
    private LocalTime opensAt;

    @Convert(converter = WallClockTimeConverter.class)
    @Column(name = "closes_at", nullable = false, columnDefinition = "time")
    private LocalTime closesAt;

    @Enumerated(EnumType.STRING)
    @Column(name = "window_type", nullable = false)
    private WindowType windowType;

    protected StoreOperatingWindow() {
    }

    public StoreOperatingWindow(String tenantId) {
        super(tenantId);
    }

    public Long getStoreId() { return storeId; }
    public void setStoreId(Long storeId) { this.storeId = storeId; }
    public Integer getWeekday() { return weekday; }
    public void setWeekday(Integer weekday) { this.weekday = weekday; }
    public LocalTime getOpensAt() { return opensAt; }
    public void setOpensAt(LocalTime opensAt) { this.opensAt = opensAt; }
    public LocalTime getClosesAt() { return closesAt; }
    public void setClosesAt(LocalTime closesAt) { this.closesAt = closesAt; }
    public WindowType getWindowType() { return windowType; }
    public void setWindowType(WindowType windowType) { this.windowType = windowType; }

    public interface Repository extends GovernedRepository<StoreOperatingWindow> {
        java.util.List<StoreOperatingWindow> findByTenantIdAndStoreId(String tenantId, Long storeId);
    }
}
