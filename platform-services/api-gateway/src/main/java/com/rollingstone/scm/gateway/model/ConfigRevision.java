package com.rollingstone.scm.gateway.model;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

/**
 * An immutable snapshot of a tenant's whole gateway configuration. Life cycle: DRAFT -> APPROVED (by a second person)
 * -> PUBLISHED (live), or DRAFT -> REJECTED. Re-publishing an older revision is the rollback.
 */
@Entity
@Table(name = "gateway_config_revision")
public class ConfigRevision {

    public enum Status { DRAFT, APPROVED, PUBLISHED, REJECTED }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "revision_id")
    private Long revisionId;

    @Column(name = "tenant_id", nullable = false, columnDefinition = "char(36)", length = 36)
    private String tenantId;

    @Column(name = "revision_no", nullable = false)
    private Long revisionNo;

    @Column(name = "config_snapshot", nullable = false, columnDefinition = "json")
    private String configSnapshot;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false)
    private Status status;

    @Column(name = "created_by", nullable = false, length = 255)
    private String createdBy;

    @Column(name = "approved_by", length = 255)
    private String approvedBy;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "published_at")
    private Instant publishedAt;

    protected ConfigRevision() {
    }

    public ConfigRevision(String tenantId, long revisionNo, String configSnapshot, String createdBy, Instant createdAt) {
        this.tenantId = tenantId;
        this.revisionNo = revisionNo;
        this.configSnapshot = configSnapshot;
        this.status = Status.DRAFT;
        this.createdBy = createdBy;
        this.createdAt = createdAt;
    }

    public void approve(String approver) {
        this.status = Status.APPROVED;
        this.approvedBy = approver;
    }

    public void reject(String approver) {
        this.status = Status.REJECTED;
        this.approvedBy = approver;
    }

    public void published(Instant now) {
        this.status = Status.PUBLISHED;
        this.publishedAt = now;
    }

    public Long getRevisionId() { return revisionId; }
    public String getTenantId() { return tenantId; }
    public long getRevisionNo() { return revisionNo; }
    public String getConfigSnapshot() { return configSnapshot; }
    public Status getStatus() { return status; }
    public String getCreatedBy() { return createdBy; }
    public String getApprovedBy() { return approvedBy; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getPublishedAt() { return publishedAt; }

    public interface Repository extends JpaRepository<ConfigRevision, Long> {
        List<ConfigRevision> findByTenantIdOrderByRevisionNoDesc(String tenantId);

        Optional<ConfigRevision> findByTenantIdAndRevisionNo(String tenantId, long revisionNo);

        @Query("select coalesce(max(r.revisionNo), 0) from ConfigRevision r where r.tenantId = :tenantId")
        long maxRevisionNo(String tenantId);
    }
}
