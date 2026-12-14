package com.rollingstone.scm.item.model;

import java.math.BigDecimal;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/** How one facility handles an item for one stock owner: pick quantities, pick unit, storage class. */
@Entity
@Table(name = "item_facility_profile")
public class ItemFacilityProfile extends GovernedEntity {

    @Column(name = "item_id", nullable = false)
    private Long itemId;

    @Column(name = "facility_ref", nullable = false)
    private String facilityRef;

    @Column(name = "inventory_owner_ref", nullable = false)
    private String inventoryOwnerRef;

    @Column(name = "min_pick_quantity", precision = 20, scale = 6)
    private BigDecimal minPickQuantity;

    @Column(name = "max_pick_quantity", precision = 20, scale = 6)
    private BigDecimal maxPickQuantity;

    @Column(name = "preferred_pick_uom_ref")
    private String preferredPickUomRef;

    @Column(name = "storage_class")
    private String storageClass;

    protected ItemFacilityProfile() {
    }

    public ItemFacilityProfile(String tenantId) {
        super(tenantId);
    }

    public void update(Long itemId, String facilityRef, String inventoryOwnerRef, BigDecimal minPickQuantity, BigDecimal maxPickQuantity, String preferredPickUomRef, String storageClass) {
        this.itemId = itemId;
        this.facilityRef = facilityRef;
        this.inventoryOwnerRef = inventoryOwnerRef;
        this.minPickQuantity = minPickQuantity;
        this.maxPickQuantity = maxPickQuantity;
        this.preferredPickUomRef = preferredPickUomRef;
        this.storageClass = storageClass;
    }

    public Long getItemId() { return itemId; }
    public String getFacilityRef() { return facilityRef; }
    public String getInventoryOwnerRef() { return inventoryOwnerRef; }
    public BigDecimal getMinPickQuantity() { return minPickQuantity; }
    public BigDecimal getMaxPickQuantity() { return maxPickQuantity; }
    public String getPreferredPickUomRef() { return preferredPickUomRef; }
    public String getStorageClass() { return storageClass; }

    public interface Repository extends GovernedRepository<ItemFacilityProfile> {
        java.util.Optional<ItemFacilityProfile> findByTenantIdAndItemIdAndFacilityRefAndInventoryOwnerRef(String tenantId, Long itemId, String facilityRef, String inventoryOwnerRef);
        java.util.List<ItemFacilityProfile> findByTenantIdAndItemId(String tenantId, Long itemId);
        java.util.List<ItemFacilityProfile> findByTenantIdAndFacilityRef(String tenantId, String facilityRef);
        long countByTenantIdAndItemIdAndLifecycleStatus(String tenantId, Long itemId, GovernedEntity.Lifecycle status);
    }
}
