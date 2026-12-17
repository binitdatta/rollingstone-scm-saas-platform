package com.rollingstone.scm.warehouse.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/** A task assignment boundary: the zones one team works in for one kind of operation (picking, packing ...). */
@Entity
@Table(name = "work_area")
public class WorkArea extends GovernedEntity {

    @Column(name = "warehouse_id", nullable = false, updatable = false)
    private Long warehouseId;

    @Column(name = "code", nullable = false, updatable = false, length = 64)
    private String code;

    @Column(name = "name", nullable = false, length = 200)
    private String name;

    @Column(name = "operation_type", nullable = false, length = 64)
    private String operationType;

    protected WorkArea() {
    }

    public WorkArea(String tenantId, Long warehouseId, String code) {
        super(tenantId);
        this.warehouseId = warehouseId;
        this.code = code;
    }

    public void update(String name, String operationType) {
        this.name = name;
        this.operationType = operationType;
    }

    public Long getWarehouseId() { return warehouseId; }
    public String getCode() { return code; }
    public String getName() { return name; }
    public String getOperationType() { return operationType; }

    public interface Repository extends GovernedRepository<WorkArea> {
        java.util.Optional<WorkArea> findByTenantIdAndWarehouseIdAndCode(String tenantId, Long warehouseId, String code);
        java.util.List<WorkArea> findByTenantIdAndWarehouseIdOrderByCode(String tenantId, Long warehouseId);
        long countByTenantIdAndWarehouseIdAndLifecycleStatus(String tenantId, Long warehouseId, GovernedEntity.Lifecycle status);
    }
}
