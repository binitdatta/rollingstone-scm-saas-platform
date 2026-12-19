package com.rollingstone.scm.inbound.receiving;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Collection;
import java.util.List;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.rollingstone.scm.inbound.model.GovernedEntity;
import com.rollingstone.scm.inbound.model.GovernedRepository;

/**
 * The command log: one row per receipt line and target (INVENTORY_RECEIPT to inventory-service, PO_RECEIPT to
 * purchase-order-service), written in the same transaction as the receipt. command_id is sent as the target's
 * idempotency key, so resending is safe. PENDING rows are sent by ReceiptDispatcher until CONFIRMED; a refusal
 * (4xx) or too many attempts makes them FAILED until a supervisor resends them.
 */
@Entity
@Table(name = "receipt_inventory_command")
public class ReceiptCommand extends GovernedEntity {

    public enum Type { INVENTORY_RECEIPT, PO_RECEIPT }

    public enum Status { PENDING, CONFIRMED, FAILED }

    @Column(name = "receipt_line_id", nullable = false, updatable = false)
    private Long receiptLineId;

    @Column(name = "command_id", nullable = false, updatable = false, columnDefinition = "binary(16)", length = 16)
    private byte[] commandId;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "command_type", nullable = false, updatable = false, length = 64)
    private Type commandType;

    @Column(name = "quantity", nullable = false, updatable = false, precision = 20, scale = 6)
    private BigDecimal quantity;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "status", nullable = false, length = 64)
    private Status status;

    @Column(name = "inventory_transaction_ref")
    private Long inventoryTransactionRef;

    @Column(name = "submitted_at", nullable = false, updatable = false)
    private Instant submittedAt;

    @Column(name = "confirmed_at")
    private Instant confirmedAt;

    @Column(name = "target_reference", length = 64)
    private String targetReference;

    @Column(name = "attempts", nullable = false)
    private Integer attempts;

    @Column(name = "last_error", length = 1000)
    private String lastError;

    @Column(name = "next_attempt_at")
    private Instant nextAttemptAt;

    protected ReceiptCommand() {
    }

    public ReceiptCommand(String tenantId, Long receiptLineId, byte[] commandId, Type commandType, BigDecimal quantity, Instant submittedAt) {
        super(tenantId);
        this.receiptLineId = receiptLineId;
        this.commandId = commandId;
        this.commandType = commandType;
        this.quantity = quantity;
        this.submittedAt = submittedAt;
    }

    public Long getReceiptLineId() { return receiptLineId; }
    public byte[] getCommandId() { return commandId; }
    public Type getCommandType() { return commandType; }
    public BigDecimal getQuantity() { return quantity; }
    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }
    public Long getInventoryTransactionRef() { return inventoryTransactionRef; }
    public void setInventoryTransactionRef(Long inventoryTransactionRef) { this.inventoryTransactionRef = inventoryTransactionRef; }
    public Instant getSubmittedAt() { return submittedAt; }
    public Instant getConfirmedAt() { return confirmedAt; }
    public void setConfirmedAt(Instant confirmedAt) { this.confirmedAt = confirmedAt; }
    public String getTargetReference() { return targetReference; }
    public void setTargetReference(String targetReference) { this.targetReference = targetReference; }
    public Integer getAttempts() { return attempts; }
    public void setAttempts(Integer attempts) { this.attempts = attempts; }
    public String getLastError() { return lastError; }
    public void setLastError(String lastError) { this.lastError = lastError; }
    public Instant getNextAttemptAt() { return nextAttemptAt; }
    public void setNextAttemptAt(Instant nextAttemptAt) { this.nextAttemptAt = nextAttemptAt; }

    public interface Repository extends GovernedRepository<ReceiptCommand> {
        List<ReceiptCommand> findByTenantIdAndReceiptLineIdIn(String tenantId, Collection<Long> receiptLineIds);

        List<ReceiptCommand> findByTenantIdAndReceiptLineIdInAndStatus(String tenantId, Collection<Long> receiptLineIds, Status status);

        long countByTenantIdAndStatus(String tenantId, Status status);

        Page<ReceiptCommand> findByTenantIdAndStatus(String tenantId, Status status, Pageable pageable);

        /** Commands still to send, oldest first, across tenants (the dispatcher's work list). */
        @Query("select e from ReceiptCommand e where e.status = :status and (e.nextAttemptAt is null or e.nextAttemptAt <= :now) order by e.id")
        List<ReceiptCommand> due(@Param("status") Status status, @Param("now") java.time.Instant now, Pageable pageable);
        @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
        @Query("select e from ReceiptCommand e where e.id = :id")
        ReceiptCommand lockById(@Param("id") Long id);
    }
}
