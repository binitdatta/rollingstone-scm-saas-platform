package com.rollingstone.scm.warehouse.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/** An aisle of a zone; traversal order is the order a picker walks the aisles in. */
@Entity
@Table(name = "aisle")
public class Aisle extends GovernedEntity {

    @Column(name = "zone_id", nullable = false, updatable = false)
    private Long zoneId;

    @Column(name = "code", nullable = false, updatable = false, length = 64)
    private String code;

    @Column(name = "traversal_order", nullable = false, columnDefinition = "int unsigned")
    private Integer traversalOrder;

    protected Aisle() {
    }

    public Aisle(String tenantId, Long zoneId, String code) {
        super(tenantId);
        this.zoneId = zoneId;
        this.code = code;
    }

    public void update(Integer traversalOrder) {
        this.traversalOrder = traversalOrder;
    }

    public Long getZoneId() { return zoneId; }
    public String getCode() { return code; }
    public Integer getTraversalOrder() { return traversalOrder; }

    public interface Repository extends GovernedRepository<Aisle> {
        java.util.Optional<Aisle> findByTenantIdAndZoneIdAndCode(String tenantId, Long zoneId, String code);
        java.util.List<Aisle> findByTenantIdAndZoneIdOrderByTraversalOrderAscCodeAsc(String tenantId, Long zoneId);
        long countByTenantIdAndZoneIdAndLifecycleStatus(String tenantId, Long zoneId, GovernedEntity.Lifecycle status);
    }
}
