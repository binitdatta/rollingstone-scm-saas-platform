package com.rollingstone.scm.carrier.model;

import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.time.LocalDate;

/** A carrier's service on a lane for a period: how many days it takes and how much the tenant prefers it. */
@Entity
@Table(name = "carrier_lane")
public class CarrierLane extends GovernedEntity {

    @Column(name = "carrier_id", nullable = false)
    private Long carrierId;

    @Column(name = "service_id", nullable = false)
    private Long serviceId;

    @Column(name = "lane_id", nullable = false)
    private Long laneId;

    @Column(name = "transit_days", nullable = false, columnDefinition = "int unsigned")
    private Integer transitDays;

    @Column(name = "priority", nullable = false, columnDefinition = "int unsigned")
    private Integer priority;

    @Convert(converter = CalendarDateConverter.class)
    @Column(name = "valid_from", nullable = false, columnDefinition = "date")
    private LocalDate validFrom;

    @Convert(converter = CalendarDateConverter.class)
    @Column(name = "valid_to", columnDefinition = "date")
    private LocalDate validTo;

    protected CarrierLane() {
    }

    public CarrierLane(String tenantId) {
        super(tenantId);
    }

    public Long getCarrierId() { return carrierId; }
    public void setCarrierId(Long carrierId) { this.carrierId = carrierId; }
    public Long getServiceId() { return serviceId; }
    public void setServiceId(Long serviceId) { this.serviceId = serviceId; }
    public Long getLaneId() { return laneId; }
    public void setLaneId(Long laneId) { this.laneId = laneId; }
    public Integer getTransitDays() { return transitDays; }
    public void setTransitDays(Integer transitDays) { this.transitDays = transitDays; }
    public Integer getPriority() { return priority; }
    public void setPriority(Integer priority) { this.priority = priority; }
    public LocalDate getValidFrom() { return validFrom; }
    public void setValidFrom(LocalDate validFrom) { this.validFrom = validFrom; }
    public LocalDate getValidTo() { return validTo; }
    public void setValidTo(LocalDate validTo) { this.validTo = validTo; }

    public interface Repository extends GovernedRepository<CarrierLane> {
        java.util.List<CarrierLane> findByTenantIdAndCarrierId(String tenantId, Long carrierId);
        java.util.List<CarrierLane> findByTenantIdAndLaneId(String tenantId, Long laneId);
        java.util.List<CarrierLane> findByTenantIdAndServiceId(String tenantId, Long serviceId);
    }
}
