package com.rollingstone.scm.inbound.asn;

import java.time.Instant;
import java.util.List;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import com.rollingstone.scm.inbound.model.GovernedEntity;
import com.rollingstone.scm.inbound.model.GovernedRepository;

/**
 * A cancelled ASN: which revision, why and when (decision ACCEPTED: an ASN is cancelled before anything is received).
 */
@Entity
@Table(name = "asn_cancellation", catalog = "scm_asn_db")
public class AsnCancellation extends GovernedEntity {

    @Column(name = "asn_id", nullable = false, updatable = false)
    private Long asnId;

    @Column(name = "revision", nullable = false, updatable = false)
    private Integer revision;

    @Column(name = "reason_code", nullable = false, updatable = false, length = 64)
    private String reasonCode;

    @Column(name = "requested_at", nullable = false, updatable = false)
    private Instant requestedAt;

    @Column(name = "decision", nullable = false, length = 64)
    private String decision;

    @Column(name = "decided_at")
    private Instant decidedAt;

    protected AsnCancellation() {
    }

    public AsnCancellation(String tenantId, Long asnId, Integer revision, String reasonCode, Instant requestedAt, String decision) {
        super(tenantId);
        this.asnId = asnId;
        this.revision = revision;
        this.reasonCode = reasonCode;
        this.requestedAt = requestedAt;
        this.decision = decision;
    }

    public Long getAsnId() { return asnId; }
    public Integer getRevision() { return revision; }
    public String getReasonCode() { return reasonCode; }
    public Instant getRequestedAt() { return requestedAt; }
    public String getDecision() { return decision; }
    public void setDecision(String decision) { this.decision = decision; }
    public Instant getDecidedAt() { return decidedAt; }
    public void setDecidedAt(Instant decidedAt) { this.decidedAt = decidedAt; }

    public interface Repository extends GovernedRepository<AsnCancellation> {
        List<AsnCancellation> findByTenantIdAndAsnIdOrderById(String tenantId, Long asnId);
    }
}
