package com.rollingstone.scm.audit.ingestion;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import com.rollingstone.scm.audit.event.AuditTypes;

import tools.jackson.databind.JsonNode;

/**
 * Wire contract of topic {@code scm.audit.events.v1} (and of {@code POST /api/v1/audit-events}), schema version 1.
 * Every SCM service and AI agent publishes its audit facts in this shape. Example:
 *
 * <pre>{@code
 * {
 *   "eventId": "0b9f8a3c-...", "schemaVersion": 1,
 *   "tenantId": "7c9e6679-7425-40de-944b-e07fc1f90ae7",
 *   "category": "AUTHORIZATION", "eventType": "AccessDenied",
 *   "source": {"service": "wms-inventory-service", "instance": "pod-7f9c", "environment": "prod"},
 *   "actor": {"type": "USER", "issuer": "https://sso.example/realms/rollingstone-scm", "subject": "f1c2...", "clientId": "scm-wms-web"},
 *   "action": "inventory.adjust", "resource": {"type": "InventoryBalance", "id": "SKU-1:DC-01"},
 *   "outcome": "DENIED", "severity": "WARNING", "reasonCode": "MISSING_ROLE",
 *   "correlationId": "c0ffee00-...", "occurredAt": "2026-12-13T10:15:30.123456Z",
 *   "classification": "INTERNAL", "metadata": {"facility": "DC-01"},
 *   "security": {"decision": "DENY", "authorizationPolicy": "inventory-adjust", "failureCode": "MISSING_ROLE"}
 * }
 * }</pre>
 *
 * Producers MUST NOT put secrets, access tokens, passwords, raw prompts or unredacted personal data in any field;
 * the service redacts well-known secret field names as a safety net, but redaction is the producer's duty.
 */
public record AuditEnvelope(
        @NotNull @Pattern(regexp = UUID, message = "must be a UUID") String eventId,
        @NotNull @Min(1) @Max(1) Integer schemaVersion,
        @Pattern(regexp = UUID, message = "must be a UUID") String tenantId,
        @NotNull AuditTypes.Category category,
        @NotBlank @Size(max = 128) @Pattern(regexp = NAME, message = "letters, digits and . _ - only") String eventType,
        @NotNull @Valid Source source,
        @NotNull @Valid Actor actor,
        @NotBlank @Size(max = 128) String action,
        @Valid Resource resource,
        @NotNull AuditTypes.Outcome outcome,
        AuditTypes.Severity severity,
        @Size(max = 128) String reasonCode,
        @Size(max = 128) @Pattern(regexp = "^[A-Za-z0-9._:-]*$", message = "letters, digits and . _ : - only") String correlationId,
        @Pattern(regexp = "^[0-9a-f]{32}$", message = "must be 32 lowercase hex characters (W3C trace id)") String traceId,
        @Pattern(regexp = "^[0-9a-f]{16}$", message = "must be 16 lowercase hex characters (W3C span id)") String spanId,
        @NotNull Instant occurredAt,
        AuditTypes.Classification classification,
        JsonNode metadata,
        @Valid Http http,
        @Valid Security security,
        @Size(max = 50) List<@Valid DataChange> dataChanges,
        @Valid Ai ai) {

    static final String UUID = "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$";
    static final String NAME = "^[A-Za-z0-9._-]+$";
    static final String SHA256_HEX = "^[0-9a-fA-F]{64}$";

    public record Source(@NotBlank @Size(max = 128) @Pattern(regexp = NAME, message = "letters, digits and . _ - only") String service,
                         @Size(max = 128) String instance,
                         @NotBlank @Size(max = 32) String environment) {
    }

    public record Actor(@NotNull AuditTypes.ActorType type,
                        @Size(max = 768) String issuer,
                        @Size(max = 255) String subject,
                        @Size(max = 255) String clientId) {
    }

    public record Resource(@Size(max = 128) String type, @Size(max = 255) String id) {
    }

    public record Http(@Size(max = 16) String method,
                       @Size(max = 512) String routeTemplate,
                       @Min(100) @Max(599) Integer statusCode,
                       @Size(max = 45) String sourceIp,
                       @Size(max = 512) String userAgent,
                       @Min(0) Long durationMs,
                       @Size(max = 128) String requestId) {
    }

    public record Security(@Size(max = 64) String authenticationMethod,
                           @Size(max = 128) String authorizationPolicy,
                           @NotNull AuditTypes.Decision decision,
                           @Pattern(regexp = SHA256_HEX, message = "must be a SHA-256 hex digest, never the raw token") String tokenIdHash,
                           @Pattern(regexp = SHA256_HEX, message = "must be a SHA-256 hex digest, never the raw session id") String sessionIdHash,
                           @Size(max = 50) List<@Size(max = 200) String> requestedScopes,
                           @Size(max = 50) List<@Size(max = 200) String> grantedScopes,
                           @Size(max = 128) String failureCode) {
    }

    public record DataChange(@NotBlank @Size(max = 128) String entityType,
                             @NotBlank @Size(max = 255) String entityId,
                             @NotNull AuditTypes.ChangeOperation operation,
                             @Size(max = 200) List<@Size(max = 128) String> changedFields,
                             JsonNode before,
                             JsonNode after) {
    }

    public record Ai(@NotBlank @Size(max = 128) String agentId,
                     @NotBlank @Size(max = 128) String executionId,
                     @Size(max = 128) String parentExecutionId,
                     @Size(max = 64) String modelProvider,
                     @Size(max = 128) String modelName,
                     @Size(max = 128) String modelVersion,
                     @Size(max = 128) String toolName,
                     @Size(max = 128) String promptTemplateId,
                     @Pattern(regexp = SHA256_HEX, message = "must be a SHA-256 hex digest, never the raw prompt") String promptHash,
                     @Pattern(regexp = SHA256_HEX, message = "must be a SHA-256 hex digest, never the raw response") String responseHash,
                     @Min(0) Long inputTokens,
                     @Min(0) Long outputTokens,
                     @DecimalMin("0") BigDecimal estimatedCost,
                     @Pattern(regexp = "^[A-Z]{3}$", message = "must be an ISO 4217 code") String currency,
                     Boolean approvalRequired,
                     @Size(max = 128) String approvalId,
                     AuditTypes.ApprovalStatus approvalStatus) {
    }
}
