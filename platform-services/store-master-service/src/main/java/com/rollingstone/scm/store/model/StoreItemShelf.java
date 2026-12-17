package com.rollingstone.scm.store.model;

import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.time.LocalDate;

/** Where an item sits on the sales floor: shelf, facings and how many units fit. */
@Entity
@Table(name = "store_item_shelf")
public class StoreItemShelf extends GovernedEntity {

    @Column(name = "store_id", nullable = false)
    private Long storeId;

    @Column(name = "shelf_id", nullable = false)
    private Long shelfId;

    @Column(name = "item_ref", nullable = false)
    private String itemRef;

    @Column(name = "facings", nullable = false, columnDefinition = "int unsigned")
    private Integer facings;

    @Column(name = "capacity_each", nullable = false, columnDefinition = "int unsigned")
    private Integer capacityEach;

    @Convert(converter = CalendarDateConverter.class)
    @Column(name = "valid_from", nullable = false, columnDefinition = "date")
    private LocalDate validFrom;

    @Convert(converter = CalendarDateConverter.class)
    @Column(name = "valid_to", columnDefinition = "date")
    private LocalDate validTo;

    protected StoreItemShelf() {
    }

    public StoreItemShelf(String tenantId) {
        super(tenantId);
    }

    public Long getStoreId() { return storeId; }
    public void setStoreId(Long storeId) { this.storeId = storeId; }
    public Long getShelfId() { return shelfId; }
    public void setShelfId(Long shelfId) { this.shelfId = shelfId; }
    public String getItemRef() { return itemRef; }
    public void setItemRef(String itemRef) { this.itemRef = itemRef; }
    public Integer getFacings() { return facings; }
    public void setFacings(Integer facings) { this.facings = facings; }
    public Integer getCapacityEach() { return capacityEach; }
    public void setCapacityEach(Integer capacityEach) { this.capacityEach = capacityEach; }
    public LocalDate getValidFrom() { return validFrom; }
    public void setValidFrom(LocalDate validFrom) { this.validFrom = validFrom; }
    public LocalDate getValidTo() { return validTo; }
    public void setValidTo(LocalDate validTo) { this.validTo = validTo; }

    public interface Repository extends GovernedRepository<StoreItemShelf> {
        java.util.List<StoreItemShelf> findByTenantIdAndStoreId(String tenantId, Long storeId);
        java.util.List<StoreItemShelf> findByTenantIdAndShelfId(String tenantId, Long shelfId);
        java.util.List<StoreItemShelf> findByTenantIdAndStoreIdAndItemRef(String tenantId, Long storeId, String itemRef);
    }
}
