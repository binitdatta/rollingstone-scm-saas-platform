package com.rollingstone.scm.reference.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/** Why something happened (an adjustment, a return, a cancellation). Some reasons require a supervisor's approval where they are used. */
@Entity
@Table(name = "reason_code")
public class ReasonCode extends CodedEntity {

    @Column(name = "category_id", nullable = false)
    private Long categoryId;

    @Column(name = "approval_required", nullable = false)
    private Boolean approvalRequired;

    protected ReasonCode() {
    }

    public ReasonCode(String tenantId, String code) {
        super(tenantId, code);
    }

    public void update(Long categoryId, boolean approvalRequired) {
        this.categoryId = categoryId;
        this.approvalRequired = approvalRequired;
    }

    public Long getCategoryId() { return categoryId; }
    public boolean isApprovalRequired() { return Boolean.TRUE.equals(approvalRequired); }

    public interface Repository extends CodedRepository<ReasonCode> {
        long countByTenantIdAndCategoryIdAndLifecycleStatus(String tenantId, Long categoryId, GovernedEntity.Lifecycle status);
    }
}
