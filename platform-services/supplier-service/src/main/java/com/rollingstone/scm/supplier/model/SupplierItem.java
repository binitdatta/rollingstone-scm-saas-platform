package com.rollingstone.scm.supplier.model;

import java.math.BigDecimal;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/** A sourcing relationship: an item the supplier sells, under its own SKU, in a purchase unit, with order minimum and multiple. */
@Entity
@Table(name = "supplier_item")
public class SupplierItem extends GovernedEntity {

    @Column(name = "supplier_id", nullable = false)
    private Long supplierId;

    @Column(name = "item_ref", nullable = false)
    private String itemRef;

    @Column(name = "supplier_sku", nullable = false)
    private String supplierSku;

    @Column(name = "purchase_uom_ref", nullable = false)
    private String purchaseUomRef;

    @Column(name = "base_units_per_purchase_uom", nullable = false, precision = 20, scale = 6)
    private BigDecimal baseUnitsPerPurchaseUom;

    @Column(name = "minimum_order_qty", nullable = false, precision = 20, scale = 6)
    private BigDecimal minimumOrderQty;

    @Column(name = "order_multiple", nullable = false, precision = 20, scale = 6)
    private BigDecimal orderMultiple;

    @Column(name = "approved", nullable = false)
    private Boolean approved;

    protected SupplierItem() {
    }

    public SupplierItem(String tenantId) {
        super(tenantId);
    }

    public void update(Long supplierId, String itemRef, String supplierSku, String purchaseUomRef, BigDecimal baseUnitsPerPurchaseUom, BigDecimal minimumOrderQty, BigDecimal orderMultiple) {
        this.supplierId = supplierId;
        this.itemRef = itemRef;
        this.supplierSku = supplierSku;
        this.purchaseUomRef = purchaseUomRef;
        this.baseUnitsPerPurchaseUom = baseUnitsPerPurchaseUom;
        this.minimumOrderQty = minimumOrderQty;
        this.orderMultiple = orderMultiple;
    }

    public void approve(boolean approved) {
        this.approved = approved;
    }

    public Long getSupplierId() { return supplierId; }
    public String getItemRef() { return itemRef; }
    public String getSupplierSku() { return supplierSku; }
    public String getPurchaseUomRef() { return purchaseUomRef; }
    public BigDecimal getBaseUnitsPerPurchaseUom() { return baseUnitsPerPurchaseUom; }
    public BigDecimal getMinimumOrderQty() { return minimumOrderQty; }
    public BigDecimal getOrderMultiple() { return orderMultiple; }
    public Boolean getApproved() { return approved; }

    public interface Repository extends GovernedRepository<SupplierItem> {
        java.util.Optional<SupplierItem> findByTenantIdAndSupplierIdAndSupplierSku(String tenantId, Long supplierId, String sku);
        java.util.Optional<SupplierItem> findByTenantIdAndSupplierIdAndItemRefAndPurchaseUomRef(String tenantId, Long supplierId, String itemRef, String uom);
        java.util.List<SupplierItem> findByTenantIdAndItemRef(String tenantId, String itemRef);
        java.util.List<SupplierItem> findByTenantIdAndIdIn(String tenantId, java.util.Collection<Long> ids);
        java.util.List<SupplierItem> findByTenantIdAndSupplierId(String tenantId, Long supplierId);
        long countByTenantIdAndSupplierIdAndLifecycleStatus(String tenantId, Long supplierId, GovernedEntity.Lifecycle status);
        long countByTenantIdAndSupplierIdAndLifecycleStatusIn(String tenantId, Long supplierId, java.util.Collection<GovernedEntity.Lifecycle> statuses);
    }
}
