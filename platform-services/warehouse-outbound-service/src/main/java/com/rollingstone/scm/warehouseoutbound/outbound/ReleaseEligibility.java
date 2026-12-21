package com.rollingstone.scm.warehouseoutbound.outbound;

import java.time.Instant;
import java.util.List;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import com.rollingstone.scm.warehouseoutbound.model.GovernedEntity;
import com.rollingstone.scm.warehouseoutbound.model.GovernedRepository;

/**
 * Each check whether an outbound order may be released to picking: eligible or the reason it may not
 * (ON_HOLD, NOTHING_OPEN, WRONG_STATUS). policy_version names the rules that were applied.
 */
@Entity
@Table(name = "release_eligibility")
public class ReleaseEligibility extends GovernedEntity {

    @Column(name = "order_id", nullable = false, updatable = false)
    private Long orderId;

    @Column(name = "evaluated_at", nullable = false, updatable = false)
    private Instant evaluatedAt;

    @Column(name = "eligible", nullable = false, updatable = false, columnDefinition = "tinyint unsigned")
    private boolean eligible;

    @Column(name = "reason_code", updatable = false, length = 64)
    private String reasonCode;

    @Column(name = "policy_version", nullable = false, updatable = false)
    private Integer policyVersion;

    protected ReleaseEligibility() {
    }

    public ReleaseEligibility(String tenantId, Long orderId, Instant evaluatedAt, boolean eligible, String reasonCode, Integer policyVersion) {
        super(tenantId);
        this.orderId = orderId;
        this.evaluatedAt = evaluatedAt;
        this.eligible = eligible;
        this.reasonCode = reasonCode;
        this.policyVersion = policyVersion;
    }

    public Long getOrderId() { return orderId; }
    public Instant getEvaluatedAt() { return evaluatedAt; }
    public boolean isEligible() { return eligible; }
    public String getReasonCode() { return reasonCode; }
    public Integer getPolicyVersion() { return policyVersion; }

    public interface Repository extends GovernedRepository<ReleaseEligibility> {
        List<ReleaseEligibility> findByTenantIdAndOrderIdOrderById(String tenantId, Long orderId);
    }
}
