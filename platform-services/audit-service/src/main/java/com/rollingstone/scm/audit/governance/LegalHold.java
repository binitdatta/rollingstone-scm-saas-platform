package com.rollingstone.scm.audit.governance;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import org.springframework.data.jpa.repository.JpaRepository;

/**
 * Litigation / investigation hold: events of the tenant (or of every tenant when tenant_id is NULL) that occurred in
 * [from_time, to_time] must not be purged by retention until the hold is released.
 */
@Entity
@Table(name = "audit_legal_hold")
public class LegalHold {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "hold_id")
    private Long holdId;

    @Column(name = "hold_code", nullable = false, length = 64)
    private String holdCode;

    @Column(name = "tenant_id", columnDefinition = "char(36)", length = 36)
    private String tenantId;

    @Column(name = "from_time", nullable = false)
    private Instant fromTime;

    @Column(name = "to_time")
    private Instant toTime;

    @Column(name = "reason", nullable = false, length = 1000)
    private String reason;

    @Column(name = "created_by", nullable = false, length = 255)
    private String createdBy;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "released_by", length = 255)
    private String releasedBy;

    @Column(name = "released_at")
    private Instant releasedAt;

    protected LegalHold() {
    }

    public LegalHold(String holdCode, String tenantId, Instant fromTime, Instant toTime, String reason, String createdBy,
                     Instant createdAt) {
        this.holdCode = holdCode;
        this.tenantId = tenantId;
        this.fromTime = fromTime;
        this.toTime = toTime;
        this.reason = reason;
        this.createdBy = createdBy;
        this.createdAt = createdAt;
    }

    public void release(String releasedBy, Instant now) {
        this.releasedBy = releasedBy;
        this.releasedAt = now;
    }

    public boolean isActive() {
        return releasedAt == null;
    }

    public Long getHoldId() { return holdId; }
    public String getHoldCode() { return holdCode; }
    public String getTenantId() { return tenantId; }
    public Instant getFromTime() { return fromTime; }
    public Instant getToTime() { return toTime; }
    public String getReason() { return reason; }
    public String getCreatedBy() { return createdBy; }
    public Instant getCreatedAt() { return createdAt; }
    public String getReleasedBy() { return releasedBy; }
    public Instant getReleasedAt() { return releasedAt; }

    public interface Repository extends JpaRepository<LegalHold, Long> {
        Optional<LegalHold> findByHoldCode(String holdCode);

        boolean existsByHoldCode(String holdCode);

        List<LegalHold> findAllByOrderByCreatedAtDesc();
    }
}
