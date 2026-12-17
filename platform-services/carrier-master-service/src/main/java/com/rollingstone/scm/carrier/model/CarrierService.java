package com.rollingstone.scm.carrier.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

/** A service level a carrier sells (ground parcel, LTL standard, reefer FTL) with its transit range. */
@Entity
@Table(name = "carrier_service")
public class CarrierService extends GovernedEntity {

    public enum Mode { PARCEL, LTL, FTL, OCEAN, AIR, RAIL, COURIER }

    @Column(name = "carrier_id", nullable = false)
    private Long carrierId;

    @Column(name = "service_code", nullable = false)
    private String serviceCode;

    @Column(name = "name", nullable = false)
    private String name;

    @Enumerated(EnumType.STRING)
    @Column(name = "mode", nullable = false)
    private Mode mode;

    @Column(name = "min_transit_days", nullable = false, columnDefinition = "int unsigned")
    private Integer minTransitDays;

    @Column(name = "max_transit_days", nullable = false, columnDefinition = "int unsigned")
    private Integer maxTransitDays;

    @Column(name = "tracking_supported", nullable = false, columnDefinition = "tinyint unsigned")
    private Boolean trackingSupported;

    protected CarrierService() {
    }

    public CarrierService(String tenantId) {
        super(tenantId);
    }

    public Long getCarrierId() { return carrierId; }
    public void setCarrierId(Long carrierId) { this.carrierId = carrierId; }
    public String getServiceCode() { return serviceCode; }
    public void setServiceCode(String serviceCode) { this.serviceCode = serviceCode; }
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public Mode getMode() { return mode; }
    public void setMode(Mode mode) { this.mode = mode; }
    public Integer getMinTransitDays() { return minTransitDays; }
    public void setMinTransitDays(Integer minTransitDays) { this.minTransitDays = minTransitDays; }
    public Integer getMaxTransitDays() { return maxTransitDays; }
    public void setMaxTransitDays(Integer maxTransitDays) { this.maxTransitDays = maxTransitDays; }
    public Boolean isTrackingSupported() { return trackingSupported; }
    public void setTrackingSupported(Boolean trackingSupported) { this.trackingSupported = trackingSupported; }

    public interface Repository extends GovernedRepository<CarrierService> {
        java.util.List<CarrierService> findByTenantIdAndCarrierId(String tenantId, Long carrierId);
        java.util.Optional<CarrierService> findByTenantIdAndCarrierIdAndServiceCode(String tenantId, Long carrierId, String serviceCode);
    }
}
