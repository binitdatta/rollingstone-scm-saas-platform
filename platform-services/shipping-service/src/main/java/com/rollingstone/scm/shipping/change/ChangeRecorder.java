package com.rollingstone.scm.shipping.change;

import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.rollingstone.scm.shipping.common.json.JsonSupport;
import com.rollingstone.scm.shipping.common.security.Actor;
import com.rollingstone.scm.shipping.common.security.CurrentActor;
import com.rollingstone.scm.shipping.common.web.CorrelationIdFilter;
import com.rollingstone.scm.shipping.config.ScmShippingProperties;
import com.rollingstone.scm.shipping.outbox.OutboxEvent;
import com.rollingstone.scm.shipping.outbox.OutboxEventRepository;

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
    private final ScmShippingProperties properties;
    private final Clock clock;

    public ChangeRecorder(BusinessAudit.Repository audits, OutboxEventRepository outbox, JsonSupport json, CurrentActor currentActor,
                          ScmShippingProperties properties, Clock clock) {
        this.audits = audits;
        this.outbox = outbox;
        this.json = json;
        this.currentActor = currentActor;
        this.properties = properties;
        this.clock = clock;
    }

    /**
     * Evidence of a shipping command: a business_audit row on the record it created or changed and one outbox event.
     * {@code entityType} is the history key (SHIPMENT, CARRIER_MANIFEST), {@code aggregateType} + {@code version} + {@code eventType}
     * must be unique per record, as the outbox requires; {@code data} is the event body (quantities, amounts, codes -
     * never personal data).
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void recordShipping(String tenantId, String entityType, long entityId, String key, String aggregateType, long version,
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
        payload.put("action", "shipping." + action);
        payload.put("operation", operation.name());
        payload.put("status", status);
        payload.put("comment", comment);
        payload.put("data", data);
        append(tenantId, aggregateType, entityId, version, eventType, payload, now);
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
