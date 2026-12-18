package com.rollingstone.scm.purchaseorder.order;

import java.time.Instant;
import java.util.List;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import com.rollingstone.scm.purchaseorder.model.GovernedEntity;
import com.rollingstone.scm.purchaseorder.model.GovernedRepository;

/**
 * One status change of an order: from, to, when, who and why. Append-only (V3 triggers).
 */
@Entity
@Table(name = "po_status_history")
public class PoStatusHistory extends GovernedEntity {

    @Column(name = "po_id", nullable = false, updatable = false)
    private Long poId;

    @Column(name = "previous_status", updatable = false, length = 64)
    private String previousStatus;

    @Column(name = "new_status", nullable = false, updatable = false, length = 64)
    private String newStatus;

    @Column(name = "changed_at", nullable = false, updatable = false)
    private Instant changedAt;

    @Column(name = "actor_subject", nullable = false, updatable = false, length = 200)
    private String actorSubject;

    @Column(name = "reason_code", updatable = false, length = 64)
    private String reasonCode;

    protected PoStatusHistory() {
    }

    public PoStatusHistory(String tenantId, Long poId, String previousStatus, String newStatus, Instant changedAt, String actorSubject, String reasonCode) {
        super(tenantId);
        this.poId = poId;
        this.previousStatus = previousStatus;
        this.newStatus = newStatus;
        this.changedAt = changedAt;
        this.actorSubject = actorSubject;
        this.reasonCode = reasonCode;
    }

    public Long getPoId() { return poId; }
    public String getPreviousStatus() { return previousStatus; }
    public String getNewStatus() { return newStatus; }
    public Instant getChangedAt() { return changedAt; }
    public String getActorSubject() { return actorSubject; }
    public String getReasonCode() { return reasonCode; }

    public interface Repository extends GovernedRepository<PoStatusHistory> {
        List<PoStatusHistory> findByTenantIdAndPoIdOrderById(String tenantId, Long poId);
    }
}
