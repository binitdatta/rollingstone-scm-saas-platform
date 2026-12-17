package com.rollingstone.scm.warehouse.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/** An area of one warehouse with one purpose (receiving, reserve, pick, staging ...) and, if any, a temperature profile. */
@Entity
@Table(name = "zone")
public class Zone extends GovernedEntity {

    @Column(name = "warehouse_id", nullable = false, updatable = false)
    private Long warehouseId;

    @Column(name = "zone_type_id", nullable = false)
    private Long zoneTypeId;

    @Column(name = "code", nullable = false, updatable = false, length = 64)
    private String code;

    @Column(name = "name", nullable = false, length = 200)
    private String name;

    @Column(name = "temperature_profile_ref", length = 64)
    private String temperatureProfileRef;

    protected Zone() {
    }

    public Zone(String tenantId, Long warehouseId, String code) {
        super(tenantId);
        this.warehouseId = warehouseId;
        this.code = code;
    }

    public void update(Long zoneTypeId, String name, String temperatureProfileRef) {
        this.zoneTypeId = zoneTypeId;
        this.name = name;
        this.temperatureProfileRef = temperatureProfileRef;
    }

    public Long getWarehouseId() { return warehouseId; }
    public Long getZoneTypeId() { return zoneTypeId; }
    public String getCode() { return code; }
    public String getName() { return name; }
    public String getTemperatureProfileRef() { return temperatureProfileRef; }

    public interface Repository extends GovernedRepository<Zone> {
        java.util.Optional<Zone> findByTenantIdAndWarehouseIdAndCode(String tenantId, Long warehouseId, String code);
        java.util.List<Zone> findByTenantIdAndWarehouseIdOrderByCode(String tenantId, Long warehouseId);
        long countByTenantIdAndWarehouseIdAndLifecycleStatus(String tenantId, Long warehouseId, GovernedEntity.Lifecycle status);
        long countByTenantIdAndZoneTypeIdAndLifecycleStatus(String tenantId, Long zoneTypeId, GovernedEntity.Lifecycle status);
    }
}
