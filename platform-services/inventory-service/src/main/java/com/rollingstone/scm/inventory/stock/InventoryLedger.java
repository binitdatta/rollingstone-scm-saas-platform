package com.rollingstone.scm.inventory.stock;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.rollingstone.scm.inventory.model.GovernedEntity;
import com.rollingstone.scm.inventory.model.GovernedRepository;

/**
 * One line of a transaction: how much one balance changed (on hand, allocated, held) with the values before and
 * after. Append-only. MySQL checks that after = before + delta and that the result is a valid balance, so a bug in
 * the engine cannot write an inconsistent journal. Replaying a balance's lines in order gives its current numbers.
 */
@Entity
@Table(name = "inventory_ledger")
public class InventoryLedger extends GovernedEntity {

    @Column(name = "transaction_id", nullable = false, updatable = false)
    private Long transactionId;

    @Column(name = "line_number", nullable = false, updatable = false, columnDefinition = "int unsigned")
    private Integer lineNumber;

    @Column(name = "balance_id", nullable = false, updatable = false)
    private Long balanceId;

    @Column(name = "delta_on_hand", nullable = false, updatable = false, precision = 20, scale = 6)
    private BigDecimal deltaOnHand;

    @Column(name = "delta_allocated", nullable = false, updatable = false, precision = 20, scale = 6)
    private BigDecimal deltaAllocated;

    @Column(name = "delta_held", nullable = false, updatable = false, precision = 20, scale = 6)
    private BigDecimal deltaHeld;

    @Column(name = "before_on_hand", nullable = false, updatable = false, precision = 20, scale = 6)
    private BigDecimal beforeOnHand;

    @Column(name = "after_on_hand", nullable = false, updatable = false, precision = 20, scale = 6)
    private BigDecimal afterOnHand;

    @Column(name = "before_allocated", nullable = false, updatable = false, precision = 20, scale = 6)
    private BigDecimal beforeAllocated;

    @Column(name = "after_allocated", nullable = false, updatable = false, precision = 20, scale = 6)
    private BigDecimal afterAllocated;

    @Column(name = "before_held", nullable = false, updatable = false, precision = 20, scale = 6)
    private BigDecimal beforeHeld;

    @Column(name = "after_held", nullable = false, updatable = false, precision = 20, scale = 6)
    private BigDecimal afterHeld;

    protected InventoryLedger() {
    }

    public InventoryLedger(String tenantId, Long transactionId, int lineNumber, StockBalance before, BigDecimal deltaOnHand,
                           BigDecimal deltaAllocated, BigDecimal deltaHeld) {
        super(tenantId);
        this.transactionId = transactionId;
        this.lineNumber = lineNumber;
        this.balanceId = before.getId();
        this.deltaOnHand = deltaOnHand;
        this.deltaAllocated = deltaAllocated;
        this.deltaHeld = deltaHeld;
        this.beforeOnHand = before.getOnHand();
        this.beforeAllocated = before.getAllocated();
        this.beforeHeld = before.getHeld();
        this.afterOnHand = beforeOnHand.add(deltaOnHand);
        this.afterAllocated = beforeAllocated.add(deltaAllocated);
        this.afterHeld = beforeHeld.add(deltaHeld);
    }

    public Long getTransactionId() { return transactionId; }
    public Integer getLineNumber() { return lineNumber; }
    public Long getBalanceId() { return balanceId; }
    public BigDecimal getDeltaOnHand() { return deltaOnHand; }
    public BigDecimal getDeltaAllocated() { return deltaAllocated; }
    public BigDecimal getDeltaHeld() { return deltaHeld; }
    public BigDecimal getBeforeOnHand() { return beforeOnHand; }
    public BigDecimal getAfterOnHand() { return afterOnHand; }
    public BigDecimal getBeforeAllocated() { return beforeAllocated; }
    public BigDecimal getAfterAllocated() { return afterAllocated; }
    public BigDecimal getBeforeHeld() { return beforeHeld; }
    public BigDecimal getAfterHeld() { return afterHeld; }

    public interface Repository extends GovernedRepository<InventoryLedger> {
        List<InventoryLedger> findByTenantIdAndTransactionIdOrderByLineNumber(String tenantId, Long transactionId);

        Page<InventoryLedger> findByTenantIdAndBalanceIdOrderByIdDesc(String tenantId, Long balanceId, Pageable pageable);

        List<InventoryLedger> findByTenantIdAndBalanceIdOrderById(String tenantId, Long balanceId);

        /** Corrections of the balance's on hand posted after a moment (a count is out of date once the balance was corrected). */
        @Query("""
                select count(l) from InventoryLedger l, InventoryTransaction t
                where l.tenantId = :tenantId and l.balanceId = :balanceId and l.deltaOnHand <> 0
                  and t.id = l.transactionId and t.transactionType = 'ADJUST' and t.occurredAt > :since""")
        long countAdjustedSince(@Param("tenantId") String tenantId, @Param("balanceId") Long balanceId, @Param("since") Instant since);
    }
}
