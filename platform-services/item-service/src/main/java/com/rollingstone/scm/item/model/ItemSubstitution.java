package com.rollingstone.scm.item.model;

import java.math.BigDecimal;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/** An approved substitute for an item when it is out of stock, in priority order. */
@Entity
@Table(name = "item_substitution")
public class ItemSubstitution extends GovernedEntity {

    @Column(name = "item_id", nullable = false)
    private Long itemId;

    @Column(name = "substitute_item_id", nullable = false)
    private Long substituteItemId;

    @Column(name = "priority", nullable = false, columnDefinition = "smallint unsigned")
    private Integer priority;

    @Column(name = "quantity_ratio", nullable = false, precision = 20, scale = 6)
    private BigDecimal quantityRatio;

    protected ItemSubstitution() {
    }

    public ItemSubstitution(String tenantId) {
        super(tenantId);
    }

    public void update(Long itemId, Long substituteItemId, Integer priority, BigDecimal quantityRatio) {
        this.itemId = itemId;
        this.substituteItemId = substituteItemId;
        this.priority = priority;
        this.quantityRatio = quantityRatio;
    }

    public Long getItemId() { return itemId; }
    public Long getSubstituteItemId() { return substituteItemId; }
    public Integer getPriority() { return priority; }
    public BigDecimal getQuantityRatio() { return quantityRatio; }

    public interface Repository extends GovernedRepository<ItemSubstitution> {
        java.util.Optional<ItemSubstitution> findByTenantIdAndItemIdAndSubstituteItemId(String tenantId, Long itemId, Long substituteItemId);
        java.util.List<ItemSubstitution> findByTenantIdAndItemId(String tenantId, Long itemId);
        long countByTenantIdAndItemIdAndLifecycleStatus(String tenantId, Long itemId, GovernedEntity.Lifecycle status);
        long countByTenantIdAndSubstituteItemIdAndLifecycleStatus(String tenantId, Long itemId, GovernedEntity.Lifecycle status);
    }
}
