package com.rollingstone.scm.inventory.stock;

import java.math.BigDecimal;
import java.util.List;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import com.rollingstone.scm.inventory.model.GovernedEntity;
import com.rollingstone.scm.inventory.model.GovernedRepository;

/** A (partial) release of a hold: how much, why, who decided, and the transaction that lowered the held quantity. */
@Entity
@Table(name = "hold_release")
public class HoldRelease extends GovernedEntity {

    @Column(name = "hold_id", nullable = false, updatable = false)
    private Long holdId;

    @Column(name = "transaction_id", nullable = false, updatable = false)
    private Long transactionId;

    @Column(name = "quantity", nullable = false, updatable = false, precision = 20, scale = 6)
    private BigDecimal quantity;

    @Column(name = "reason_code", nullable = false, updatable = false, length = 64)
    private String reasonCode;

    @Column(name = "approved_by", nullable = false, updatable = false, length = 200)
    private String approvedBy;

    protected HoldRelease() {
    }

    public HoldRelease(String tenantId, Long holdId, Long transactionId, BigDecimal quantity, String reasonCode, String approvedBy) {
        super(tenantId);
        this.holdId = holdId;
        this.transactionId = transactionId;
        this.quantity = quantity;
        this.reasonCode = reasonCode;
        this.approvedBy = approvedBy;
    }

    public Long getHoldId() { return holdId; }
    public Long getTransactionId() { return transactionId; }
    public BigDecimal getQuantity() { return quantity; }
    public String getReasonCode() { return reasonCode; }
    public String getApprovedBy() { return approvedBy; }

    public interface Repository extends GovernedRepository<HoldRelease> {
        List<HoldRelease> findByTenantIdAndHoldIdOrderById(String tenantId, Long holdId);
    }
}
