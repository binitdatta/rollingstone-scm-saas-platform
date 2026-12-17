package com.rollingstone.scm.warehouse.model;

import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

/**
 * A putaway, allocation, picking or replenishment strategy of a warehouse: its method and parameters (rules, JSON),
 * a priority (1 = tried first) and the period it applies in.
 */
@Entity
@Table(name = "warehouse_strategy")
public class WarehouseStrategy extends GovernedEntity {

    public enum StrategyType { PUTAWAY, ALLOCATION, PICKING, REPLENISHMENT }

    @Column(name = "warehouse_id", nullable = false, updatable = false)
    private Long warehouseId;

    @Enumerated(EnumType.STRING)
    @Column(name = "strategy_type", nullable = false, updatable = false)
    private StrategyType strategyType;

    @Column(name = "code", nullable = false, updatable = false, length = 64)
    private String code;

    @Column(name = "priority", nullable = false, columnDefinition = "int unsigned")
    private Integer priority;

    @Column(name = "rules", nullable = false, columnDefinition = "json")
    private String rules;

    @Column(name = "effective_from", nullable = false)
    private Instant effectiveFrom;

    @Column(name = "effective_to")
    private Instant effectiveTo;

    protected WarehouseStrategy() {
    }

    public WarehouseStrategy(String tenantId, Long warehouseId, StrategyType strategyType, String code) {
        super(tenantId);
        this.warehouseId = warehouseId;
        this.strategyType = strategyType;
        this.code = code;
    }

    public void update(Integer priority, String rules, Instant effectiveFrom, Instant effectiveTo) {
        this.priority = priority;
        this.rules = rules;
        this.effectiveFrom = effectiveFrom;
        this.effectiveTo = effectiveTo;
    }

    public Long getWarehouseId() { return warehouseId; }
    public StrategyType getStrategyType() { return strategyType; }
    public String getCode() { return code; }
    public Integer getPriority() { return priority; }
    public String getRules() { return rules; }
    public Instant getEffectiveFrom() { return effectiveFrom; }
    public Instant getEffectiveTo() { return effectiveTo; }

    public interface Repository extends GovernedRepository<WarehouseStrategy> {
        java.util.List<WarehouseStrategy> findByTenantIdAndWarehouseIdAndStrategyType(String tenantId, Long warehouseId, StrategyType type);
        java.util.List<WarehouseStrategy> findByTenantIdAndWarehouseIdOrderByStrategyTypeAscPriorityAsc(String tenantId, Long warehouseId);
        long countByTenantIdAndWarehouseIdAndLifecycleStatus(String tenantId, Long warehouseId, GovernedEntity.Lifecycle status);
    }
}
