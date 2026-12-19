package com.rollingstone.scm.inbound.asn;

import java.time.Instant;
import java.util.List;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import com.rollingstone.scm.inbound.model.GovernedEntity;
import com.rollingstone.scm.inbound.model.GovernedRepository;

/**
 * Every status change of an ASN (append-only).
 */
@Entity
@Table(name = "asn_status_history", catalog = "scm_asn_db")
public class AsnStatusHistory extends GovernedEntity {

    @Column(name = "asn_id", nullable = false, updatable = false)
    private Long asnId;

    @Column(name = "from_status", updatable = false, length = 64)
    private String fromStatus;

    @Column(name = "to_status", nullable = false, updatable = false, length = 64)
    private String toStatus;

    @Column(name = "reason_code", updatable = false, length = 64)
    private String reasonCode;

    @Column(name = "changed_at", nullable = false, updatable = false)
    private Instant changedAt;

    protected AsnStatusHistory() {
    }

    public AsnStatusHistory(String tenantId, Long asnId, String fromStatus, String toStatus, String reasonCode, Instant changedAt) {
        super(tenantId);
        this.asnId = asnId;
        this.fromStatus = fromStatus;
        this.toStatus = toStatus;
        this.reasonCode = reasonCode;
        this.changedAt = changedAt;
    }

    public Long getAsnId() { return asnId; }
    public String getFromStatus() { return fromStatus; }
    public String getToStatus() { return toStatus; }
    public String getReasonCode() { return reasonCode; }
    public Instant getChangedAt() { return changedAt; }

    public interface Repository extends GovernedRepository<AsnStatusHistory> {
        List<AsnStatusHistory> findByTenantIdAndAsnIdOrderById(String tenantId, Long asnId);
    }
}
