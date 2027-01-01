package com.rollingstone.scm.ordermanagement.returns;

import java.time.Instant;
import java.util.List;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import com.rollingstone.scm.ordermanagement.model.GovernedEntity;
import com.rollingstone.scm.ordermanagement.model.GovernedRepository;

/**
 * Who authorized or rejected the return: a person, or the policy itself. Append-only.
 */
@Entity
@Table(name = "return_approval", catalog = "scm_returns_db")
public class ReturnApproval extends GovernedEntity {

    @Column(name = "authorization_id", nullable = false, updatable = false)
    private Long authorizationId;

    @Column(name = "stage", nullable = false, updatable = false, columnDefinition = "int unsigned")
    private Integer stage;

    @Column(name = "decision", nullable = false, updatable = false, length = 64)
    private String decision;

    @Column(name = "approver", nullable = false, updatable = false, length = 255)
    private String approver;

    @Column(name = "decided_at", nullable = false, updatable = false)
    private Instant decidedAt;

    @Column(name = "comment", updatable = false, length = 1000)
    private String comment;

    protected ReturnApproval() {
    }

    public ReturnApproval(String tenantId, Long authorizationId, Integer stage, String decision, String approver, Instant decidedAt, String comment) {
        super(tenantId);
        this.authorizationId = authorizationId;
        this.stage = stage;
        this.decision = decision;
        this.approver = approver;
        this.decidedAt = decidedAt;
        this.comment = comment;
    }

    public Long getAuthorizationId() { return authorizationId; }
    public Integer getStage() { return stage; }
    public String getDecision() { return decision; }
    public String getApprover() { return approver; }
    public Instant getDecidedAt() { return decidedAt; }
    public String getComment() { return comment; }

    public interface Repository extends GovernedRepository<ReturnApproval> {
        List<ReturnApproval> findByTenantIdAndAuthorizationIdOrderById(String tenantId, Long authorizationId);
    }
}
