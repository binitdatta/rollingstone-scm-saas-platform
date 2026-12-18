package com.rollingstone.scm.inventory.stock;

import java.time.Instant;
import java.util.List;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import com.rollingstone.scm.inventory.model.GovernedEntity;
import com.rollingstone.scm.inventory.model.GovernedRepository;

/** The decision on an adjustment: who (never the requester), APPROVED or REJECTED, when. */
@Entity
@Table(name = "adjustment_approval")
public class AdjustmentApproval extends GovernedEntity {

    @Column(name = "adjustment_id", nullable = false, updatable = false)
    private Long adjustmentId;

    @Column(name = "approver_subject", nullable = false, updatable = false, length = 200)
    private String approverSubject;

    @Column(name = "decision", nullable = false, updatable = false, length = 64)
    private String decision;

    @Column(name = "decided_at", nullable = false, updatable = false)
    private Instant decidedAt;

    protected AdjustmentApproval() {
    }

    public AdjustmentApproval(String tenantId, Long adjustmentId, String approverSubject, String decision, Instant decidedAt) {
        super(tenantId);
        this.adjustmentId = adjustmentId;
        this.approverSubject = approverSubject;
        this.decision = decision;
        this.decidedAt = decidedAt;
    }

    public Long getAdjustmentId() { return adjustmentId; }
    public String getApproverSubject() { return approverSubject; }
    public String getDecision() { return decision; }
    public Instant getDecidedAt() { return decidedAt; }

    public interface Repository extends GovernedRepository<AdjustmentApproval> {
        List<AdjustmentApproval> findByTenantIdAndAdjustmentIdOrderById(String tenantId, Long adjustmentId);
    }
}
