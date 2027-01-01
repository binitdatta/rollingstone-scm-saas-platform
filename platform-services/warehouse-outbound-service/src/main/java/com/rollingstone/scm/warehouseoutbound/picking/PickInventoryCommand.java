package com.rollingstone.scm.warehouseoutbound.picking;

import java.math.BigDecimal;
import java.time.Instant;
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

import com.rollingstone.scm.warehouseoutbound.model.GovernedEntity;
import com.rollingstone.scm.warehouseoutbound.model.GovernedRepository;

/**
 * The command log to inventory-service, written in the same transaction as the pick: ISSUE (a confirmation: take the
 * picked quantity of that balance off hand) or RELEASE (a short pick or a cancelled line: give the reservation back,
 * on one balance when balance_ref is set). Base unit. command_uuid is sent as the Idempotency-Key, so resending is
 * safe. PENDING rows are sent by InventoryDispatcher until CONFIRMED; a refusal (4xx) or too many attempts makes them
 * FAILED until a warehouse supervisor resends them.
 */
@Entity
@Table(name = "pick_inventory_command", catalog = "scm_picking_db")
public class PickInventoryCommand extends GovernedEntity {

    public enum Type { ISSUE, RELEASE }

    public enum Status { PENDING, CONFIRMED, FAILED }

    @Column(name = "confirmation_id", updatable = false)
    private Long confirmationId;

    @Column(name = "short_pick_id", updatable = false)
    private Long shortPickId;

    @Column(name = "cancellation_ref", updatable = false)
    private Long cancellationRef;

    @Column(name = "outbound_order_ref", nullable = false, updatable = false)
    private Long outboundOrderRef;

    @Column(name = "outbound_line_ref", nullable = false, updatable = false)
    private Long outboundLineRef;

    @Column(name = "allocation_key", nullable = false, updatable = false, length = 64)
    private String allocationKey;

    @Column(name = "balance_ref", updatable = false)
    private Long balanceRef;

    @Column(name = "quantity", nullable = false, updatable = false, precision = 20, scale = 6)
    private BigDecimal quantity;

    @Column(name = "on_behalf_of", updatable = false, length = 255)
    private String onBehalfOf;

    @Column(name = "command_uuid", nullable = false, updatable = false, columnDefinition = "binary(16)", length = 16)
    private byte[] commandUuid;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "command_type", nullable = false, updatable = false, length = 64)
    private Type commandType;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "status", nullable = false, length = 64)
    private Status status;

    @Column(name = "inventory_transaction_ref")
    private Long inventoryTransactionRef;

    @Column(name = "requested_at", nullable = false, updatable = false)
    private Instant requestedAt;

    @Column(name = "completed_at")
    private Instant completedAt;

    @Column(name = "target_reference", length = 64)
    private String targetReference;

    @Column(name = "attempts", nullable = false)
    private Integer attempts;

    @Column(name = "last_error", length = 1000)
    private String lastError;

    @Column(name = "next_attempt_at")
    private Instant nextAttemptAt;

    protected PickInventoryCommand() {
    }

    public PickInventoryCommand(String tenantId, Long confirmationId, Long shortPickId, Long cancellationRef, Long outboundOrderRef, Long outboundLineRef, String allocationKey, Long balanceRef, BigDecimal quantity, String onBehalfOf, byte[] commandUuid, Type commandType, Instant requestedAt) {
        super(tenantId);
        this.confirmationId = confirmationId;
        this.shortPickId = shortPickId;
        this.cancellationRef = cancellationRef;
        this.outboundOrderRef = outboundOrderRef;
        this.outboundLineRef = outboundLineRef;
        this.allocationKey = allocationKey;
        this.balanceRef = balanceRef;
        this.quantity = quantity;
        this.onBehalfOf = onBehalfOf;
        this.commandUuid = commandUuid;
        this.commandType = commandType;
        this.requestedAt = requestedAt;
    }

    public Long getConfirmationId() { return confirmationId; }
    public Long getShortPickId() { return shortPickId; }
    public Long getCancellationRef() { return cancellationRef; }
    public Long getOutboundOrderRef() { return outboundOrderRef; }
    public Long getOutboundLineRef() { return outboundLineRef; }
    public String getAllocationKey() { return allocationKey; }
    public Long getBalanceRef() { return balanceRef; }
    public BigDecimal getQuantity() { return quantity; }
    public String getOnBehalfOf() { return onBehalfOf; }
    public byte[] getCommandUuid() { return commandUuid; }
    public Type getCommandType() { return commandType; }
    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }
    public Long getInventoryTransactionRef() { return inventoryTransactionRef; }
    public void setInventoryTransactionRef(Long inventoryTransactionRef) { this.inventoryTransactionRef = inventoryTransactionRef; }
    public Instant getRequestedAt() { return requestedAt; }
    public Instant getCompletedAt() { return completedAt; }
    public void setCompletedAt(Instant completedAt) { this.completedAt = completedAt; }
    public String getTargetReference() { return targetReference; }
    public void setTargetReference(String targetReference) { this.targetReference = targetReference; }
    public Integer getAttempts() { return attempts; }
    public void setAttempts(Integer attempts) { this.attempts = attempts; }
    public String getLastError() { return lastError; }
    public void setLastError(String lastError) { this.lastError = lastError; }
    public Instant getNextAttemptAt() { return nextAttemptAt; }
    public void setNextAttemptAt(Instant nextAttemptAt) { this.nextAttemptAt = nextAttemptAt; }

    public interface Repository extends GovernedRepository<PickInventoryCommand> {
        List<PickInventoryCommand> findByTenantIdAndOutboundOrderRefOrderById(String tenantId, Long outboundOrderRef);

        List<PickInventoryCommand> findByTenantIdAndOutboundOrderRefAndStatus(String tenantId, Long outboundOrderRef, Status status);

        java.util.Optional<PickInventoryCommand> findByTenantIdAndConfirmationId(String tenantId, Long confirmationId);

        long countByTenantIdAndStatus(String tenantId, Status status);

        Page<PickInventoryCommand> findByTenantIdAndStatus(String tenantId, Status status, Pageable pageable);

        /** Commands still to send, oldest first, across tenants (the dispatcher's work list). */
        @Query("select e from PickInventoryCommand e where e.status = :status and (e.nextAttemptAt is null or e.nextAttemptAt <= :now) order by e.id")
        List<PickInventoryCommand> due(@Param("status") Status status, @Param("now") java.time.Instant now, Pageable pageable);
        @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
        @Query("select e from PickInventoryCommand e where e.id = :id")
        PickInventoryCommand lockById(@Param("id") Long id);
    }
}
