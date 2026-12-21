package com.rollingstone.scm.warehouseoutbound.outbox;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import org.springframework.stereotype.Component;

import tools.jackson.databind.JsonNode;

import com.rollingstone.scm.warehouseoutbound.common.json.JsonSupport;
import com.rollingstone.scm.warehouseoutbound.config.ScmOutboundProperties;
import com.rollingstone.scm.warehouseoutbound.tenant.TenantRegistry;

/** Turns a warehouse outbound domain event into an audit envelope (audit-service contract v1, category BUSINESS). */
@Component
public class AuditEnvelopes {

    private final JsonSupport json;
    private final ScmOutboundProperties properties;

    public AuditEnvelopes(JsonSupport json, ScmOutboundProperties properties) {
        this.json = json;
        this.properties = properties;
    }

    /** Deterministic: a re-sent outbox row produces the same audit event id, which audit-service deduplicates. */
    public static UUID auditEventId(UUID domainEventId) {
        return UUID.nameUUIDFromBytes(("audit:" + domainEventId).getBytes(StandardCharsets.UTF_8));
    }

    public String fromDomainEvent(JsonNode d) {
        JsonNode meta = d.path("metadata");
        JsonNode payload = d.path("payload");
        String tenantId = text(d, "tenantId");
        Map<String, Object> e = new LinkedHashMap<>();
        e.put("eventId", auditEventId(UUID.fromString(text(d, "eventId"))).toString());
        e.put("schemaVersion", 1);
        e.put("tenantId", TenantRegistry.PLATFORM.equals(tenantId) ? null : tenantId);
        e.put("category", "OutboundTemplateApplied".equals(text(d, "eventType")) ? "CONFIGURATION" : "BUSINESS");
        e.put("eventType", text(d, "eventType"));
        e.put("source", Map.of("service", properties.serviceName(), "environment", properties.environment()));
        Map<String, Object> actor = new LinkedHashMap<>();
        actor.put("type", text(meta, "actorType"));
        actor.put("issuer", text(meta, "actorIssuer"));
        actor.put("subject", text(meta, "actorSubject"));
        actor.put("clientId", text(meta, "actorClientId"));
        e.put("actor", actor);
        e.put("action", text(payload, "action"));
        Map<String, Object> resource = new LinkedHashMap<>();
        resource.put("type", text(d, "aggregateType"));
        resource.put("id", text(payload, "key"));
        e.put("resource", resource);
        e.put("outcome", "SUCCESS");
        e.put("correlationId", text(meta, "correlationId"));
        e.put("occurredAt", text(d, "occurredAt"));
        e.put("classification", "INTERNAL");
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("masterType", text(payload, "masterType"));
        details.put("status", text(payload, "status"));
        details.put("aggregateVersion", d.path("aggregateVersion").asLong());
        if (payload.has("changes")) {
            details.put("changes", payload.get("changes"));
        }
        if (payload.hasNonNull("comment")) {
            details.put("comment", text(payload, "comment"));
        }
        if (payload.has("counts")) {
            details.put("counts", payload.get("counts"));
        }
        e.put("metadata", details);
        return json.write(e);
    }

    private static String text(JsonNode node, String field) {
        JsonNode v = node == null ? null : node.get(field);
        return v == null || v.isNull() ? null : v.asString();
    }
}
