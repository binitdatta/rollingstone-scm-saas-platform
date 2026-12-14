package com.rollingstone.scm.item.model;

import java.math.BigDecimal;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/** One component of a kit or bundle item and how many of it one kit contains. */
@Entity
@Table(name = "kit_component")
public class KitComponent extends GovernedEntity {

    @Column(name = "kit_item_id", nullable = false)
    private Long kitItemId;

    @Column(name = "component_item_id", nullable = false)
    private Long componentItemId;

    @Column(name = "quantity", nullable = false, precision = 20, scale = 6)
    private BigDecimal quantity;

    protected KitComponent() {
    }

    public KitComponent(String tenantId) {
        super(tenantId);
    }

    public void update(Long kitItemId, Long componentItemId, BigDecimal quantity) {
        this.kitItemId = kitItemId;
        this.componentItemId = componentItemId;
        this.quantity = quantity;
    }

    public Long getKitItemId() { return kitItemId; }
    public Long getComponentItemId() { return componentItemId; }
    public BigDecimal getQuantity() { return quantity; }

    public interface Repository extends GovernedRepository<KitComponent> {
        java.util.Optional<KitComponent> findByTenantIdAndKitItemIdAndComponentItemId(String tenantId, Long kitItemId, Long componentItemId);
        java.util.List<KitComponent> findByTenantIdAndKitItemId(String tenantId, Long kitItemId);
        java.util.List<KitComponent> findByTenantIdAndComponentItemId(String tenantId, Long componentItemId);
        long countByTenantIdAndKitItemIdAndLifecycleStatus(String tenantId, Long itemId, GovernedEntity.Lifecycle status);
        long countByTenantIdAndComponentItemIdAndLifecycleStatus(String tenantId, Long itemId, GovernedEntity.Lifecycle status);
    }
}
