package com.rollingstone.scm.inventory.stock;

import java.math.BigDecimal;
import java.util.List;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import com.rollingstone.scm.inventory.model.GovernedEntity;
import com.rollingstone.scm.inventory.model.GovernedRepository;

/** One owner/item of a reconciliation: our on hand, theirs, MATCHED or MISMATCHED. */
@Entity
@Table(name = "inventory_reconciliation_line")
public class InventoryReconciliationLine extends GovernedEntity {

    public static final String MATCHED = "MATCHED";
    public static final String MISMATCHED = "MISMATCHED";

    @Column(name = "run_id", nullable = false, updatable = false)
    private Long runId;

    @Column(name = "owner_id", nullable = false, updatable = false)
    private Long ownerId;

    @Column(name = "item_ref", nullable = false, updatable = false, length = 64)
    private String itemRef;

    @Column(name = "local_qty", nullable = false, updatable = false, precision = 20, scale = 6)
    private BigDecimal localQty;

    @Column(name = "external_qty", nullable = false, updatable = false, precision = 20, scale = 6)
    private BigDecimal externalQty;

    @Column(name = "status", nullable = false, length = 64)
    private String status;

    protected InventoryReconciliationLine() {
    }

    public InventoryReconciliationLine(String tenantId, Long runId, Long ownerId, String itemRef, BigDecimal localQty, BigDecimal externalQty) {
        super(tenantId);
        this.runId = runId;
        this.ownerId = ownerId;
        this.itemRef = itemRef;
        this.localQty = localQty;
        this.externalQty = externalQty;
        this.status = localQty.compareTo(externalQty) == 0 ? MATCHED : MISMATCHED;
    }

    public Long getRunId() { return runId; }
    public Long getOwnerId() { return ownerId; }
    public String getItemRef() { return itemRef; }
    public BigDecimal getLocalQty() { return localQty; }
    public BigDecimal getExternalQty() { return externalQty; }
    public String getStatus() { return status; }

    public interface Repository extends GovernedRepository<InventoryReconciliationLine> {
        List<InventoryReconciliationLine> findByTenantIdAndRunIdOrderById(String tenantId, Long runId);
    }
}
