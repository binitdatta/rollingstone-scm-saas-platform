package com.rollingstone.scm.inventory.stock;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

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
 * One posting in the stock journal: a receipt, a move, an allocation ... with its ledger lines. Never changed or
 * deleted (database triggers refuse it); a mistake is corrected by a reversal - a new transaction with the opposite
 * lines that points at the original ({@code reversalOf}).
 */
@Entity
@Table(name = "inventory_transaction")
public class InventoryTransaction extends GovernedEntity {

    /** What a transaction did; the event type published for it is derived from this. */
    public enum Type {
        RECEIVE("InventoryReceived"), MOVE("InventoryMoved"), ADJUST("InventoryAdjusted"), STATUS_CHANGE("StockStatusChanged"),
        ALLOCATE("StockAllocated"), RELEASE_ALLOCATION("AllocationReleased"), ISSUE("InventoryIssued"),
        HOLD("InventoryHeld"), RELEASE_HOLD("HoldReleased"), HU_MOVE("HandlingUnitMoved"), REVERSAL("TransactionReversed");

        private final String event;

        Type(String event) {
            this.event = event;
        }

        public String event() {
            return event;
        }

        /**
         * Types a controller may reverse: postings booked against the wrong item, place or status. Reservations and
         * holds are undone by releasing them; an issue by a return receipt (its allocation is consumed); a unit move
         * by moving the unit back (the unit's location must follow).
         */
        public boolean reversible() {
            return this == RECEIVE || this == MOVE || this == ADJUST || this == STATUS_CHANGE;
        }
    }

    @Column(name = "command_id", nullable = false, updatable = false)
    private Long commandId;

    @Column(name = "transaction_number", nullable = false, updatable = false, length = 64)
    private String transactionNumber;

    @Column(name = "transaction_type", nullable = false, updatable = false, length = 64)
    private String transactionType;

    @Column(name = "reason_code", updatable = false, length = 64)
    private String reasonCode;

    @Column(name = "occurred_at", nullable = false, updatable = false)
    private Instant occurredAt;

    @Column(name = "actor_subject", nullable = false, updatable = false, length = 200)
    private String actorSubject;

    @Column(name = "reversal_of", updatable = false)
    private Long reversalOf;

    protected InventoryTransaction() {
    }

    public InventoryTransaction(String tenantId, Long commandId, String transactionNumber, Type type, String reasonCode, Instant occurredAt,
                                String actorSubject, Long reversalOf) {
        super(tenantId);
        this.commandId = commandId;
        this.transactionNumber = transactionNumber;
        this.transactionType = type.name();
        this.reasonCode = reasonCode;
        this.occurredAt = occurredAt;
        this.actorSubject = actorSubject;
        this.reversalOf = reversalOf;
    }

    public Long getCommandId() { return commandId; }
    public String getTransactionNumber() { return transactionNumber; }
    public String getTransactionType() { return transactionType; }
    public Type type() { return Type.valueOf(transactionType); }
    public String getReasonCode() { return reasonCode; }
    public Instant getOccurredAt() { return occurredAt; }
    public String getActorSubject() { return actorSubject; }
    public Long getReversalOf() { return reversalOf; }

    public interface Repository extends GovernedRepository<InventoryTransaction> {
        Optional<InventoryTransaction> findByTenantIdAndTransactionNumber(String tenantId, String transactionNumber);

        Optional<InventoryTransaction> findFirstByTenantIdAndReversalOf(String tenantId, Long reversalOf);

        List<InventoryTransaction> findByTenantIdAndCommandId(String tenantId, Long commandId);

        @Query("""
                select t from InventoryTransaction t where t.tenantId = :tenantId
                  and (:type is null or t.transactionType = :type)
                  and (:from is null or t.occurredAt >= :from)
                  and (:to is null or t.occurredAt < :to)
                  and (:q is null or lower(t.transactionNumber) like :q or lower(t.reasonCode) like :q or lower(t.actorSubject) like :q)
                order by t.occurredAt desc, t.id desc""")
        Page<InventoryTransaction> search(@Param("tenantId") String tenantId, @Param("type") String type, @Param("from") Instant from,
                                          @Param("to") Instant to, @Param("q") String q, Pageable pageable);
    }
}
