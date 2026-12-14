package com.rollingstone.scm.platform.provisioning;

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
import jakarta.persistence.Version;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/**
 * A durable lifecycle command for a tenant (SaaS-001 / SaaS-010): PROVISION, SUSPEND, RESUME or DECOMMISSION.
 *
 * <p>The HTTP request only records the job (202 Accepted). A background worker executes it step by step and
 * persists progress after every step, so a restart resumes where it stopped. This is the "durable stateful process,
 * not a synchronous request" pattern the spec demands for waves (§11) - learned here on a small scale.</p>
 */
@Entity
@Table(name = "tenant_provisioning_job")
public class ProvisioningJob {

    public enum Operation { PROVISION, SUSPEND, RESUME, DECOMMISSION }

    public enum Status { PENDING, RUNNING, SUCCEEDED, FAILED, CANCELLED }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "job_id")
    private Long id;

    @Column(name = "tenant_id", nullable = false, updatable = false)
    private Long tenantId;

    @Column(name = "request_id", nullable = false, updatable = false, columnDefinition = "char(36)", length = 36)
    private String requestId;

    @Enumerated(EnumType.STRING)
    @Column(name = "operation", nullable = false, updatable = false)
    private Operation operation;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false)
    private Status status;

    @Column(name = "requested_by", nullable = false, updatable = false, length = 255)
    private String requestedBy;

    @Column(name = "requested_at", nullable = false, updatable = false)
    private Instant requestedAt;

    @Column(name = "started_at")
    private Instant startedAt;

    @Column(name = "completed_at")
    private Instant completedAt;

    @Column(name = "error_summary", length = 1000)
    private String errorSummary;

    @Version
    @Column(name = "row_version", nullable = false)
    private Long rowVersion;

    protected ProvisioningJob() {
    }

    public ProvisioningJob(Long tenantId, String requestId, Operation operation, String requestedBy, Instant requestedAt) {
        this.tenantId = tenantId;
        this.requestId = requestId;
        this.operation = operation;
        this.requestedBy = requestedBy;
        this.requestedAt = requestedAt;
        this.status = Status.PENDING;
    }

    public void start(Instant now) {
        status = Status.RUNNING;
        if (startedAt == null) {
            startedAt = now;
        }
    }

    public void succeed(Instant now) {
        status = Status.SUCCEEDED;
        completedAt = now;
        errorSummary = null;
    }

    public void fail(Instant now, String error) {
        status = Status.FAILED;
        completedAt = now;
        errorSummary = error == null ? null : error.substring(0, Math.min(error.length(), 1000));
    }

    /** Crash recovery: a RUNNING job whose worker died goes back to PENDING; finished steps are skipped. */
    public void requeueStale() {
        status = Status.PENDING;
    }

    public boolean isOpen() {
        return status == Status.PENDING || status == Status.RUNNING;
    }

    public Long getId() { return id; }
    public Long getTenantId() { return tenantId; }
    public String getRequestId() { return requestId; }
    public Operation getOperation() { return operation; }
    public Status getStatus() { return status; }
    public String getRequestedBy() { return requestedBy; }
    public Instant getRequestedAt() { return requestedAt; }
    public Instant getStartedAt() { return startedAt; }
    public Instant getCompletedAt() { return completedAt; }
    public String getErrorSummary() { return errorSummary; }
    public Long getRowVersion() { return rowVersion; }

    public interface Repository extends JpaRepository<ProvisioningJob, Long> {

        Page<ProvisioningJob> findByTenantIdOrderByRequestedAtDesc(Long tenantId, Pageable pageable);

        Optional<ProvisioningJob> findByTenantIdAndId(Long tenantId, Long id);

        boolean existsByTenantIdAndStatusIn(Long tenantId, List<Status> statuses);

        List<ProvisioningJob> findTop10ByOrderByRequestedAtDesc();

        long countByStatus(Status status);

        /** Claims the oldest pending job; SKIP LOCKED lets multiple replicas run workers safely. */
        @Query(value = """
                SELECT job_id FROM tenant_provisioning_job
                 WHERE status = 'PENDING'
                 ORDER BY requested_at, job_id
                 LIMIT 1
                 FOR UPDATE SKIP LOCKED""", nativeQuery = true)
        Optional<Long> lockNextPending();

        @Query("select j from ProvisioningJob j where j.status = com.rollingstone.scm.platform.provisioning.ProvisioningJob.Status.RUNNING and j.startedAt < :before")
        List<ProvisioningJob> findStaleRunning(@Param("before") Instant before);
    }
}
