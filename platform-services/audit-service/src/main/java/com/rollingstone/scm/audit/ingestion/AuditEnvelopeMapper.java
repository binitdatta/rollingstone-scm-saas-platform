package com.rollingstone.scm.audit.ingestion;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;

import org.springframework.stereotype.Component;

import com.rollingstone.scm.audit.event.AuditRecord;
import com.rollingstone.scm.audit.event.AuditTypes.ApprovalStatus;
import com.rollingstone.scm.audit.event.AuditTypes.Classification;
import com.rollingstone.scm.audit.event.AuditTypes.Outcome;
import com.rollingstone.scm.audit.event.AuditTypes.Severity;
import com.rollingstone.scm.audit.event.IpAddresses;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;

/**
 * Turns the wire envelope ({@link AuditEnvelope}) into the normalized {@link AuditRecord}: validates the contract,
 * applies defaults, normalizes IP addresses and hashes, and redacts secret-looking fields.
 */
@Component
public class AuditEnvelopeMapper {

    /** Producer clocks drift; anything further in the future than this is a producer bug, not a fact. */
    static final Duration MAX_FUTURE_SKEW = Duration.ofMinutes(5);
    static final int MAX_METADATA_BYTES = 64 * 1024;

    private final JsonMapper mapper;
    private final Validator validator;
    private final Redactor redactor;
    private final Clock clock;

    public AuditEnvelopeMapper(JsonMapper mapper, Validator validator, Redactor redactor, Clock clock) {
        this.mapper = mapper;
        this.validator = validator;
        this.redactor = redactor;
        this.clock = clock;
    }

    public AuditEnvelope parse(String json) {
        if (json == null || json.isBlank()) {
            throw new InvalidAuditEventException("EMPTY_MESSAGE", "The message has no body");
        }
        try {
            return mapper.readValue(json, AuditEnvelope.class);
        } catch (JacksonException e) {
            // Never echo the parser message: it can quote payload content into the failure table.
            throw new InvalidAuditEventException("MALFORMED_EVENT",
                    "The message is not a valid audit envelope (malformed JSON or a field of the wrong type)");
        }
    }

    public AuditRecord toRecord(AuditEnvelope e) {
        List<String> violations = new ArrayList<>();
        Set<ConstraintViolation<AuditEnvelope>> found = validator.validate(e);
        found.stream().sorted(Comparator.comparing(v -> v.getPropertyPath().toString()))
                .forEach(v -> violations.add(v.getPropertyPath() + ": " + v.getMessage()));
        if (e.occurredAt() != null && e.occurredAt().isAfter(clock.instant().plus(MAX_FUTURE_SKEW))) {
            violations.add("occurredAt: is more than 5 minutes in the future");
        }
        if (e.metadata() != null && !e.metadata().isNull()) {
            if (!e.metadata().isObject()) {
                violations.add("metadata: must be a JSON object");
            } else if (mapper.writeValueAsBytes(e.metadata()).length > MAX_METADATA_BYTES) {
                violations.add("metadata: must be at most 64 KB");
            }
        }
        String sourceIp = null;
        if (e.http() != null && e.http().sourceIp() != null) {
            try {
                sourceIp = IpAddresses.normalize(e.http().sourceIp());
            } catch (IllegalArgumentException ex) {
                violations.add("http.sourceIp: must be an IPv4 or IPv6 address literal");
            }
        }
        if (!violations.isEmpty()) {
            throw new InvalidAuditEventException("INVALID_AUDIT_EVENT", "The audit event violates the v1 contract", violations);
        }

        Severity severity = e.severity() != null ? e.severity() : defaultSeverity(e.outcome());
        AuditRecord.HttpDetail http = e.http() == null ? null : new AuditRecord.HttpDetail(
                upper(e.http().method()), e.http().routeTemplate(), e.http().statusCode(), sourceIp, e.http().userAgent(),
                e.http().durationMs(), e.http().requestId());
        AuditRecord.SecurityDetail security = e.security() == null ? null : new AuditRecord.SecurityDetail(
                e.security().authenticationMethod(), e.security().authorizationPolicy(), e.security().decision(),
                lower(e.security().tokenIdHash()), lower(e.security().sessionIdHash()),
                array(e.security().requestedScopes()), array(e.security().grantedScopes()), e.security().failureCode());
        List<AuditRecord.DataChange> changes = e.dataChanges() == null ? List.of() : e.dataChanges().stream()
                .map(c -> new AuditRecord.DataChange(c.entityType(), c.entityId(), c.operation(), array(c.changedFields()),
                        redactor.redact(c.before()), redactor.redact(c.after())))
                .toList();
        AuditRecord.AiDetail ai = e.ai() == null ? null : new AuditRecord.AiDetail(
                e.ai().agentId(), e.ai().executionId(), e.ai().parentExecutionId(), e.ai().modelProvider(),
                e.ai().modelName(), e.ai().modelVersion(), e.ai().toolName(), e.ai().promptTemplateId(),
                lower(e.ai().promptHash()), lower(e.ai().responseHash()), e.ai().inputTokens(), e.ai().outputTokens(),
                e.ai().estimatedCost(), e.ai().currency(), Boolean.TRUE.equals(e.ai().approvalRequired()), e.ai().approvalId(),
                e.ai().approvalStatus() != null ? e.ai().approvalStatus()
                        : Boolean.TRUE.equals(e.ai().approvalRequired()) ? ApprovalStatus.PENDING : ApprovalStatus.NOT_REQUIRED);

        return new AuditRecord(lower(e.eventId()), lower(e.tenantId()), e.category(), e.eventType(), e.schemaVersion(),
                e.source().service(), e.source().instance(), e.source().environment(),
                e.actor().type(), e.actor().issuer(), e.actor().subject(), e.actor().clientId(),
                e.action(), e.resource() == null ? null : e.resource().type(), e.resource() == null ? null : e.resource().id(),
                e.outcome(), severity, e.reasonCode(), e.correlationId(), e.traceId(), e.spanId(), e.occurredAt(),
                redactor.redact(e.metadata()), e.classification() != null ? e.classification() : Classification.INTERNAL,
                http, security, changes, ai);
    }

    static Severity defaultSeverity(Outcome outcome) {
        return switch (outcome) {
            case DENIED, FAILURE -> Severity.WARNING;
            case ERROR -> Severity.ERROR;
            default -> Severity.INFO;
        };
    }

    private ArrayNode array(List<String> values) {
        if (values == null) {
            return null;
        }
        ArrayNode node = mapper.createArrayNode();
        values.forEach(node::add);
        return node;
    }

    private static String lower(String s) {
        return s == null ? null : s.toLowerCase(Locale.ROOT);
    }

    private static String upper(String s) {
        return s == null ? null : s.toUpperCase(Locale.ROOT);
    }

    /** For callers that hold raw JSON (REST, Kafka): parse + normalize in one step. */
    public AuditRecord fromJson(String json) {
        return toRecord(parse(json));
    }

    JsonNode readTree(String json) {
        return mapper.readTree(json);
    }
}
