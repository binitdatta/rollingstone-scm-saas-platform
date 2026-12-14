package com.rollingstone.scm.supplier.model;

import java.time.Instant;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

/** A request to qualify a supplier and its decision: approved by a second person, or rejected with a rationale. */
@Entity
@Table(name = "supplier_qualification")
public class SupplierQualification extends GovernedEntity {

    public enum Decision { PENDING, APPROVED, REJECTED }

    @Column(name = "supplier_id", nullable = false)
    private Long supplierId;

    @Column(name = "submitted_at", nullable = false)
    private Instant submittedAt;

    @Enumerated(EnumType.STRING)
    @Column(name = "decision", nullable = false)
    private Decision decision;

    @Column(name = "reviewed_by")
    private String reviewedBy;

    @Column(name = "reviewed_at")
    private Instant reviewedAt;

    @Column(name = "rationale", columnDefinition = "text")
    private String rationale;

    protected SupplierQualification() {
    }

    public SupplierQualification(String tenantId) {
        super(tenantId);
    }

    public void update(Long supplierId, Instant submittedAt) {
        this.supplierId = supplierId;
        this.submittedAt = submittedAt;
    }

    public void decide(Decision decision, String reviewedBy, Instant reviewedAt, String rationale) {
        this.decision = decision;
        this.reviewedBy = reviewedBy;
        this.reviewedAt = reviewedAt;
        this.rationale = rationale;
    }

    public Long getSupplierId() { return supplierId; }
    public Instant getSubmittedAt() { return submittedAt; }
    public Decision getDecision() { return decision; }
    public String getReviewedBy() { return reviewedBy; }
    public Instant getReviewedAt() { return reviewedAt; }
    public String getRationale() { return rationale; }

    public interface Repository extends GovernedRepository<SupplierQualification> {
        java.util.List<SupplierQualification> findByTenantIdAndSupplierId(String tenantId, Long supplierId);
        long countByTenantIdAndSupplierIdAndLifecycleStatus(String tenantId, Long supplierId, GovernedEntity.Lifecycle status);
        long countByTenantIdAndSupplierIdAndLifecycleStatusIn(String tenantId, Long supplierId, java.util.Collection<GovernedEntity.Lifecycle> statuses);
    }
}
