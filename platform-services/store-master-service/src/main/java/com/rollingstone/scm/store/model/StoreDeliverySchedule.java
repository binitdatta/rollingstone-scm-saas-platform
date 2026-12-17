package com.rollingstone.scm.store.model;

import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.time.LocalDate;
import java.time.LocalTime;

/** A standing delivery slot: which facility delivers to the store on which weekday, in which window, on which route. */
@Entity
@Table(name = "store_delivery_schedule")
public class StoreDeliverySchedule extends GovernedEntity {

    @Column(name = "store_id", nullable = false)
    private Long storeId;

    @Column(name = "source_facility_ref", nullable = false)
    private String sourceFacilityRef;

    @Column(name = "weekday", nullable = false, columnDefinition = "int unsigned")
    private Integer weekday;

    @Convert(converter = WallClockTimeConverter.class)
    @Column(name = "window_start", nullable = false, columnDefinition = "time")
    private LocalTime windowStart;

    @Convert(converter = WallClockTimeConverter.class)
    @Column(name = "window_end", nullable = false, columnDefinition = "time")
    private LocalTime windowEnd;

    @Column(name = "route_ref")
    private String routeRef;

    @Convert(converter = CalendarDateConverter.class)
    @Column(name = "valid_from", nullable = false, columnDefinition = "date")
    private LocalDate validFrom;

    @Convert(converter = CalendarDateConverter.class)
    @Column(name = "valid_to", columnDefinition = "date")
    private LocalDate validTo;

    protected StoreDeliverySchedule() {
    }

    public StoreDeliverySchedule(String tenantId) {
        super(tenantId);
    }

    public Long getStoreId() { return storeId; }
    public void setStoreId(Long storeId) { this.storeId = storeId; }
    public String getSourceFacilityRef() { return sourceFacilityRef; }
    public void setSourceFacilityRef(String sourceFacilityRef) { this.sourceFacilityRef = sourceFacilityRef; }
    public Integer getWeekday() { return weekday; }
    public void setWeekday(Integer weekday) { this.weekday = weekday; }
    public LocalTime getWindowStart() { return windowStart; }
    public void setWindowStart(LocalTime windowStart) { this.windowStart = windowStart; }
    public LocalTime getWindowEnd() { return windowEnd; }
    public void setWindowEnd(LocalTime windowEnd) { this.windowEnd = windowEnd; }
    public String getRouteRef() { return routeRef; }
    public void setRouteRef(String routeRef) { this.routeRef = routeRef; }
    public LocalDate getValidFrom() { return validFrom; }
    public void setValidFrom(LocalDate validFrom) { this.validFrom = validFrom; }
    public LocalDate getValidTo() { return validTo; }
    public void setValidTo(LocalDate validTo) { this.validTo = validTo; }

    public interface Repository extends GovernedRepository<StoreDeliverySchedule> {
        java.util.List<StoreDeliverySchedule> findByTenantIdAndStoreId(String tenantId, Long storeId);
    }
}
