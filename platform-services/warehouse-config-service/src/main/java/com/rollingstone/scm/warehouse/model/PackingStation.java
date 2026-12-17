package com.rollingstone.scm.warehouse.model;

import java.math.BigDecimal;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/** A packing station of a PACKING work area: what it packs (singles, multi-item orders, oversize ...) and its scale limit. */
@Entity
@Table(name = "packing_station")
public class PackingStation extends GovernedEntity {

    @Column(name = "work_area_id", nullable = false, updatable = false)
    private Long workAreaId;

    @Column(name = "code", nullable = false, updatable = false, length = 64)
    private String code;

    @Column(name = "station_type", nullable = false, length = 64)
    private String stationType;

    @Column(name = "max_weight_kg", precision = 14, scale = 3)
    private BigDecimal maxWeightKg;

    protected PackingStation() {
    }

    public PackingStation(String tenantId, Long workAreaId, String code) {
        super(tenantId);
        this.workAreaId = workAreaId;
        this.code = code;
    }

    public void update(String stationType, BigDecimal maxWeightKg) {
        this.stationType = stationType;
        this.maxWeightKg = maxWeightKg;
    }

    public Long getWorkAreaId() { return workAreaId; }
    public String getCode() { return code; }
    public String getStationType() { return stationType; }
    public BigDecimal getMaxWeightKg() { return maxWeightKg; }

    public interface Repository extends GovernedRepository<PackingStation> {
        java.util.Optional<PackingStation> findByTenantIdAndWorkAreaIdAndCode(String tenantId, Long workAreaId, String code);
        java.util.List<PackingStation> findByTenantIdAndWorkAreaId(String tenantId, Long workAreaId);
        long countByTenantIdAndWorkAreaIdAndLifecycleStatus(String tenantId, Long workAreaId, GovernedEntity.Lifecycle status);
    }
}
