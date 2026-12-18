package com.rollingstone.scm.inventory.stock;

import java.math.BigDecimal;
import java.util.List;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import com.rollingstone.scm.inventory.model.GovernedEntity;
import com.rollingstone.scm.inventory.model.GovernedRepository;

/** One balance's numbers in a snapshot. */
@Entity
@Table(name = "inventory_snapshot_line")
public class InventorySnapshotLine extends GovernedEntity {

    @Column(name = "snapshot_id", nullable = false, updatable = false)
    private Long snapshotId;

    @Column(name = "balance_id", nullable = false, updatable = false)
    private Long balanceId;

    @Column(name = "on_hand", nullable = false, updatable = false, precision = 20, scale = 6)
    private BigDecimal onHand;

    @Column(name = "allocated", nullable = false, updatable = false, precision = 20, scale = 6)
    private BigDecimal allocated;

    @Column(name = "held", nullable = false, updatable = false, precision = 20, scale = 6)
    private BigDecimal held;

    protected InventorySnapshotLine() {
    }

    public InventorySnapshotLine(String tenantId, Long snapshotId, StockBalance b) {
        super(tenantId);
        this.snapshotId = snapshotId;
        this.balanceId = b.getId();
        this.onHand = b.getOnHand();
        this.allocated = b.getAllocated();
        this.held = b.getHeld();
    }

    public Long getSnapshotId() { return snapshotId; }
    public Long getBalanceId() { return balanceId; }
    public BigDecimal getOnHand() { return onHand; }
    public BigDecimal getAllocated() { return allocated; }
    public BigDecimal getHeld() { return held; }

    public interface Repository extends GovernedRepository<InventorySnapshotLine> {
        List<InventorySnapshotLine> findByTenantIdAndSnapshotIdOrderById(String tenantId, Long snapshotId);

        long countByTenantIdAndSnapshotId(String tenantId, Long snapshotId);
    }
}
