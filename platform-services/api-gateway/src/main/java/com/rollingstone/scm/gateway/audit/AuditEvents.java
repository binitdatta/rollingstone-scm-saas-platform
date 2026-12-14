package com.rollingstone.scm.gateway.audit;

import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.rollingstone.scm.gateway.common.json.JsonSupport;
import com.rollingstone.scm.gateway.common.security.Actor;
import com.rollingstone.scm.gateway.common.security.CurrentActor;
import com.rollingstone.scm.gateway.common.web.CorrelationIdFilter;
import com.rollingstone.scm.gateway.config.ScmGatewayProperties;
import com.rollingstone.scm.gateway.model.TenantGatewayConfig;
import com.rollingstone.scm.gateway.outbox.OutboxEvent;
import com.rollingstone.scm.gateway.outbox.OutboxEventRepository;

/**
 * Writes audit envelopes (the audit-service v1 contract) to the outbox; OutboxRelay publishes them to
 * scm.audit.events.v1. Configuration changes are written in the same transaction as the change (no change without
 * evidence); access denials are written in their own small transaction.
 */
@Component
public class AuditEvents {

    /** A refused proxy request, as the gateway saw it. */
    public record Denial(String tenantId, String errorCode, int status, String method, String path, String routeCode,
                         String clientIp, String userAgent, Actor actor, List<String> grantedScopes) {
    }

    private final OutboxEventRepository outbox;
    private final JsonSupport json;
    private final CurrentActor currentActor;
    private final ScmGatewayProperties properties;
    private final Clock clock;

    public AuditEvents(OutboxEventRepository outbox, JsonSupport json, CurrentActor currentActor, ScmGatewayProperties properties,
                       Clock clock) {
        this.outbox = outbox;
        this.json = json;
        this.currentActor = currentActor;
        this.properties = properties;
        this.clock = clock;
    }

    /** A change to gateway configuration (working copy, revision life cycle, upstream registry). */
    @Transactional(propagation = Propagation.MANDATORY)
    public void configuration(String tenantId, String eventType, String action, String resourceType, String resourceId,
                              Map<String, ?> details) {
        Actor a = currentActor.get();
        Map<String, Object> e = envelope(tenantId, "CONFIGURATION", eventType, action, resourceType, resourceId, "SUCCESS", a);
        e.put("metadata", details);
        save(tenantId, resourceType, resourceId, eventType, e);
    }

    /** SEC-015 at the edge: a request the gateway refused before it reached any service. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void denial(Denial d) {
        Map<String, Object> e = envelope(d.tenantId(), "AUTHORIZATION", "GatewayAccessDenied", "gateway.proxy",
                "GatewayRoute", d.routeCode(), "DENIED", d.actor());
        e.put("severity", d.status() == 429 ? "INFO" : "WARNING");
        e.put("reasonCode", d.errorCode());
        Map<String, Object> http = new LinkedHashMap<>();
        http.put("method", d.method());
        http.put("routeTemplate", truncate(d.path(), 512));
        http.put("statusCode", d.status());
        http.put("sourceIp", d.clientIp());
        http.put("userAgent", truncate(d.userAgent(), 512));
        http.put("requestId", CorrelationIdFilter.current());
        e.put("http", http);
        Map<String, Object> security = new LinkedHashMap<>();
        security.put("authenticationMethod", d.actor() == null ? "none" : "bearer-jwt");
        security.put("authorizationPolicy", "gateway-published-config");
        security.put("decision", "DENY");
        security.put("grantedScopes", d.grantedScopes() == null ? List.of() : d.grantedScopes().stream().limit(50).toList());
        security.put("failureCode", d.errorCode());
        e.put("security", security);
        save(d.tenantId(), "GatewayRoute", d.routeCode() == null ? "none" : d.routeCode(), "GatewayAccessDenied", e);
    }

    private Map<String, Object> envelope(String tenantId, String category, String eventType, String action,
                                         String resourceType, String resourceId, String outcome, Actor a) {
        Map<String, Object> e = new LinkedHashMap<>();
        e.put("eventId", UUID.randomUUID().toString());
        e.put("schemaVersion", 1);
        e.put("tenantId", auditTenant(tenantId));
        e.put("category", category);
        e.put("eventType", eventType);
        e.put("source", Map.of("service", properties.serviceName(), "environment", properties.environment()));
        Map<String, Object> actor = new LinkedHashMap<>();
        if (a == null) {
            actor.put("type", "ANONYMOUS");
        } else {
            actor.put("type", a.actorType().name());
            actor.put("issuer", a.issuer());
            actor.put("subject", a.subject());
            actor.put("clientId", a.clientId());
        }
        e.put("actor", actor);
        e.put("action", action);
        Map<String, Object> resource = new LinkedHashMap<>();
        resource.put("type", resourceType);
        resource.put("id", resourceId == null ? null : truncate(resourceId, 255));
        e.put("resource", resource);
        e.put("outcome", outcome);
        e.put("correlationId", CorrelationIdFilter.current());
        e.put("occurredAt", clock.instant().toString());
        e.put("classification", "INTERNAL");
        return e;
    }

    private void save(String tenantId, String aggregateType, String aggregateId, String eventType, Map<String, Object> envelope) {
        Instant now = clock.instant();
        Map<String, Object> headers = new LinkedHashMap<>();
        headers.put("correlationId", CorrelationIdFilter.current());
        outbox.save(new OutboxEvent((String) envelope.get("eventId"), auditTenant(tenantId), aggregateType,
                aggregateId == null ? "none" : truncate(aggregateId, 128), 0, eventType, (short) 1, json.write(envelope),
                json.write(headers), now));
    }

    /** The audit trail records platform-scope events without a tenant. */
    private static String auditTenant(String tenantId) {
        return tenantId == null || TenantGatewayConfig.PLATFORM_TENANT.equals(tenantId) ? null : tenantId;
    }

    private static String truncate(String s, int max) {
        return s == null || s.length() <= max ? s : s.substring(0, max);
    }
}
