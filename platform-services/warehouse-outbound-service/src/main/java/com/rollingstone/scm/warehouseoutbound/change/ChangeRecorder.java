package com.rollingstone.scm.warehouseoutbound.change;

import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.rollingstone.scm.warehouseoutbound.catalog.MasterType;
import com.rollingstone.scm.warehouseoutbound.common.json.JsonSupport;
import com.rollingstone.scm.warehouseoutbound.common.security.Actor;
import com.rollingstone.scm.warehouseoutbound.common.security.CurrentActor;
import com.rollingstone.scm.warehouseoutbound.common.web.CorrelationIdFilter;
import com.rollingstone.scm.warehouseoutbound.config.ScmOutboundProperties;
import com.rollingstone.scm.warehouseoutbound.model.GovernedEntity;
import com.rollingstone.scm.warehouseoutbound.outbox.OutboxEvent;
import com.rollingstone.scm.warehouseoutbound.outbox.OutboxEventRepository;

/**
 * Writes the evidence of a change: one business_audit row (the record's own history) and one outbox event
 * (published to Kafka, and from there to audit-service). {@link Propagation#MANDATORY}: there is no way to record a
 * change outside the transaction that makes it - which is what keeps the data, its history and its events consistent.
 */
@Component
public class ChangeRecorder {

    private final BusinessAudit.Repository audits;
    private final OutboxEventRepository outbox;
    private final JsonSupport json;
    private final CurrentActor currentActor;
    private final ScmOutboundProperties properties;
    private final Clock clock;

    public ChangeRecorder(BusinessAudit.Repository audits, OutboxEventRepository outbox, JsonSupport json, CurrentActor currentActor,
                          ScmOutboundProperties properties, Clock clock) {
        this.audits = audits;
        this.outbox = outbox;
        this.json = json;
        this.currentActor = currentActor;
        this.properties = properties;
        this.clock = clock;
    }

    /**
     * @param action   past-tense suffix of the event type: Created, Updated, Approved, Rejected, Deactivated,
     *                 Reactivated, Archived, ExternalIdLinked, ExternalIdUnlinked, CalendarChanged
     * @param changes  field -> {from, to}; may be empty
     * @param view     the record after the change
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void record(MasterType type, GovernedEntity entity, String key, BusinessAudit.Operation operation, String action,
                       Map<String, ?> changes, String comment, Map<String, Object> view) {
        Actor actor = currentActor.get();
        Instant now = clock.instant();
        String correlationId = CorrelationIdFilter.current();
        Map<String, Object> history = new LinkedHashMap<>(changes);
        if (comment != null) {
            history.put("_comment", comment);
        }
        audits.save(new BusinessAudit(entity.getTenantId(), type.name(), entity.getId(), operation, truncate(actor.auditName(), 255),
                correlationId, history.isEmpty() ? null : json.write(history), now));

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("masterType", type.name());
        payload.put("key", key);
        payload.put("action", "outbound." + type.path() + "." + action.toLowerCase());
        payload.put("operation", operation.name());
        payload.put("status", entity.getLifecycleStatus().name());
        payload.put("changes", changes);
        payload.put("comment", comment);
        payload.put("data", view);
        append(entity.getTenantId(), type.aggregate(), entity.getId(), entity.version(), type.aggregate() + action, payload, now);
    }

    /**
     * Evidence of a warehouse command: a business_audit row on the record it created or changed and one outbox event.
     * {@code entityType} is the history key (OUTBOUND_ORDER, PICK_WORK), {@code aggregateType} + {@code version} + {@code eventType}
     * must be unique per record, as the outbox requires; {@code data} is the event body (quantities, amounts, codes -
     * never personal data).
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void recordOutbound(String tenantId, String entityType, long entityId, String key, String aggregateType, long version,
                            String eventType, BusinessAudit.Operation operation, String action, String status,
                            Map<String, Object> history, String comment, Map<String, Object> data) {
        Actor actor = currentActor.get();
        Instant now = clock.instant();
        Map<String, Object> h = new LinkedHashMap<>(history == null ? Map.of() : history);
        if (comment != null) {
            h.put("_comment", comment);
        }
        audits.save(new BusinessAudit(tenantId, entityType, entityId, operation, truncate(actor.auditName(), 255),
                CorrelationIdFilter.current(), h.isEmpty() ? null : json.write(h), now));
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("masterType", entityType);
        payload.put("key", key);
        payload.put("action", "outbound." + action);
        payload.put("operation", operation.name());
        payload.put("status", status);
        payload.put("comment", comment);
        payload.put("data", data);
        append(tenantId, aggregateType, entityId, version, eventType, payload, now);
    }

    /** Tenant-level event without a single record (the template was applied to a tenant). */
    @Transactional(propagation = Propagation.MANDATORY)
    public void recordTenantEvent(String tenantId, String eventType, Map<String, Object> payload) {
        Instant now = clock.instant();
        append(tenantId, "TenantOutboundData", 0L, now.toEpochMilli(), eventType, payload, now);
    }

    private void append(String tenantId, String aggregateType, long aggregateId, long version, String eventType,
                        Map<String, Object> payload, Instant now) {
        Actor actor = currentActor.get();
        UUID eventId = UUID.randomUUID();
        String correlationId = CorrelationIdFilter.current();
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("correlationId", correlationId);
        metadata.put("sourceService", properties.serviceName());
        metadata.put("environment", properties.environment());
        metadata.put("actorType", actor.actorType().name());
        metadata.put("actorSubject", actor.subject());
        metadata.put("actorIssuer", actor.issuer());
        metadata.put("actorClientId", actor.clientId());
        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("eventId", eventId.toString());
        envelope.put("eventType", eventType);
        envelope.put("schemaVersion", 1);
        envelope.put("occurredAt", now.toString());
        envelope.put("tenantId", tenantId);
        envelope.put("aggregateType", aggregateType);
        envelope.put("aggregateId", String.valueOf(aggregateId));
        envelope.put("aggregateVersion", version);
        envelope.put("metadata", metadata);
        envelope.put("payload", payload);
        outbox.save(new OutboxEvent(eventId, tenantId, aggregateType, aggregateId, version, eventType, json.write(envelope),
                correlationId, now));
    }

    private static String truncate(String s, int max) {
        return s == null || s.length() <= max ? s : s.substring(0, max);
    }
}
