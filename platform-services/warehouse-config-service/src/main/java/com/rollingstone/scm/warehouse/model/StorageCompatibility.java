package com.rollingstone.scm.warehouse.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/**
 * Whether goods of a handling class (item-service handling profile: FRAGILE, HEAVY ...) may be stored in a location
 * type of this warehouse. No rule = allowed; an ACTIVE rule with allowed = false segregates them.
 */
@Entity
@Table(name = "storage_compatibility")
public class StorageCompatibility extends GovernedEntity {

    @Column(name = "warehouse_id", nullable = false, updatable = false)
    private Long warehouseId;

    @Column(name = "location_type_id", nullable = false, updatable = false)
    private Long locationTypeId;

    @Column(name = "handling_class", nullable = false, updatable = false, length = 64)
    private String handlingClass;

    @Column(name = "allowed", nullable = false)
    private Boolean allowed;

    protected StorageCompatibility() {
    }

    public StorageCompatibility(String tenantId, Long warehouseId, Long locationTypeId, String handlingClass) {
        super(tenantId);
        this.warehouseId = warehouseId;
        this.locationTypeId = locationTypeId;
        this.handlingClass = handlingClass;
    }

    public void update(boolean allowed) {
        this.allowed = allowed;
    }

    public Long getWarehouseId() { return warehouseId; }
    public Long getLocationTypeId() { return locationTypeId; }
    public String getHandlingClass() { return handlingClass; }
    public boolean isAllowed() { return Boolean.TRUE.equals(allowed); }

    public interface Repository extends GovernedRepository<StorageCompatibility> {
        java.util.Optional<StorageCompatibility> findByTenantIdAndWarehouseIdAndLocationTypeIdAndHandlingClass(String tenantId, Long warehouseId,
                                                                                                             Long locationTypeId, String handlingClass);
        java.util.List<StorageCompatibility> findByTenantIdAndWarehouseIdAndHandlingClassAndLifecycleStatus(String tenantId, Long warehouseId,
                                                                                                          String handlingClass, GovernedEntity.Lifecycle status);
        long countByTenantIdAndWarehouseIdAndLifecycleStatus(String tenantId, Long warehouseId, GovernedEntity.Lifecycle status);
    }
}
