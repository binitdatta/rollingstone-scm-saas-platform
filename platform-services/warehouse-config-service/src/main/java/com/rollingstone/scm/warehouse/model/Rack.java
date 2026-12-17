package com.rollingstone.scm.warehouse.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/** A rack (or shelving unit) in an aisle; its locations are its bays, levels and positions. */
@Entity
@Table(name = "rack")
public class Rack extends GovernedEntity {

    @Column(name = "aisle_id", nullable = false, updatable = false)
    private Long aisleId;

    @Column(name = "code", nullable = false, updatable = false, length = 64)
    private String code;

    @Column(name = "rack_type", nullable = false, length = 64)
    private String rackType;

    protected Rack() {
    }

    public Rack(String tenantId, Long aisleId, String code) {
        super(tenantId);
        this.aisleId = aisleId;
        this.code = code;
    }

    public void update(String rackType) {
        this.rackType = rackType;
    }

    public Long getAisleId() { return aisleId; }
    public String getCode() { return code; }
    public String getRackType() { return rackType; }

    public interface Repository extends GovernedRepository<Rack> {
        java.util.Optional<Rack> findByTenantIdAndAisleIdAndCode(String tenantId, Long aisleId, String code);
        java.util.List<Rack> findByTenantIdAndAisleIdOrderByCode(String tenantId, Long aisleId);
        long countByTenantIdAndAisleIdAndLifecycleStatus(String tenantId, Long aisleId, GovernedEntity.Lifecycle status);
    }
}
