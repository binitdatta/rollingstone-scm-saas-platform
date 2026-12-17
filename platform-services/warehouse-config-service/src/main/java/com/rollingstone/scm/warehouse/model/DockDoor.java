package com.rollingstone.scm.warehouse.model;

import java.math.BigDecimal;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

/** A dock door: which way goods move through it, the longest trailer it takes and the zone where loads are staged. */
@Entity
@Table(name = "dock_door")
public class DockDoor extends GovernedEntity {

    public enum Direction { INBOUND, OUTBOUND, BOTH }

    @Column(name = "warehouse_id", nullable = false, updatable = false)
    private Long warehouseId;

    @Column(name = "code", nullable = false, updatable = false, length = 64)
    private String code;

    @Enumerated(EnumType.STRING)
    @Column(name = "direction", nullable = false)
    private Direction direction;

    @Column(name = "staging_zone_id")
    private Long stagingZoneId;

    @Column(name = "max_trailer_length_m", precision = 8, scale = 3)
    private BigDecimal maxTrailerLengthM;

    protected DockDoor() {
    }

    public DockDoor(String tenantId, Long warehouseId, String code) {
        super(tenantId);
        this.warehouseId = warehouseId;
        this.code = code;
    }

    public void update(Direction direction, Long stagingZoneId, BigDecimal maxTrailerLengthM) {
        this.direction = direction;
        this.stagingZoneId = stagingZoneId;
        this.maxTrailerLengthM = maxTrailerLengthM;
    }

    public Long getWarehouseId() { return warehouseId; }
    public String getCode() { return code; }
    public Direction getDirection() { return direction; }
    public Long getStagingZoneId() { return stagingZoneId; }
    public BigDecimal getMaxTrailerLengthM() { return maxTrailerLengthM; }

    public interface Repository extends GovernedRepository<DockDoor> {
        java.util.Optional<DockDoor> findByTenantIdAndWarehouseIdAndCode(String tenantId, Long warehouseId, String code);
        java.util.List<DockDoor> findByTenantIdAndWarehouseIdOrderByCode(String tenantId, Long warehouseId);
        long countByTenantIdAndWarehouseIdAndLifecycleStatus(String tenantId, Long warehouseId, GovernedEntity.Lifecycle status);
        long countByTenantIdAndStagingZoneIdAndLifecycleStatus(String tenantId, Long zoneId, GovernedEntity.Lifecycle status);
    }
}
