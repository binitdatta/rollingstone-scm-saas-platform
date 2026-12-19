package com.rollingstone.scm.inbound.receiving;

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
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.rollingstone.scm.inbound.model.GovernedEntity;
import com.rollingstone.scm.inbound.model.GovernedRepository;

/**
 * One scan at the destination: a quantity of a putaway task moved to a location. Sent to inventory as a confirmed
 * movement with command_id as its idempotency key; retried like receipt commands.
 */
@Entity
@Table(name = "putaway_confirmation")
public class PutawayConfirmation extends GovernedEntity {

    public enum Status { PENDING, CONFIRMED, FAILED }

    @Column(name = "work_id", nullable = false, updatable = false)
    private Long workId;

    @Column(name = "command_id", nullable = false, updatable = false, columnDefinition = "binary(16)", length = 16)
    private byte[] commandId;

    @Column(name = "inventory_transaction_ref")
    private Long inventoryTransactionRef;

    @Column(name = "confirmed_qty", nullable = false, updatable = false, precision = 20, scale = 6)
    private BigDecimal confirmedQty;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "status", nullable = false, length = 64)
    private Status status;

    @Column(name = "confirmed_at")
    private Instant confirmedAt;

    @Column(name = "destination_location_ref", nullable = false, updatable = false, length = 64)
    private String destinationLocationRef;

    @Column(name = "attempts", nullable = false)
    private Integer attempts;

    @Column(name = "last_error", length = 1000)
    private String lastError;

    @Column(name = "next_attempt_at")
    private Instant nextAttemptAt;

    protected PutawayConfirmation() {
    }

    public PutawayConfirmation(String tenantId, Long workId, byte[] commandId, BigDecimal confirmedQty, String destinationLocationRef) {
        super(tenantId);
        this.workId = workId;
        this.commandId = commandId;
        this.confirmedQty = confirmedQty;
        this.destinationLocationRef = destinationLocationRef;
    }

    public Long getWorkId() { return workId; }
    public byte[] getCommandId() { return commandId; }
    public Long getInventoryTransactionRef() { return inventoryTransactionRef; }
    public void setInventoryTransactionRef(Long inventoryTransactionRef) { this.inventoryTransactionRef = inventoryTransactionRef; }
    public BigDecimal getConfirmedQty() { return confirmedQty; }
    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }
    public Instant getConfirmedAt() { return confirmedAt; }
    public void setConfirmedAt(Instant confirmedAt) { this.confirmedAt = confirmedAt; }
    public String getDestinationLocationRef() { return destinationLocationRef; }
    public Integer getAttempts() { return attempts; }
    public void setAttempts(Integer attempts) { this.attempts = attempts; }
    public String getLastError() { return lastError; }
    public void setLastError(String lastError) { this.lastError = lastError; }
    public Instant getNextAttemptAt() { return nextAttemptAt; }
    public void setNextAttemptAt(Instant nextAttemptAt) { this.nextAttemptAt = nextAttemptAt; }

    public interface Repository extends GovernedRepository<PutawayConfirmation> {
        List<PutawayConfirmation> findByTenantIdAndWorkIdOrderById(String tenantId, Long workId);

        long countByTenantIdAndStatus(String tenantId, Status status);

        /** Commands still to send, oldest first, across tenants (the dispatcher's work list). */
        @Query("select e from PutawayConfirmation e where e.status = :status and (e.nextAttemptAt is null or e.nextAttemptAt <= :now) order by e.id")
        List<PutawayConfirmation> due(@Param("status") Status status, @Param("now") java.time.Instant now, Pageable pageable);
        @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
        @Query("select e from PutawayConfirmation e where e.id = :id")
        PutawayConfirmation lockById(@Param("id") Long id);
    }
}
