package com.rollingstone.scm.warehouse.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

/** A reusable wave: which orders it selects, how big it may get and when it is released to the floor. */
@Entity
@Table(name = "wave_template")
public class WaveTemplate extends GovernedEntity {

    public enum FulfillmentType { ECOMMERCE, STORE, WHOLESALE, TRANSFER, MIXED }

    @Column(name = "warehouse_id", nullable = false, updatable = false)
    private Long warehouseId;

    @Column(name = "code", nullable = false, updatable = false, length = 64)
    private String code;

    @Enumerated(EnumType.STRING)
    @Column(name = "fulfillment_type", nullable = false)
    private FulfillmentType fulfillmentType;

    @Column(name = "max_order_lines", nullable = false, columnDefinition = "int unsigned")
    private Integer maxOrderLines;

    @Column(name = "max_orders", nullable = false, columnDefinition = "int unsigned")
    private Integer maxOrders;

    @Column(name = "selection_rules", nullable = false, columnDefinition = "json")
    private String selectionRules;

    @Column(name = "release_rules", nullable = false, columnDefinition = "json")
    private String releaseRules;

    protected WaveTemplate() {
    }

    public WaveTemplate(String tenantId, Long warehouseId, String code) {
        super(tenantId);
        this.warehouseId = warehouseId;
        this.code = code;
    }

    public void update(FulfillmentType fulfillmentType, Integer maxOrders, Integer maxOrderLines, String selectionRules, String releaseRules) {
        this.fulfillmentType = fulfillmentType;
        this.maxOrders = maxOrders;
        this.maxOrderLines = maxOrderLines;
        this.selectionRules = selectionRules;
        this.releaseRules = releaseRules;
    }

    public Long getWarehouseId() { return warehouseId; }
    public String getCode() { return code; }
    public FulfillmentType getFulfillmentType() { return fulfillmentType; }
    public Integer getMaxOrderLines() { return maxOrderLines; }
    public Integer getMaxOrders() { return maxOrders; }
    public String getSelectionRules() { return selectionRules; }
    public String getReleaseRules() { return releaseRules; }

    public interface Repository extends GovernedRepository<WaveTemplate> {
        java.util.Optional<WaveTemplate> findByTenantIdAndWarehouseIdAndCode(String tenantId, Long warehouseId, String code);
        java.util.List<WaveTemplate> findByTenantIdAndWarehouseIdOrderByCode(String tenantId, Long warehouseId);
        long countByTenantIdAndWarehouseIdAndLifecycleStatus(String tenantId, Long warehouseId, GovernedEntity.Lifecycle status);
    }
}
