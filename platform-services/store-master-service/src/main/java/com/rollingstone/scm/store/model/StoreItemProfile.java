package com.rollingstone.scm.store.model;

import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.LocalDate;

/** How much of an item a store keeps: minimum, maximum, presentation stock, reorder point, order multiple. */
@Entity
@Table(name = "store_item_profile")
public class StoreItemProfile extends GovernedEntity {

    @Column(name = "store_id", nullable = false)
    private Long storeId;

    @Column(name = "item_ref", nullable = false)
    private String itemRef;

    @Column(name = "min_stock", nullable = false, precision = 20, scale = 6)
    private BigDecimal minStock;

    @Column(name = "max_stock", nullable = false, precision = 20, scale = 6)
    private BigDecimal maxStock;

    @Column(name = "presentation_stock", nullable = false, precision = 20, scale = 6)
    private BigDecimal presentationStock;

    @Column(name = "reorder_point", nullable = false, precision = 20, scale = 6)
    private BigDecimal reorderPoint;

    @Column(name = "order_multiple", nullable = false, precision = 20, scale = 6)
    private BigDecimal orderMultiple;

    @Column(name = "case_only", nullable = false, columnDefinition = "tinyint unsigned")
    private Boolean caseOnly;

    @Convert(converter = CalendarDateConverter.class)
    @Column(name = "valid_from", nullable = false, columnDefinition = "date")
    private LocalDate validFrom;

    @Convert(converter = CalendarDateConverter.class)
    @Column(name = "valid_to", columnDefinition = "date")
    private LocalDate validTo;

    protected StoreItemProfile() {
    }

    public StoreItemProfile(String tenantId) {
        super(tenantId);
    }

    public Long getStoreId() { return storeId; }
    public void setStoreId(Long storeId) { this.storeId = storeId; }
    public String getItemRef() { return itemRef; }
    public void setItemRef(String itemRef) { this.itemRef = itemRef; }
    public BigDecimal getMinStock() { return minStock; }
    public void setMinStock(BigDecimal minStock) { this.minStock = minStock; }
    public BigDecimal getMaxStock() { return maxStock; }
    public void setMaxStock(BigDecimal maxStock) { this.maxStock = maxStock; }
    public BigDecimal getPresentationStock() { return presentationStock; }
    public void setPresentationStock(BigDecimal presentationStock) { this.presentationStock = presentationStock; }
    public BigDecimal getReorderPoint() { return reorderPoint; }
    public void setReorderPoint(BigDecimal reorderPoint) { this.reorderPoint = reorderPoint; }
    public BigDecimal getOrderMultiple() { return orderMultiple; }
    public void setOrderMultiple(BigDecimal orderMultiple) { this.orderMultiple = orderMultiple; }
    public Boolean isCaseOnly() { return caseOnly; }
    public void setCaseOnly(Boolean caseOnly) { this.caseOnly = caseOnly; }
    public LocalDate getValidFrom() { return validFrom; }
    public void setValidFrom(LocalDate validFrom) { this.validFrom = validFrom; }
    public LocalDate getValidTo() { return validTo; }
    public void setValidTo(LocalDate validTo) { this.validTo = validTo; }

    public interface Repository extends GovernedRepository<StoreItemProfile> {
        java.util.List<StoreItemProfile> findByTenantIdAndStoreId(String tenantId, Long storeId);
        java.util.List<StoreItemProfile> findByTenantIdAndStoreIdAndItemRef(String tenantId, Long storeId, String itemRef);
    }
}
