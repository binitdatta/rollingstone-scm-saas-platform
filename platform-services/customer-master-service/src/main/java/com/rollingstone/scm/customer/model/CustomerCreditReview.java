package com.rollingstone.scm.customer.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.Instant;

/** A credit decision on an account. Approving it (four eyes) sets the account's credit status and limit. */
@Entity
@Table(name = "customer_credit_review")
public class CustomerCreditReview extends GovernedEntity {

    public enum Decision { APPROVED, DECLINED, HOLD }

    @Column(name = "account_id", nullable = false)
    private Long accountId;

    @Enumerated(EnumType.STRING)
    @Column(name = "decision", nullable = false)
    private Decision decision;

    @Column(name = "reviewed_at", nullable = false)
    private Instant reviewedAt;

    @Column(name = "reviewer_subject", nullable = false)
    private String reviewerSubject;

    @Column(name = "approved_limit", precision = 20, scale = 6)
    private BigDecimal approvedLimit;

    @Column(name = "reason")
    private String reason;

    protected CustomerCreditReview() {
    }

    public CustomerCreditReview(String tenantId) {
        super(tenantId);
    }

    public Long getAccountId() { return accountId; }
    public void setAccountId(Long accountId) { this.accountId = accountId; }
    public Decision getDecision() { return decision; }
    public void setDecision(Decision decision) { this.decision = decision; }
    public Instant getReviewedAt() { return reviewedAt; }
    public void setReviewedAt(Instant reviewedAt) { this.reviewedAt = reviewedAt; }
    public String getReviewerSubject() { return reviewerSubject; }
    public void setReviewerSubject(String reviewerSubject) { this.reviewerSubject = reviewerSubject; }
    public BigDecimal getApprovedLimit() { return approvedLimit; }
    public void setApprovedLimit(BigDecimal approvedLimit) { this.approvedLimit = approvedLimit; }
    public String getReason() { return reason; }
    public void setReason(String reason) { this.reason = reason; }

    public interface Repository extends GovernedRepository<CustomerCreditReview> {
        java.util.List<CustomerCreditReview> findByTenantIdAndAccountId(String tenantId, Long accountId);
    }
}
