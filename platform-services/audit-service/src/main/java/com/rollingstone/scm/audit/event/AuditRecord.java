package com.rollingstone.scm.audit.event;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import com.rollingstone.scm.audit.event.AuditTypes.ActorType;
import com.rollingstone.scm.audit.event.AuditTypes.ApprovalStatus;
import com.rollingstone.scm.audit.event.AuditTypes.Category;
import com.rollingstone.scm.audit.event.AuditTypes.ChangeOperation;
import com.rollingstone.scm.audit.event.AuditTypes.Classification;
import com.rollingstone.scm.audit.event.AuditTypes.Decision;
import com.rollingstone.scm.audit.event.AuditTypes.Outcome;
import com.rollingstone.scm.audit.event.AuditTypes.Severity;

import tools.jackson.databind.JsonNode;

/**
 * One audit fact in normalized form: what every ingestion path (Kafka canonical envelope, platform business events,
 * Keycloak events, REST, self-audit) is mapped to before it is stored, and what is rebuilt from the database when the
 * record's integrity is verified. The SHA-256 stored in {@code audit_event.payload_sha256} is computed over exactly
 * this structure (see {@link AuditRecordHasher}), so any later change to a stored row is detectable.
 *
 * <p>Detail parts are optional: {@code http}, {@code security} and {@code ai} are null when not applicable and
 * {@code dataChanges} is empty.</p>
 */
public record AuditRecord(
        String eventId,
        String tenantId,
        Category category,
        String eventType,
        int schemaVersion,
        String sourceService,
        String sourceInstance,
        String environment,
        ActorType actorType,
        String actorIssuer,
        String actorSubject,
        String actorClientId,
        String actionName,
        String resourceType,
        String resourceId,
        Outcome outcome,
        Severity severity,
        String reasonCode,
        String correlationId,
        String traceId,
        String spanId,
        Instant occurredAt,
        JsonNode metadata,
        Classification dataClassification,
        HttpDetail http,
        SecurityDetail security,
        List<DataChange> dataChanges,
        AiDetail ai) {

    public AuditRecord {
        dataChanges = dataChanges == null ? List.of() : List.copyOf(dataChanges);
    }

    /** HTTP request that caused the event. {@code sourceIp} is the textual IPv4/IPv6 address. */
    public record HttpDetail(String httpMethod, String routeTemplate, Integer statusCode, String sourceIp,
                             String userAgent, Long durationMs, String requestId) {
    }

    /**
     * Authentication / authorization detail. Token and session ids are stored only as SHA-256 hashes (hex here) so
     * the audit trail can correlate them without ever holding a usable credential.
     */
    public record SecurityDetail(String authenticationMethod, String authorizationPolicy, Decision decision,
                                 String tokenIdHash, String sessionIdHash, JsonNode requestedScopes,
                                 JsonNode grantedScopes, String failureCode) {
    }

    /** Field-level change of one entity; values are redacted before they reach this record. */
    public record DataChange(String entityType, String entityId, ChangeOperation operation, JsonNode changedFields,
                             JsonNode beforeRedacted, JsonNode afterRedacted) {
    }

    /** AI agent execution (AIG-010). Prompts and responses are stored only as SHA-256 hashes (hex here). */
    public record AiDetail(String agentId, String executionId, String parentExecutionId, String modelProvider,
                           String modelName, String modelVersion, String toolName, String promptTemplateId,
                           String promptHash, String responseHash, Long inputTokens, Long outputTokens,
                           BigDecimal estimatedCost, String currency, boolean approvalRequired, String approvalId,
                           ApprovalStatus approvalStatus) {
    }
}
