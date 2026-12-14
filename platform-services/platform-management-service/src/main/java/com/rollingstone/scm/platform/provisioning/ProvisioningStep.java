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

import org.springframework.data.jpa.repository.JpaRepository;

/** One idempotent step of a provisioning job, with its own status and attempt counter. */
@Entity
@Table(name = "tenant_provisioning_step")
public class ProvisioningStep {

    public enum Status { PENDING, RUNNING, SUCCEEDED, FAILED, SKIPPED }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "step_id")
    private Long id;

    @Column(name = "job_id", nullable = false, updatable = false)
    private Long jobId;

    @Column(name = "step_code", nullable = false, updatable = false, length = 64)
    private String stepCode;

    @Column(name = "sequence_no", nullable = false, updatable = false)
    private Integer sequenceNo;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false)
    private Status status;

    @Column(name = "attempt_count", nullable = false)
    private Integer attemptCount;

    @Column(name = "started_at")
    private Instant startedAt;

    @Column(name = "completed_at")
    private Instant completedAt;

    @Column(name = "error_summary", length = 1000)
    private String errorSummary;

    protected ProvisioningStep() {
    }

    public ProvisioningStep(Long jobId, String stepCode, int sequenceNo) {
        this.jobId = jobId;
        this.stepCode = stepCode;
        this.sequenceNo = sequenceNo;
        this.status = Status.PENDING;
        this.attemptCount = 0;
    }

    public void begin(Instant now) {
        status = Status.RUNNING;
        attemptCount = attemptCount + 1;
        startedAt = now;
        errorSummary = null;
    }

    public void succeed(Instant now) {
        status = Status.SUCCEEDED;
        completedAt = now;
    }

    public void fail(Instant now, String error) {
        status = Status.FAILED;
        completedAt = now;
        errorSummary = error == null ? null : error.substring(0, Math.min(error.length(), 1000));
    }

    public void skip(Instant now) {
        status = Status.SKIPPED;
        completedAt = now;
    }

    public Long getId() { return id; }
    public Long getJobId() { return jobId; }
    public String getStepCode() { return stepCode; }
    public Integer getSequenceNo() { return sequenceNo; }
    public Status getStatus() { return status; }
    public Integer getAttemptCount() { return attemptCount; }
    public Instant getStartedAt() { return startedAt; }
    public Instant getCompletedAt() { return completedAt; }
    public String getErrorSummary() { return errorSummary; }

    public interface Repository extends JpaRepository<ProvisioningStep, Long> {
        List<ProvisioningStep> findByJobIdOrderBySequenceNo(Long jobId);

        Optional<ProvisioningStep> findByJobIdAndStepCode(Long jobId, String stepCode);
    }
}
