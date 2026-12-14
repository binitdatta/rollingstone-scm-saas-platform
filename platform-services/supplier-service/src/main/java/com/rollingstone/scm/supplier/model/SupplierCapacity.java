package com.rollingstone.scm.supplier.model;

import java.math.BigDecimal;
import java.time.LocalDate;
import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/** How much of an item a supplier site can deliver in a period, and how much of it is already committed. */
@Entity
@Table(name = "supplier_capacity")
public class SupplierCapacity extends GovernedEntity {

    @Column(name = "supplier_item_site_id", nullable = false)
    private Long supplierItemSiteId;

    @Convert(converter = CalendarDateConverter.class)
    @Column(name = "period_start", nullable = false, columnDefinition = "date")
    private LocalDate periodStart;

    @Convert(converter = CalendarDateConverter.class)
    @Column(name = "period_end", nullable = false, columnDefinition = "date")
    private LocalDate periodEnd;

    @Column(name = "available_quantity", nullable = false, precision = 20, scale = 6)
    private BigDecimal availableQuantity;

    @Column(name = "committed_quantity", nullable = false, precision = 20, scale = 6)
    private BigDecimal committedQuantity;

    protected SupplierCapacity() {
    }

    public SupplierCapacity(String tenantId) {
        super(tenantId);
    }

    public void update(Long supplierItemSiteId, LocalDate periodStart, LocalDate periodEnd, BigDecimal availableQuantity, BigDecimal committedQuantity) {
        this.supplierItemSiteId = supplierItemSiteId;
        this.periodStart = periodStart;
        this.periodEnd = periodEnd;
        this.availableQuantity = availableQuantity;
        this.committedQuantity = committedQuantity;
    }

    public Long getSupplierItemSiteId() { return supplierItemSiteId; }
    public LocalDate getPeriodStart() { return periodStart; }
    public LocalDate getPeriodEnd() { return periodEnd; }
    public BigDecimal getAvailableQuantity() { return availableQuantity; }
    public BigDecimal getCommittedQuantity() { return committedQuantity; }

    public interface Repository extends GovernedRepository<SupplierCapacity> {
        java.util.List<SupplierCapacity> findByTenantIdAndSupplierItemSiteId(String tenantId, Long itemSiteId);
        long countByTenantIdAndSupplierItemSiteIdAndLifecycleStatus(String tenantId, Long itemSiteId, GovernedEntity.Lifecycle status);
    }
}
