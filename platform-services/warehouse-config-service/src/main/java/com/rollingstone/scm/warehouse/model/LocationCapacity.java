package com.rollingstone.scm.warehouse.model;

import java.math.BigDecimal;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/** What fits in a location: weight, volume, pallet positions and the clear inside dimensions. One record per location. */
@Entity
@Table(name = "location_capacity")
public class LocationCapacity extends GovernedEntity {

    @Column(name = "location_id", nullable = false, updatable = false)
    private Long locationId;

    @Column(name = "max_weight_kg", precision = 16, scale = 3)
    private BigDecimal maxWeightKg;

    @Column(name = "max_volume_m3", precision = 16, scale = 6)
    private BigDecimal maxVolumeM3;

    @Column(name = "max_pallets", columnDefinition = "int unsigned")
    private Integer maxPallets;

    @Column(name = "length_mm", precision = 14, scale = 3)
    private BigDecimal lengthMm;

    @Column(name = "width_mm", precision = 14, scale = 3)
    private BigDecimal widthMm;

    @Column(name = "height_mm", precision = 14, scale = 3)
    private BigDecimal heightMm;

    protected LocationCapacity() {
    }

    public LocationCapacity(String tenantId, Long locationId) {
        super(tenantId);
        this.locationId = locationId;
    }

    public void update(BigDecimal maxWeightKg, BigDecimal maxVolumeM3, Integer maxPallets, BigDecimal lengthMm, BigDecimal widthMm, BigDecimal heightMm) {
        this.maxWeightKg = maxWeightKg;
        this.maxVolumeM3 = maxVolumeM3;
        this.maxPallets = maxPallets;
        this.lengthMm = lengthMm;
        this.widthMm = widthMm;
        this.heightMm = heightMm;
    }

    public Long getLocationId() { return locationId; }
    public BigDecimal getMaxWeightKg() { return maxWeightKg; }
    public BigDecimal getMaxVolumeM3() { return maxVolumeM3; }
    public Integer getMaxPallets() { return maxPallets; }
    public BigDecimal getLengthMm() { return lengthMm; }
    public BigDecimal getWidthMm() { return widthMm; }
    public BigDecimal getHeightMm() { return heightMm; }

    public interface Repository extends GovernedRepository<LocationCapacity> {
        java.util.Optional<LocationCapacity> findByTenantIdAndLocationId(String tenantId, Long locationId);
        java.util.List<LocationCapacity> findByTenantIdAndLocationIdIn(String tenantId, java.util.Collection<Long> locationIds);
        long countByTenantIdAndLocationIdAndLifecycleStatus(String tenantId, Long locationId, GovernedEntity.Lifecycle status);
    }
}
