package com.rollingstone.scm.inventory.stock;

import java.math.BigDecimal;
import java.util.List;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import com.rollingstone.scm.inventory.model.GovernedEntity;
import com.rollingstone.scm.inventory.model.GovernedRepository;

/** One balance a recall found: the quantity put on hold (0 when nothing was free) and that hold. */
@Entity
@Table(name = "recall_balance")
public class RecallBalance extends GovernedEntity {

    @Column(name = "recall_id", nullable = false, updatable = false)
    private Long recallId;

    @Column(name = "balance_id", nullable = false, updatable = false)
    private Long balanceId;

    @Column(name = "hold_id", updatable = false)
    private Long holdId;

    @Column(name = "quantity", nullable = false, updatable = false, precision = 20, scale = 6)
    private BigDecimal quantity;

    protected RecallBalance() {
    }

    public RecallBalance(String tenantId, Long recallId, Long balanceId, Long holdId, BigDecimal quantity) {
        super(tenantId);
        this.recallId = recallId;
        this.balanceId = balanceId;
        this.holdId = holdId;
        this.quantity = quantity;
    }

    public Long getRecallId() { return recallId; }
    public Long getBalanceId() { return balanceId; }
    public Long getHoldId() { return holdId; }
    public BigDecimal getQuantity() { return quantity; }

    public interface Repository extends GovernedRepository<RecallBalance> {
        List<RecallBalance> findByTenantIdAndRecallIdOrderById(String tenantId, Long recallId);
    }
}
