package com.rollingstone.scm.audit.operations;

import java.util.List;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.rollingstone.scm.audit.common.web.PageResponse;
import com.rollingstone.scm.audit.ingestion.AuditIngestionFailure;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

@RestController
@RequestMapping("/api/v1/ingestion")
@Tag(name = "Ingestion operations")
public class IngestionOpsController {

    public record DiscardRequest(String reason) {
    }

    private final IngestionOpsService ops;

    public IngestionOpsController(IngestionOpsService ops) {
        this.ops = ops;
    }

    @GetMapping("/failures")
    @Operation(summary = "Parked messages (default: OPEN). Coordinates, error code and payload hash - never the payload")
    public PageResponse<IngestionOpsService.FailureView> failures(@RequestParam(required = false) List<AuditIngestionFailure.Status> status,
                                                                  @RequestParam(defaultValue = "0") int page,
                                                                  @RequestParam(defaultValue = "20") int size) {
        return ops.failures(status, page, size);
    }

    @PostMapping("/failures/{failureId}/retry")
    @Operation(summary = "Re-read the message from Kafka at its offset and ingest it again")
    public IngestionOpsService.RetryResult retry(@PathVariable long failureId) {
        return ops.retry(failureId);
    }

    @PostMapping("/failures/{failureId}/discard")
    @Operation(summary = "Give up on a parked message (reason required; the decision is audited)")
    public IngestionOpsService.FailureView discard(@PathVariable long failureId, @RequestBody DiscardRequest body) {
        return ops.discard(failureId, body == null ? null : body.reason());
    }

    @PostMapping("/keycloak/poll")
    @Operation(summary = "Pull Keycloak user and admin events now")
    public com.rollingstone.scm.audit.collector.KeycloakEventCollector.PollResult pollKeycloak() {
        return ops.pollKeycloak();
    }

    @GetMapping("/lag")
    @Operation(summary = "Consumer lag per partition and failure counts by status")
    public IngestionOpsService.Lag lag() {
        return ops.lag();
    }
}
