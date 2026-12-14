package com.rollingstone.scm.audit.ingestion;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

import org.springframework.stereotype.Component;

import com.rollingstone.scm.audit.event.AuditRecord;
import com.rollingstone.scm.audit.event.AuditTypes.ActorType;
import com.rollingstone.scm.audit.event.AuditTypes.Category;
import com.rollingstone.scm.audit.event.AuditTypes.ChangeOperation;
import com.rollingstone.scm.audit.event.AuditTypes.Classification;
import com.rollingstone.scm.audit.event.AuditTypes.Outcome;
import com.rollingstone.scm.audit.event.AuditTypes.Severity;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Derives audit records from the business events of platform-management-service (topic
 * {@code scm.platform.events.v1}). The platform service does not have to publish audit events separately: its
 * transactional-outbox events already state who changed what, when, and with which correlation id.
 *
 * <ul>
 *   <li>Identity providers, principals and organization access: ADMINISTRATION (SEC-016), CONFIDENTIAL.</li>
 *   <li>Tenant configuration, feature flags, data placement: CONFIGURATION.</li>
 *   <li>Everything else (tenant lifecycle, organizations, subscriptions, catalog): BUSINESS (SHR-009).</li>
 * </ul>
 */
@Component
public class PlatformEventMapper {

    private static final Pattern UUID = Pattern.compile(AuditEnvelope.UUID);

    private final JsonMapper mapper;
    private final Redactor redactor;

    public PlatformEventMapper(JsonMapper mapper, Redactor redactor) {
        this.mapper = mapper;
        this.redactor = redactor;
    }

    public AuditRecord fromJson(String json) {
        JsonNode e;
        try {
            e = mapper.readTree(json);
        } catch (JacksonException ex) {
            throw new InvalidAuditEventException("MALFORMED_EVENT", "The platform event is not valid JSON");
        }
        List<String> violations = new ArrayList<>();
        String eventId = text(e, "eventId");
        String eventType = text(e, "eventType");
        String aggregateType = text(e, "aggregateType");
        String aggregateId = text(e, "aggregateId");
        String tenantId = text(e, "tenantId");
        Instant occurredAt = null;
        if (eventId == null || !UUID.matcher(eventId).matches()) {
            violations.add("eventId: must be a UUID");
        }
        if (eventType == null || eventType.length() > 128) {
            violations.add("eventType: is required (max 128)");
        }
        if (aggregateType == null || aggregateId == null) {
            violations.add("aggregateType/aggregateId: are required");
        }
        if (tenantId != null && !UUID.matcher(tenantId).matches()) {
            violations.add("tenantId: must be a UUID");
        }
        try {
            occurredAt = Instant.parse(text(e, "occurredAt"));
        } catch (RuntimeException ex) {
            violations.add("occurredAt: must be an ISO-8601 instant");
        }
        if (!violations.isEmpty()) {
            throw new InvalidAuditEventException("INVALID_PLATFORM_EVENT", "The platform event cannot be audited", violations);
        }

        JsonNode meta = e.path("metadata");
        Category category = category(aggregateType, eventType);
        Outcome outcome = eventType.endsWith("Failed") ? Outcome.FAILURE
                : eventType.endsWith("Requested") ? Outcome.PENDING : Outcome.SUCCESS;
        JsonNode payload = redactor.redact(e.path("payload").isMissingNode() ? null : e.get("payload"));

        ObjectNode auditMetadata = mapper.createObjectNode();
        auditMetadata.put("sourceTopic", "scm.platform.events.v1");
        auditMetadata.put("aggregateVersion", e.path("aggregateVersion").asLong(0));

        ArrayNode changedFields = mapper.createArrayNode();
        if (payload != null && payload.isObject()) {
            payload.propertyNames().stream().sorted().forEach(changedFields::add);
        }
        AuditRecord.DataChange change = new AuditRecord.DataChange(aggregateType, truncate(aggregateId, 255),
                operation(eventType), changedFields, null, payload);

        return new AuditRecord(eventId.toLowerCase(Locale.ROOT), tenantId == null ? null : tenantId.toLowerCase(Locale.ROOT),
                category, eventType, Math.max(1, e.path("schemaVersion").asInt(1)),
                truncate(orDefault(text(meta, "sourceService"), "platform-management-service"), 128), null,
                truncate(orDefault(text(meta, "environment"), "unknown"), 32),
                actorType(text(meta, "actorType")), truncate(text(meta, "actorIssuer"), 768), truncate(text(meta, "actorSubject"), 255),
                truncate(text(meta, "actorClientId"), 255), eventType, truncate(aggregateType, 128), truncate(aggregateId, 255),
                outcome, outcome == Outcome.FAILURE ? Severity.WARNING : Severity.INFO, null,
                truncate(text(meta, "correlationId"), 128), null, null, occurredAt, auditMetadata,
                category == Category.ADMINISTRATION ? Classification.CONFIDENTIAL : Classification.INTERNAL,
                null, null, List.of(change), null);
    }

    static Category category(String aggregateType, String eventType) {
        if (aggregateType.startsWith("TenantIdentityProvider") || aggregateType.startsWith("TenantPrincipal")
                || eventType.startsWith("PrincipalOrganizationAccess")) {
            return Category.ADMINISTRATION;
        }
        if (aggregateType.equals("TenantConfiguration") || aggregateType.equals("TenantFeatureFlag")
                || aggregateType.equals("TenantDataPlacement")) {
            return Category.CONFIGURATION;
        }
        return Category.BUSINESS;
    }

    static ChangeOperation operation(String eventType) {
        if (eventType.endsWith("Created") || eventType.endsWith("Registered") || eventType.endsWith("Granted")) {
            return ChangeOperation.INSERT;
        }
        if (eventType.endsWith("Revoked") || eventType.endsWith("Deleted")) {
            return ChangeOperation.DELETE;
        }
        return ChangeOperation.UPDATE;
    }

    private static ActorType actorType(String value) {
        if (value == null) {
            return ActorType.SYSTEM;
        }
        try {
            return ActorType.valueOf(value);
        } catch (IllegalArgumentException e) {
            return ActorType.SYSTEM;
        }
    }

    private static String text(JsonNode node, String field) {
        JsonNode v = node.get(field);
        return v == null || v.isNull() ? null : v.asString();
    }

    private static String orDefault(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }

    private static String truncate(String s, int max) {
        return s == null || s.length() <= max ? s : s.substring(0, max);
    }
}
