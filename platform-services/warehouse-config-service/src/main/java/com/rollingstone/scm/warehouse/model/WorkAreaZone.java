package com.rollingstone.scm.warehouse.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/** A zone that belongs to a work area. */
@Entity
@Table(name = "work_area_zone")
public class WorkAreaZone extends GovernedEntity {

    @Column(name = "work_area_id", nullable = false, updatable = false)
    private Long workAreaId;

    @Column(name = "zone_id", nullable = false, updatable = false)
    private Long zoneId;

    protected WorkAreaZone() {
    }

    public WorkAreaZone(String tenantId, Long workAreaId, Long zoneId) {
        super(tenantId);
        this.workAreaId = workAreaId;
        this.zoneId = zoneId;
    }

    public Long getWorkAreaId() { return workAreaId; }
    public Long getZoneId() { return zoneId; }

    public interface Repository extends GovernedRepository<WorkAreaZone> {
        java.util.Optional<WorkAreaZone> findByTenantIdAndWorkAreaIdAndZoneId(String tenantId, Long workAreaId, Long zoneId);
        java.util.List<WorkAreaZone> findByTenantIdAndWorkAreaId(String tenantId, Long workAreaId);
        long countByTenantIdAndWorkAreaIdAndLifecycleStatus(String tenantId, Long workAreaId, GovernedEntity.Lifecycle status);
        long countByTenantIdAndZoneIdAndLifecycleStatus(String tenantId, Long zoneId, GovernedEntity.Lifecycle status);
    }
}
