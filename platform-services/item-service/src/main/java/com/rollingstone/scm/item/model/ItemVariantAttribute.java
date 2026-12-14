package com.rollingstone.scm.item.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/** A variant attribute of an item (COLOR = Red, SIZE = M) that sets it apart from its siblings. */
@Entity
@Table(name = "item_variant_attribute")
public class ItemVariantAttribute extends GovernedEntity {

    @Column(name = "item_id", nullable = false)
    private Long itemId;

    @Column(name = "attribute_code", nullable = false)
    private String attributeCode;

    @Column(name = "attribute_value", nullable = false)
    private String attributeValue;

    protected ItemVariantAttribute() {
    }

    public ItemVariantAttribute(String tenantId) {
        super(tenantId);
    }

    public void update(Long itemId, String attributeCode, String attributeValue) {
        this.itemId = itemId;
        this.attributeCode = attributeCode;
        this.attributeValue = attributeValue;
    }

    public Long getItemId() { return itemId; }
    public String getAttributeCode() { return attributeCode; }
    public String getAttributeValue() { return attributeValue; }

    public interface Repository extends GovernedRepository<ItemVariantAttribute> {
        java.util.Optional<ItemVariantAttribute> findByTenantIdAndItemIdAndAttributeCode(String tenantId, Long itemId, String attributeCode);
        java.util.List<ItemVariantAttribute> findByTenantIdAndItemId(String tenantId, Long itemId);
        long countByTenantIdAndItemIdAndLifecycleStatus(String tenantId, Long itemId, GovernedEntity.Lifecycle status);
    }
}
