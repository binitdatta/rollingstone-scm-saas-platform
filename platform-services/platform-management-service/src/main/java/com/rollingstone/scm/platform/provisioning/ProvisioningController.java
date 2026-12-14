package com.rollingstone.scm.platform.provisioning;

import java.net.URI;
import java.time.Instant;
import java.util.List;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;

import org.springframework.data.domain.Sort;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.rollingstone.scm.platform.common.web.PageResponse;
import com.rollingstone.scm.platform.common.web.Paging;
import com.rollingstone.scm.platform.idempotency.IdempotencyService;
import com.rollingstone.scm.platform.tenant.TenantController;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

/**
 * Tenant lifecycle commands (SaaS-007, SaaS-011, SaaS-012). Asynchronous: POST answers 202 Accepted with the job
 * location; clients poll the job (or listen for TenantLifecycleCompleted / TenantLifecycleFailed events).
 */
@RestController
@RequestMapping("/api/v1/tenants/{tenantId}/lifecycle-jobs")
@Tag(name = "Tenant lifecycle", description = "Provision / suspend / resume / decommission as durable jobs")
public class ProvisioningController {

    public record LifecycleCommand(@NotNull ProvisioningJob.Operation operation) {
    }

    public record StepResponse(String stepCode, int sequenceNo, ProvisioningStep.Status status, int attemptCount,
                               Instant startedAt, Instant completedAt, String errorSummary) {
    }

    public record JobResponse(long jobId, String tenantId, String requestId, ProvisioningJob.Operation operation,
                              ProvisioningJob.Status status, String requestedBy, Instant requestedAt, Instant startedAt,
                              Instant completedAt, String errorSummary, List<StepResponse> steps) {
    }

    private final ProvisioningService provisioning;
    private final IdempotencyService idempotency;

    public ProvisioningController(ProvisioningService provisioning, IdempotencyService idempotency) {
        this.provisioning = provisioning;
        this.idempotency = idempotency;
    }

    @PostMapping
    @Operation(summary = "Request a lifecycle operation. 202 Accepted; requires an Idempotency-Key header.")
    public ResponseEntity<JobResponse> request(@PathVariable String tenantId,
                                               @RequestHeader(name = TenantController.IDEMPOTENCY_KEY, required = false) String key,
                                               @Valid @RequestBody LifecycleCommand command) {
        IdempotencyService.Outcome outcome = idempotency.execute(tenantId, "tenant.lifecycle", key, command, 202,
                () -> String.valueOf(provisioning.request(tenantId, command.operation()).getId()));
        long jobId = Long.parseLong(outcome.reference());
        URI location = URI.create("/api/v1/tenants/" + tenantId + "/lifecycle-jobs/" + jobId);
        return ResponseEntity.accepted().location(location)
                .header(TenantController.REPLAYED, String.valueOf(outcome.replayed()))
                .body(toResponse(tenantId, provisioning.get(tenantId, jobId)));
    }

    @GetMapping
    public PageResponse<JobResponse> list(@PathVariable String tenantId, @RequestParam(defaultValue = "0") int page,
                                          @RequestParam(defaultValue = "20") int size) {
        return PageResponse.of(provisioning.list(tenantId, Paging.of(page, size, Sort.unsorted())),
                job -> toResponse(tenantId, new ProvisioningService.JobView(job, null)));
    }

    @GetMapping("/{jobId}")
    public JobResponse get(@PathVariable String tenantId, @PathVariable long jobId) {
        return toResponse(tenantId, provisioning.get(tenantId, jobId));
    }

    static JobResponse toResponse(String tenantPublicId, ProvisioningService.JobView view) {
        ProvisioningJob j = view.job();
        List<StepResponse> steps = view.steps() == null ? null : view.steps().stream()
                .map(s -> new StepResponse(s.getStepCode(), s.getSequenceNo(), s.getStatus(), s.getAttemptCount(),
                        s.getStartedAt(), s.getCompletedAt(), s.getErrorSummary()))
                .toList();
        return new JobResponse(j.getId(), tenantPublicId, j.getRequestId(), j.getOperation(), j.getStatus(),
                j.getRequestedBy(), j.getRequestedAt(), j.getStartedAt(), j.getCompletedAt(), j.getErrorSummary(), steps);
    }
}
