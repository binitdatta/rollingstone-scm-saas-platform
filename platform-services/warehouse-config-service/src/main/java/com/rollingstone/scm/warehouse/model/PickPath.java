package com.rollingstone.scm.warehouse.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/** A named walking route through pick locations (its steps), and the routing method it follows. */
@Entity
@Table(name = "pick_path")
public class PickPath extends GovernedEntity {

    @Column(name = "warehouse_id", nullable = false, updatable = false)
    private Long warehouseId;

    @Column(name = "code", nullable = false, updatable = false, length = 64)
    private String code;

    @Column(name = "strategy", nullable = false, length = 64)
    private String strategy;

    protected PickPath() {
    }

    public PickPath(String tenantId, Long warehouseId, String code) {
        super(tenantId);
        this.warehouseId = warehouseId;
        this.code = code;
    }

    public void update(String strategy) {
        this.strategy = strategy;
    }

    public Long getWarehouseId() { return warehouseId; }
    public String getCode() { return code; }
    public String getStrategy() { return strategy; }

    public interface Repository extends GovernedRepository<PickPath> {
        java.util.Optional<PickPath> findByTenantIdAndWarehouseIdAndCode(String tenantId, Long warehouseId, String code);
        java.util.List<PickPath> findByTenantIdAndWarehouseIdOrderByCode(String tenantId, Long warehouseId);
        long countByTenantIdAndWarehouseIdAndLifecycleStatus(String tenantId, Long warehouseId, GovernedEntity.Lifecycle status);
    }
}
