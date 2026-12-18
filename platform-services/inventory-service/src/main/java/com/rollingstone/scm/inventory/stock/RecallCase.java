package com.rollingstone.scm.inventory.stock;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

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

import com.rollingstone.scm.inventory.model.GovernedEntity;
import com.rollingstone.scm.inventory.model.GovernedRepository;

/**
 * A product recall of an owner's item (or one lot of it). Opening it puts a RECALL hold on every unit that is free to
 * hold, wherever it is ({@link RecallBalance}); allocated units are listed so someone cancels those orders.
 * OPEN -> LIFTED (false alarm: holds released) or CLOSED (the stock was dealt with, e.g. scrapped by adjustment).
 */
@Entity
@Table(name = "recall_case")
public class RecallCase extends GovernedEntity {

    public enum Status { OPEN, LIFTED, CLOSED }

    @Column(name = "recall_number", nullable = false, updatable = false, length = 64)
    private String recallNumber;

    @Column(name = "owner_id", nullable = false, updatable = false)
    private Long ownerId;

    @Column(name = "item_ref", nullable = false, updatable = false, length = 64)
    private String itemRef;

    @Column(name = "lot_id", updatable = false)
    private Long lotId;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "status", nullable = false, length = 64)
    private Status status;

    @Column(name = "initiated_at", nullable = false, updatable = false)
    private Instant initiatedAt;

    protected RecallCase() {
    }

    public RecallCase(String tenantId, String recallNumber, Long ownerId, String itemRef, Long lotId, Instant initiatedAt) {
        super(tenantId);
        this.recallNumber = recallNumber;
        this.ownerId = ownerId;
        this.itemRef = itemRef;
        this.lotId = lotId;
        this.initiatedAt = initiatedAt;
        this.status = Status.OPEN;
    }

    public String getRecallNumber() { return recallNumber; }
    public Long getOwnerId() { return ownerId; }
    public String getItemRef() { return itemRef; }
    public Long getLotId() { return lotId; }
    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }
    public Instant getInitiatedAt() { return initiatedAt; }

    public interface Repository extends GovernedRepository<RecallCase> {
        Optional<RecallCase> findByTenantIdAndRecallNumber(String tenantId, String recallNumber);

        @Query("""
                select r from RecallCase r where r.tenantId = :tenantId and (:status is null or r.status = :status)
                  and (:q is null or lower(r.recallNumber) like :q or lower(r.itemRef) like :q)
                order by r.id desc""")
        Page<RecallCase> search(@Param("tenantId") String tenantId, @Param("status") Status status, @Param("q") String q, Pageable pageable);

        long countByTenantIdAndStatus(String tenantId, Status status);

        List<RecallCase> findByTenantIdAndOwnerIdAndItemRefAndStatus(String tenantId, Long ownerId, String itemRef, Status status);
    }
}
