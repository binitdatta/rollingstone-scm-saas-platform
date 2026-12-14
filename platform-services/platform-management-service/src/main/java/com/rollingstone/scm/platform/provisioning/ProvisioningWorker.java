package com.rollingstone.scm.platform.provisioning;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import com.rollingstone.scm.platform.common.error.ApiException;
import com.rollingstone.scm.platform.common.security.Actor;
import com.rollingstone.scm.platform.config.ScmPlatformProperties;
import com.rollingstone.scm.platform.outbox.OutboxWriter;
import com.rollingstone.scm.platform.tenant.Tenant;
import com.rollingstone.scm.platform.tenant.TenantRepository;
import com.rollingstone.scm.platform.tenant.TenantService;

/**
 * Executes provisioning jobs durably.
 *
 * <ul>
 *   <li><b>Claim</b>: one PENDING job is locked with {@code SKIP LOCKED} and set RUNNING in one transaction, so two
 *       replicas never run the same job.</li>
 *   <li><b>Step by step</b>: each step's work and its SUCCEEDED status commit together. After a crash the job is
 *       re-queued and completed steps are skipped.</li>
 *   <li><b>Retries</b>: transient errors are retried; business-rule failures fail the job at once with the reason.</li>
 *   <li><b>Outcome</b>: a failed PROVISION leaves the tenant FAILED (retryable); other operations leave it as it was.</li>
 * </ul>
 */
@Component
public class ProvisioningWorker {

    private static final Logger log = LoggerFactory.getLogger(ProvisioningWorker.class);

    private final ProvisioningJob.Repository jobs;
    private final ProvisioningStep.Repository steps;
    private final TenantRepository tenants;
    private final ProvisioningStepHandlers handlers;
    private final OutboxWriter outbox;
    private final TransactionTemplate tx;
    private final ScmPlatformProperties.Provisioning config;
    private final Clock clock;

    public ProvisioningWorker(ProvisioningJob.Repository jobs, ProvisioningStep.Repository steps, TenantRepository tenants,
                              ProvisioningStepHandlers handlers, OutboxWriter outbox, TransactionTemplate tx,
                              ScmPlatformProperties properties, Clock clock) {
        this.jobs = jobs;
        this.steps = steps;
        this.tenants = tenants;
        this.handlers = handlers;
        this.outbox = outbox;
        this.tx = tx;
        this.config = properties.provisioning();
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${scm.provisioning.poll-interval:2s}", initialDelayString = "${scm.provisioning.initial-delay:5s}")
    public void poll() {
        if (!config.workerEnabled()) {
            return;
        }
        while (runOnce()) {
            // drain the queue
        }
    }

    @Scheduled(fixedDelayString = "PT1M", initialDelayString = "PT1M")
    public void recoverStaleJobs() {
        if (!config.workerEnabled()) {
            return;
        }
        tx.executeWithoutResult(s -> {
            List<ProvisioningJob> stale = jobs.findStaleRunning(clock.instant().minus(config.staleAfter()));
            stale.forEach(job -> {
                log.warn("Re-queueing stale provisioning job {} for tenant id {}", job.getId(), job.getTenantId());
                job.requeueStale();
            });
        });
    }

    /** Claims and runs one job. Returns false when the queue is empty. */
    public boolean runOnce() {
        Long jobId = tx.execute(s -> jobs.lockNextPending().map(id -> {
            jobs.findById(id).orElseThrow().start(clock.instant());
            return id;
        }).orElse(null));
        if (jobId == null) {
            return false;
        }
        execute(jobId);
        return true;
    }

    private void execute(long jobId) {
        ProvisioningJob job = jobs.findById(jobId).orElseThrow();
        for (ProvisioningStep step : steps.findByJobIdOrderBySequenceNo(jobId)) {
            if (step.getStatus() == ProvisioningStep.Status.SUCCEEDED || step.getStatus() == ProvisioningStep.Status.SKIPPED) {
                continue;
            }
            String failure = runStepWithRetries(job, step.getId(), step.getStepCode());
            if (failure != null) {
                finishFailed(jobId, step.getStepCode(), failure);
                return;
            }
        }
        tx.executeWithoutResult(s -> {
            ProvisioningJob j = jobs.findById(jobId).orElseThrow();
            j.succeed(clock.instant());
            Tenant tenant = tenants.findById(j.getTenantId()).orElseThrow();
            outbox.append(tenant.getPublicId(), TenantService.AGGREGATE, tenant.getPublicId(), tenant.getRowVersion(),
                    "TenantLifecycleCompleted", Map.of("tenantId", tenant.getPublicId(), "operation", j.getOperation().name(),
                            "jobId", j.getId(), "tenantStatus", tenant.getStatus().name()));
        });
        log.info("Provisioning job {} ({}) succeeded", jobId, job.getOperation());
    }

    /** @return null on success, otherwise the final error message */
    private String runStepWithRetries(ProvisioningJob job, long stepId, String stepCode) {
        String lastError = null;
        for (int attempt = 1; attempt <= config.maxStepAttempts(); attempt++) {
            try {
                tx.executeWithoutResult(s -> {
                    ProvisioningStep step = steps.findById(stepId).orElseThrow();
                    step.begin(clock.instant());
                    handlers.execute(stepCode, jobs.findById(job.getId()).orElseThrow());
                    step.succeed(clock.instant());
                });
                return null;
            } catch (ApiException.BusinessRule permanent) {
                recordStepFailure(stepId, permanent.getMessage());
                return permanent.getMessage();
            } catch (RuntimeException transientError) {
                lastError = transientError.getClass().getSimpleName() + ": " + transientError.getMessage();
                log.warn("Step {} of job {} failed (attempt {}/{}): {}", stepCode, job.getId(), attempt,
                        config.maxStepAttempts(), lastError);
                recordStepFailure(stepId, lastError);
            }
        }
        return lastError;
    }

    private void recordStepFailure(long stepId, String error) {
        tx.executeWithoutResult(s -> {
            ProvisioningStep step = steps.findById(stepId).orElseThrow();
            if (step.getStatus() != ProvisioningStep.Status.RUNNING) {
                step.begin(clock.instant()); // the failed transaction rolled back begin(); count the attempt
            }
            step.fail(clock.instant(), error);
        });
    }

    private void finishFailed(long jobId, String stepCode, String error) {
        tx.executeWithoutResult(s -> {
            Instant now = clock.instant();
            ProvisioningJob job = jobs.findById(jobId).orElseThrow();
            job.fail(now, stepCode + ": " + error);
            Tenant tenant = tenants.findById(job.getTenantId()).orElseThrow();
            if (job.getOperation() == ProvisioningJob.Operation.PROVISION && tenant.getStatus() == Tenant.Status.PROVISIONING) {
                tenant.transitionTo(Tenant.Status.FAILED, Actor.SYSTEM.auditName());
                tenants.saveAndFlush(tenant);
            }
            outbox.append(tenant.getPublicId(), TenantService.AGGREGATE, tenant.getPublicId(), tenant.getRowVersion(),
                    "TenantLifecycleFailed", Map.of("tenantId", tenant.getPublicId(), "operation", job.getOperation().name(),
                            "jobId", job.getId(), "failedStep", stepCode, "reason", error));
        });
        log.warn("Provisioning job {} failed at {}: {}", jobId, stepCode, error);
    }
}
