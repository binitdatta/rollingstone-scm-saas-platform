package com.rollingstone.scm.warehouse.model;

import java.math.BigDecimal;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/** One piece of material handling equipment of a warehouse (forklift FL-07, conveyor CV-1 ...). */
@Entity
@Table(name = "equipment")
public class Equipment extends GovernedEntity {

    @Column(name = "warehouse_id", nullable = false, updatable = false)
    private Long warehouseId;

    @Column(name = "equipment_type_id", nullable = false)
    private Long equipmentTypeId;

    @Column(name = "code", nullable = false, updatable = false, length = 64)
    private String code;

    @Column(name = "serial_number", length = 128)
    private String serialNumber;

    @Column(name = "max_load_kg", precision = 14, scale = 3)
    private BigDecimal maxLoadKg;

    protected Equipment() {
    }

    public Equipment(String tenantId, Long warehouseId, String code) {
        super(tenantId);
        this.warehouseId = warehouseId;
        this.code = code;
    }

    public void update(Long equipmentTypeId, String serialNumber, BigDecimal maxLoadKg) {
        this.equipmentTypeId = equipmentTypeId;
        this.serialNumber = serialNumber;
        this.maxLoadKg = maxLoadKg;
    }

    public Long getWarehouseId() { return warehouseId; }
    public Long getEquipmentTypeId() { return equipmentTypeId; }
    public String getCode() { return code; }
    public String getSerialNumber() { return serialNumber; }
    public BigDecimal getMaxLoadKg() { return maxLoadKg; }

    public interface Repository extends GovernedRepository<Equipment> {
        java.util.Optional<Equipment> findByTenantIdAndWarehouseIdAndCode(String tenantId, Long warehouseId, String code);
        java.util.List<Equipment> findByTenantIdAndSerialNumber(String tenantId, String serialNumber);
        java.util.List<Equipment> findByTenantIdAndWarehouseIdOrderByCode(String tenantId, Long warehouseId);
        long countByTenantIdAndWarehouseIdAndLifecycleStatus(String tenantId, Long warehouseId, GovernedEntity.Lifecycle status);
        long countByTenantIdAndEquipmentTypeIdAndLifecycleStatus(String tenantId, Long equipmentTypeId, GovernedEntity.Lifecycle status);
    }
}
