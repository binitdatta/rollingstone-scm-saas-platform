package com.rollingstone.scm.purchaseorder.order;

import java.time.Instant;
import java.util.List;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import com.rollingstone.scm.purchaseorder.model.GovernedEntity;
import com.rollingstone.scm.purchaseorder.model.GovernedRepository;

/**
 * One approval stage of one revision: stage 1 by an approver who is neither the buyer nor the submitter; stage 2,
 * when the grand total is above the order type's threshold, by a procurement manager other than the stage 1 approver.
 */
@Entity
@Table(name = "po_approval")
public class PoApproval extends GovernedEntity {

    public enum Decision { PENDING, APPROVED, REJECTED }

    @Column(name = "po_id", nullable = false, updatable = false)
    private Long poId;

    @Column(name = "revision_number", nullable = false, updatable = false)
    private Integer revisionNumber;

    @Column(name = "stage_number", nullable = false, updatable = false)
    private Integer stageNumber;

    @Column(name = "approver_subject", length = 200)
    private String approverSubject;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "decision", nullable = false, length = 64)
    private Decision decision;

    @Column(name = "decided_at")
    private Instant decidedAt;

    @Column(name = "comments", length = 1000)
    private String comments;

    protected PoApproval() {
    }

    public PoApproval(String tenantId, Long poId, Integer revisionNumber, Integer stageNumber) {
        super(tenantId);
        this.poId = poId;
        this.revisionNumber = revisionNumber;
        this.stageNumber = stageNumber;
    }

    public Long getPoId() { return poId; }
    public Integer getRevisionNumber() { return revisionNumber; }
    public Integer getStageNumber() { return stageNumber; }
    public String getApproverSubject() { return approverSubject; }
    public void setApproverSubject(String approverSubject) { this.approverSubject = approverSubject; }
    public Decision getDecision() { return decision; }
    public void setDecision(Decision decision) { this.decision = decision; }
    public Instant getDecidedAt() { return decidedAt; }
    public void setDecidedAt(Instant decidedAt) { this.decidedAt = decidedAt; }
    public String getComments() { return comments; }
    public void setComments(String comments) { this.comments = comments; }

    public interface Repository extends GovernedRepository<PoApproval> {
        List<PoApproval> findByTenantIdAndPoIdOrderByRevisionNumberAscStageNumberAsc(String tenantId, Long poId);

        List<PoApproval> findByTenantIdAndPoIdAndRevisionNumberOrderByStageNumber(String tenantId, Long poId, Integer revisionNumber);
    }
}
