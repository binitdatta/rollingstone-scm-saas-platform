package com.rollingstone.scm.audit.export;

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

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

/** An evidence export request and its result file. */
@Entity
@Table(name = "audit_export_job")
public class ExportJob {

    public enum Status { PENDING, RUNNING, COMPLETED, FAILED, EXPIRED }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "export_id")
    private Long exportId;

    @Column(name = "public_id", nullable = false, columnDefinition = "char(36)", length = 36)
    private String publicId;

    @Column(name = "tenant_id", columnDefinition = "char(36)", length = 36)
    private String tenantId;

    @Column(name = "requested_by", nullable = false, length = 255)
    private String requestedBy;

    @Column(name = "query_filter", nullable = false, columnDefinition = "json")
    private String queryFilter;

    @Column(name = "purpose", nullable = false, length = 500)
    private String purpose;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false)
    private Status status;

    @Column(name = "requested_at", nullable = false)
    private Instant requestedAt;

    @Column(name = "completed_at")
    private Instant completedAt;

    @Column(name = "expires_at")
    private Instant expiresAt;

    @Column(name = "storage_object_uri", length = 1024)
    private String storageObjectUri;

    @Column(name = "result_count")
    private Long resultCount;

    protected ExportJob() {
    }

    public ExportJob(String publicId, String tenantId, String requestedBy, String queryFilter, String purpose, Instant now) {
        this.publicId = publicId;
        this.tenantId = tenantId;
        this.requestedBy = requestedBy;
        this.queryFilter = queryFilter;
        this.purpose = purpose;
        this.status = Status.PENDING;
        this.requestedAt = now;
    }

    public void running() {
        this.status = Status.RUNNING;
    }

    public void completed(String uri, long count, Instant now, Instant expiresAt) {
        this.status = Status.COMPLETED;
        this.storageObjectUri = uri;
        this.resultCount = count;
        this.completedAt = now;
        this.expiresAt = expiresAt;
    }

    public void failed(Instant now) {
        this.status = Status.FAILED;
        this.completedAt = now;
    }

    public void expired() {
        this.status = Status.EXPIRED;
    }

    public void requeue() {
        this.status = Status.PENDING;
    }

    public Long getExportId() { return exportId; }
    public String getPublicId() { return publicId; }
    public String getTenantId() { return tenantId; }
    public String getRequestedBy() { return requestedBy; }
    public String getQueryFilter() { return queryFilter; }
    public String getPurpose() { return purpose; }
    public Status getStatus() { return status; }
    public Instant getRequestedAt() { return requestedAt; }
    public Instant getCompletedAt() { return completedAt; }
    public Instant getExpiresAt() { return expiresAt; }
    public String getStorageObjectUri() { return storageObjectUri; }
    public Long getResultCount() { return resultCount; }

    public interface Repository extends JpaRepository<ExportJob, Long> {
        Optional<ExportJob> findByPublicId(String publicId);

        List<ExportJob> findAllByOrderByRequestedAtDesc(Pageable pageable);

        List<ExportJob> findByTenantIdOrderByRequestedAtDesc(String tenantId, Pageable pageable);

        List<ExportJob> findByStatusAndExpiresAtBefore(Status status, Instant now);

        List<ExportJob> findByStatusAndRequestedAtBefore(Status status, Instant before);

        /** Claims the oldest pending job; SKIP LOCKED lets several replicas work without ever taking the same job. */
        @Query(value = "SELECT export_id FROM audit_export_job WHERE status = 'PENDING' ORDER BY requested_at, export_id "
                + "LIMIT 1 FOR UPDATE SKIP LOCKED", nativeQuery = true)
        Optional<Long> lockNextPending();
    }
}
