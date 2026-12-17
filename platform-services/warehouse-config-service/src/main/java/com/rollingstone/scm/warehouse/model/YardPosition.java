package com.rollingstone.scm.warehouse.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

/** A spot in the yard: a trailer parking slot, a gate, or a hold area for trailers waiting for a decision. */
@Entity
@Table(name = "yard_position")
public class YardPosition extends GovernedEntity {

    public enum PositionType { PARKING, GATE, HOLD }

    @Column(name = "warehouse_id", nullable = false, updatable = false)
    private Long warehouseId;

    @Column(name = "code", nullable = false, updatable = false, length = 64)
    private String code;

    @Enumerated(EnumType.STRING)
    @Column(name = "position_type", nullable = false)
    private PositionType positionType;

    protected YardPosition() {
    }

    public YardPosition(String tenantId, Long warehouseId, String code) {
        super(tenantId);
        this.warehouseId = warehouseId;
        this.code = code;
    }

    public void update(PositionType positionType) {
        this.positionType = positionType;
    }

    public Long getWarehouseId() { return warehouseId; }
    public String getCode() { return code; }
    public PositionType getPositionType() { return positionType; }

    public interface Repository extends GovernedRepository<YardPosition> {
        java.util.Optional<YardPosition> findByTenantIdAndWarehouseIdAndCode(String tenantId, Long warehouseId, String code);
        java.util.List<YardPosition> findByTenantIdAndWarehouseIdOrderByCode(String tenantId, Long warehouseId);
        long countByTenantIdAndWarehouseIdAndLifecycleStatus(String tenantId, Long warehouseId, GovernedEntity.Lifecycle status);
    }
}
