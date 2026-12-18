package com.rollingstone.scm.inventory.stock;

import java.math.BigDecimal;
import java.util.List;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import com.rollingstone.scm.inventory.model.GovernedEntity;
import com.rollingstone.scm.inventory.model.GovernedRepository;

/** The part of an allocation reserved on one balance: reserved = consumed (issued) + released (given back) + still open. */
@Entity
@Table(name = "allocation_detail")
public class AllocationDetail extends GovernedEntity {

    @Column(name = "facility_ref", nullable = false, updatable = false, length = 64)
    private String facilityRef;

    @Column(name = "owner_id", nullable = false, updatable = false)
    private Long ownerId;

    @Column(name = "item_ref", nullable = false, updatable = false, length = 64)
    private String itemRef;

    @Column(name = "allocation_id", nullable = false, updatable = false)
    private Long allocationId;

    @Column(name = "balance_id", nullable = false, updatable = false)
    private Long balanceId;

    @Column(name = "reserved_qty", nullable = false, precision = 20, scale = 6)
    private BigDecimal reservedQty;

    @Column(name = "consumed_qty", nullable = false, precision = 20, scale = 6)
    private BigDecimal consumedQty;

    @Column(name = "released_qty", nullable = false, precision = 20, scale = 6)
    private BigDecimal releasedQty;

    protected AllocationDetail() {
    }

    public AllocationDetail(Allocation a, StockBalance b, BigDecimal reserved) {
        super(a.getTenantId());
        this.facilityRef = a.getFacilityRef();
        this.ownerId = a.getOwnerId();
        this.itemRef = a.getItemRef();
        this.allocationId = a.getId();
        this.balanceId = b.getId();
        this.reservedQty = reserved;
        this.consumedQty = BigDecimal.ZERO;
        this.releasedQty = BigDecimal.ZERO;
    }

    public String getFacilityRef() { return facilityRef; }
    public Long getOwnerId() { return ownerId; }
    public String getItemRef() { return itemRef; }
    public Long getAllocationId() { return allocationId; }
    public Long getBalanceId() { return balanceId; }
    public BigDecimal getReservedQty() { return reservedQty; }
    public BigDecimal getConsumedQty() { return consumedQty; }
    public BigDecimal getReleasedQty() { return releasedQty; }

    /** Reserved and neither issued nor released. */
    public BigDecimal open() {
        return reservedQty.subtract(consumedQty).subtract(releasedQty);
    }

    public void consume(BigDecimal qty) { this.consumedQty = consumedQty.add(qty); }
    public void release(BigDecimal qty) { this.releasedQty = releasedQty.add(qty); }

    public interface Repository extends GovernedRepository<AllocationDetail> {
        List<AllocationDetail> findByTenantIdAndAllocationIdOrderById(String tenantId, Long allocationId);

        List<AllocationDetail> findByTenantIdAndBalanceId(String tenantId, Long balanceId);
    }
}
