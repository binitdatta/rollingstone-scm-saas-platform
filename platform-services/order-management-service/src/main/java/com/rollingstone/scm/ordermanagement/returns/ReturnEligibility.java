package com.rollingstone.scm.ordermanagement.returns;

import java.time.Instant;
import java.util.Collection;
import java.util.List;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import com.rollingstone.scm.ordermanagement.model.GovernedEntity;
import com.rollingstone.scm.ordermanagement.model.GovernedRepository;

/**
 * What the policy said about a line when the return was requested. Append-only.
 */
@Entity
@Table(name = "return_eligibility", catalog = "scm_returns_db")
public class ReturnEligibility extends GovernedEntity {

    @Column(name = "line_id", nullable = false, updatable = false)
    private Long lineId;

    @Column(name = "evaluation_uuid", nullable = false, updatable = false, columnDefinition = "binary(16)", length = 16)
    private byte[] evaluationUuid;

    @Column(name = "result", nullable = false, updatable = false, length = 64)
    private String result;

    @Column(name = "reason_code", nullable = false, updatable = false, length = 64)
    private String reasonCode;

    @Column(name = "detail", updatable = false, length = 1000)
    private String detail;

    @Column(name = "evaluated_at", nullable = false, updatable = false)
    private Instant evaluatedAt;

    protected ReturnEligibility() {
    }

    public ReturnEligibility(String tenantId, Long lineId, byte[] evaluationUuid, String result, String reasonCode, String detail, Instant evaluatedAt) {
        super(tenantId);
        this.lineId = lineId;
        this.evaluationUuid = evaluationUuid;
        this.result = result;
        this.reasonCode = reasonCode;
        this.detail = detail;
        this.evaluatedAt = evaluatedAt;
    }

    public Long getLineId() { return lineId; }
    public byte[] getEvaluationUuid() { return evaluationUuid; }
    public String getResult() { return result; }
    public String getReasonCode() { return reasonCode; }
    public String getDetail() { return detail; }
    public Instant getEvaluatedAt() { return evaluatedAt; }

    public interface Repository extends GovernedRepository<ReturnEligibility> {
        List<ReturnEligibility> findByTenantIdAndLineIdInOrderById(String tenantId, Collection<Long> lineIds);
    }
}
