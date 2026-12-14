package com.rollingstone.scm.platform.provisioning;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.rollingstone.scm.platform.common.error.ApiException;
import com.rollingstone.scm.platform.common.security.CurrentActor;
import com.rollingstone.scm.platform.common.security.Roles;
import com.rollingstone.scm.platform.outbox.OutboxWriter;
import com.rollingstone.scm.platform.provisioning.ProvisioningJob.Operation;
import com.rollingstone.scm.platform.tenant.LifecycleRules;
import com.rollingstone.scm.platform.tenant.Tenant;
import com.rollingstone.scm.platform.tenant.TenantRepository;
import com.rollingstone.scm.platform.tenant.TenantScope;
import com.rollingstone.scm.platform.tenant.TenantService;

/**
 * Accepts tenant lifecycle commands. The command is validated and recorded synchronously (so the caller learns
 * immediately whether it is allowed); execution happens asynchronously in {@link ProvisioningWorker}.
 */
@Service
@Transactional(readOnly = true)
public class ProvisioningService {

    private final ProvisioningJob.Repository jobs;
    private final ProvisioningStep.Repository steps;
    private final TenantRepository tenants;
    private final TenantScope scope;
    private final CurrentActor currentActor;
    private final OutboxWriter outbox;
    private final Clock clock;

    public ProvisioningService(ProvisioningJob.Repository jobs, ProvisioningStep.Repository steps, TenantRepository tenants,
                               TenantScope scope, CurrentActor currentActor, OutboxWriter outbox, Clock clock) {
        this.jobs = jobs;
        this.steps = steps;
        this.tenants = tenants;
        this.scope = scope;
        this.currentActor = currentActor;
        this.outbox = outbox;
        this.clock = clock;
    }

    public record JobView(ProvisioningJob job, List<ProvisioningStep> steps) {
    }

    @PreAuthorize(Roles.IS_PLATFORM_ADMIN)
    @Transactional
    public ProvisioningJob request(String tenantPublicId, Operation operation) {
        Tenant tenant = scope.require(tenantPublicId);
        if (!LifecycleRules.requiredStatus(operation).contains(tenant.getStatus())) {
            throw new ApiException.BusinessRule("OPERATION_NOT_ALLOWED", operation + " is not allowed while tenant "
                    + tenant.getTenantCode() + " is " + tenant.getStatus() + "; allowed in " + LifecycleRules.requiredStatus(operation));
        }
        if (jobs.existsByTenantIdAndStatusIn(tenant.getId(), List.of(ProvisioningJob.Status.PENDING, ProvisioningJob.Status.RUNNING))) {
            throw new ApiException.Conflict("JOB_ALREADY_RUNNING",
                    "Tenant " + tenant.getTenantCode() + " already has a lifecycle job in progress");
        }
        Instant now = clock.instant();
        String actor = currentActor.get().auditName();
        ProvisioningJob job = jobs.saveAndFlush(new ProvisioningJob(tenant.getId(), UUID.randomUUID().toString(), operation,
                actor, now));
        List<String> plan = LifecycleRules.steps(operation);
        for (int i = 0; i < plan.size(); i++) {
            steps.save(new ProvisioningStep(job.getId(), plan.get(i), (i + 1) * 10));
        }
        if (operation == Operation.PROVISION) {
            tenant.transitionTo(Tenant.Status.PROVISIONING, actor);
            tenants.saveAndFlush(tenant);
        }
        outbox.append(tenant.getPublicId(), TenantService.AGGREGATE, tenant.getPublicId(), tenant.getRowVersion(),
                "TenantLifecycleRequested", Map.of("tenantId", tenant.getPublicId(), "operation", operation.name(),
                        "jobId", job.getId(), "requestId", job.getRequestId()));
        return job;
    }

    @PreAuthorize(Roles.CAN_READ)
    public Page<ProvisioningJob> list(String tenantPublicId, Pageable pageable) {
        Tenant tenant = scope.require(tenantPublicId);
        return jobs.findByTenantIdOrderByRequestedAtDesc(tenant.getId(), pageable);
    }

    @PreAuthorize(Roles.CAN_READ)
    public JobView get(String tenantPublicId, long jobId) {
        Tenant tenant = scope.require(tenantPublicId);
        ProvisioningJob job = jobs.findByTenantIdAndId(tenant.getId(), jobId)
                .orElseThrow(() -> new ApiException.NotFound("Provisioning job", jobId));
        return new JobView(job, steps.findByJobIdOrderBySequenceNo(job.getId()));
    }

    @PreAuthorize(Roles.IS_PLATFORM_STAFF)
    public List<ProvisioningJob> recentAcrossTenants() {
        return jobs.findTop10ByOrderByRequestedAtDesc();
    }
}
