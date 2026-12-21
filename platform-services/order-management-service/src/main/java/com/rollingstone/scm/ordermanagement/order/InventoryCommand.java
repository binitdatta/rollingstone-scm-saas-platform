package com.rollingstone.scm.ordermanagement.order;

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

import com.rollingstone.scm.ordermanagement.model.GovernedEntity;
import com.rollingstone.scm.ordermanagement.model.GovernedRepository;

/**
 * The command log to inventory-service, written in the same transaction as the order change: ALLOCATE (reserve),
 * RELEASE (give back) and ISSUE (shipped) for one reservation, quantities in the base unit (null = all still reserved).
 * command_id is sent as the Idempotency-Key, so resending is safe. PENDING rows are sent by InventoryDispatcher until
 * CONFIRMED; a refusal (4xx) or too many attempts makes them FAILED until an order manager resends them.
 */
@Entity
@Table(name = "inventory_command")
public class InventoryCommand extends GovernedEntity {

    public enum Type { ALLOCATE, RELEASE, ISSUE }

    public enum Status { PENDING, CONFIRMED, FAILED }

    @Column(name = "order_id", nullable = false, updatable = false)
    private Long orderId;

    @Column(name = "reservation_id", nullable = false, updatable = false)
    private Long reservationId;

    @Column(name = "fulfillment_line_id", updatable = false)
    private Long fulfillmentLineId;

    @Column(name = "command_id", nullable = false, updatable = false, columnDefinition = "binary(16)", length = 16)
    private byte[] commandId;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "command_type", nullable = false, updatable = false, length = 64)
    private Type commandType;

    @Column(name = "quantity", updatable = false, precision = 20, scale = 6)
    private BigDecimal quantity;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "status", nullable = false, length = 64)
    private Status status;

    @Column(name = "on_behalf_of", updatable = false, length = 255)
    private String onBehalfOf;

    @Column(name = "result_qty", precision = 20, scale = 6)
    private BigDecimal resultQty;

    @Column(name = "target_reference", length = 64)
    private String targetReference;

    @Column(name = "submitted_at", nullable = false, updatable = false)
    private Instant submittedAt;

    @Column(name = "confirmed_at")
    private Instant confirmedAt;

    @Column(name = "attempts", nullable = false)
    private Integer attempts;

    @Column(name = "last_error", length = 1000)
    private String lastError;

    @Column(name = "next_attempt_at")
    private Instant nextAttemptAt;

    protected InventoryCommand() {
    }

    public InventoryCommand(String tenantId, Long orderId, Long reservationId, Long fulfillmentLineId, byte[] commandId, Type commandType, BigDecimal quantity, String onBehalfOf, Instant submittedAt) {
        super(tenantId);
        this.orderId = orderId;
        this.reservationId = reservationId;
        this.fulfillmentLineId = fulfillmentLineId;
        this.commandId = commandId;
        this.commandType = commandType;
        this.quantity = quantity;
        this.onBehalfOf = onBehalfOf;
        this.submittedAt = submittedAt;
    }

    public Long getOrderId() { return orderId; }
    public Long getReservationId() { return reservationId; }
    public Long getFulfillmentLineId() { return fulfillmentLineId; }
    public byte[] getCommandId() { return commandId; }
    public Type getCommandType() { return commandType; }
    public BigDecimal getQuantity() { return quantity; }
    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }
    public String getOnBehalfOf() { return onBehalfOf; }
    public BigDecimal getResultQty() { return resultQty; }
    public void setResultQty(BigDecimal resultQty) { this.resultQty = resultQty; }
    public String getTargetReference() { return targetReference; }
    public void setTargetReference(String targetReference) { this.targetReference = targetReference; }
    public Instant getSubmittedAt() { return submittedAt; }
    public Instant getConfirmedAt() { return confirmedAt; }
    public void setConfirmedAt(Instant confirmedAt) { this.confirmedAt = confirmedAt; }
    public Integer getAttempts() { return attempts; }
    public void setAttempts(Integer attempts) { this.attempts = attempts; }
    public String getLastError() { return lastError; }
    public void setLastError(String lastError) { this.lastError = lastError; }
    public Instant getNextAttemptAt() { return nextAttemptAt; }
    public void setNextAttemptAt(Instant nextAttemptAt) { this.nextAttemptAt = nextAttemptAt; }

    public interface Repository extends GovernedRepository<InventoryCommand> {
        List<InventoryCommand> findByTenantIdAndOrderIdOrderById(String tenantId, Long orderId);

        List<InventoryCommand> findByTenantIdAndOrderIdAndStatus(String tenantId, Long orderId, Status status);

        long countByTenantIdAndStatus(String tenantId, Status status);

        Page<InventoryCommand> findByTenantIdAndStatus(String tenantId, Status status, Pageable pageable);

        /** Commands still to send, oldest first, across tenants (the dispatcher's work list). */
        @Query("select e from InventoryCommand e where e.status = :status and (e.nextAttemptAt is null or e.nextAttemptAt <= :now) order by e.id")
        List<InventoryCommand> due(@Param("status") Status status, @Param("now") java.time.Instant now, Pageable pageable);
        @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
        @Query("select e from InventoryCommand e where e.id = :id")
        InventoryCommand lockById(@Param("id") Long id);
    }
}
