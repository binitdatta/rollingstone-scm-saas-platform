package com.rollingstone.scm.inventory.stock;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import com.rollingstone.scm.inventory.model.GovernedEntity;
import com.rollingstone.scm.inventory.model.GovernedRepository;

/** A scan at the destination that moved part or all of a movement's quantity: one MOVE transaction each. */
@Entity
@Table(name = "movement_confirmation")
public class MovementConfirmation extends GovernedEntity {

    @Column(name = "movement_id", nullable = false, updatable = false)
    private Long movementId;

    @Column(name = "transaction_id", nullable = false, updatable = false)
    private Long transactionId;

    @Column(name = "quantity", nullable = false, updatable = false, precision = 20, scale = 6)
    private BigDecimal quantity;

    @Column(name = "confirmed_at", nullable = false, updatable = false)
    private Instant confirmedAt;

    protected MovementConfirmation() {
    }

    public MovementConfirmation(String tenantId, Long movementId, Long transactionId, BigDecimal quantity, Instant confirmedAt) {
        super(tenantId);
        this.movementId = movementId;
        this.transactionId = transactionId;
        this.quantity = quantity;
        this.confirmedAt = confirmedAt;
    }

    public Long getMovementId() { return movementId; }
    public Long getTransactionId() { return transactionId; }
    public BigDecimal getQuantity() { return quantity; }
    public Instant getConfirmedAt() { return confirmedAt; }

    public interface Repository extends GovernedRepository<MovementConfirmation> {
        List<MovementConfirmation> findByTenantIdAndMovementIdOrderById(String tenantId, Long movementId);
    }
}
