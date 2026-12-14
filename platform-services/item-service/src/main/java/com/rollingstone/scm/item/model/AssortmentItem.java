package com.rollingstone.scm.item.model;

import java.time.LocalDate;
import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/** An item in an assortment for a period (valid from, optionally until). */
@Entity
@Table(name = "assortment_item")
public class AssortmentItem extends GovernedEntity {

    @Column(name = "assortment_id", nullable = false)
    private Long assortmentId;

    @Column(name = "item_id", nullable = false)
    private Long itemId;

    @Convert(converter = CalendarDateConverter.class)
    @Column(name = "valid_from", nullable = false, columnDefinition = "date")
    private LocalDate validFrom;

    @Convert(converter = CalendarDateConverter.class)
    @Column(name = "valid_to", columnDefinition = "date")
    private LocalDate validTo;

    protected AssortmentItem() {
    }

    public AssortmentItem(String tenantId) {
        super(tenantId);
    }

    public void update(Long assortmentId, Long itemId, LocalDate validFrom, LocalDate validTo) {
        this.assortmentId = assortmentId;
        this.itemId = itemId;
        this.validFrom = validFrom;
        this.validTo = validTo;
    }

    public Long getAssortmentId() { return assortmentId; }
    public Long getItemId() { return itemId; }
    public LocalDate getValidFrom() { return validFrom; }
    public LocalDate getValidTo() { return validTo; }

    public interface Repository extends GovernedRepository<AssortmentItem> {
        java.util.List<AssortmentItem> findByTenantIdAndAssortmentId(String tenantId, Long assortmentId);
        java.util.List<AssortmentItem> findByTenantIdAndAssortmentIdAndItemId(String tenantId, Long assortmentId, Long itemId);
        java.util.List<AssortmentItem> findByTenantIdAndItemId(String tenantId, Long itemId);
        long countByTenantIdAndAssortmentIdAndLifecycleStatus(String tenantId, Long assortmentId, GovernedEntity.Lifecycle status);
        long countByTenantIdAndItemIdAndLifecycleStatus(String tenantId, Long itemId, GovernedEntity.Lifecycle status);
    }
}
