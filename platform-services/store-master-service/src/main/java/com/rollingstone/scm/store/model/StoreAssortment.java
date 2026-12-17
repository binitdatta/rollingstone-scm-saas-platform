package com.rollingstone.scm.store.model;

import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.time.LocalDate;

/** An assortment (range of items in item-service) a store carries for a period. */
@Entity
@Table(name = "store_assortment")
public class StoreAssortment extends GovernedEntity {

    @Column(name = "store_id", nullable = false)
    private Long storeId;

    @Column(name = "assortment_ref", nullable = false)
    private String assortmentRef;

    @Convert(converter = CalendarDateConverter.class)
    @Column(name = "valid_from", nullable = false, columnDefinition = "date")
    private LocalDate validFrom;

    @Convert(converter = CalendarDateConverter.class)
    @Column(name = "valid_to", columnDefinition = "date")
    private LocalDate validTo;

    protected StoreAssortment() {
    }

    public StoreAssortment(String tenantId) {
        super(tenantId);
    }

    public Long getStoreId() { return storeId; }
    public void setStoreId(Long storeId) { this.storeId = storeId; }
    public String getAssortmentRef() { return assortmentRef; }
    public void setAssortmentRef(String assortmentRef) { this.assortmentRef = assortmentRef; }
    public LocalDate getValidFrom() { return validFrom; }
    public void setValidFrom(LocalDate validFrom) { this.validFrom = validFrom; }
    public LocalDate getValidTo() { return validTo; }
    public void setValidTo(LocalDate validTo) { this.validTo = validTo; }

    public interface Repository extends GovernedRepository<StoreAssortment> {
        java.util.List<StoreAssortment> findByTenantIdAndStoreId(String tenantId, Long storeId);
    }
}
