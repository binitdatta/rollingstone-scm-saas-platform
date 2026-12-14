package com.rollingstone.scm.gateway.tenantsync;

import java.time.Clock;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import tools.jackson.databind.JsonNode;

import com.rollingstone.scm.gateway.audit.AuditEvents;
import com.rollingstone.scm.gateway.common.json.JsonSupport;
import com.rollingstone.scm.gateway.model.ProcessedEvent;
import com.rollingstone.scm.gateway.model.TenantGatewayConfig;

/**
 * Keeps each tenant's gateway status in step with platform-management-service (the owner of tenants): a suspended or
 * decommissioned tenant is refused at the edge within seconds, without anyone touching the gateway. A tenant that
 * appears here for the first time is known but NOT onboarded - traffic needs a published revision.
 * Exactly-once effect: the event id is recorded in processed_event in the same transaction as the change.
 */
@Component
@ConditionalOnProperty(name = "scm.tenant-sync.enabled", havingValue = "true", matchIfMissing = true)
public class TenantSyncListener {

    static final String CONSUMER = "gateway-tenant-sync";
    private static final Logger log = LoggerFactory.getLogger(TenantSyncListener.class);
    private static final Set<String> TENANT_EVENTS = Set.of("TenantCreated", "TenantUpdated", "TenantActivated",
            "TenantSuspended", "TenantResumed", "TenantDecommissioned", "TenantLifecycleCompleted");

    private final TenantGatewayConfig.Repository tenants;
    private final ProcessedEvent.Repository processed;
    private final AuditEvents audit;
    private final JsonSupport json;
    private final Clock clock;

    public TenantSyncListener(TenantGatewayConfig.Repository tenants, ProcessedEvent.Repository processed, AuditEvents audit,
                              JsonSupport json, Clock clock) {
        this.tenants = tenants;
        this.processed = processed;
        this.audit = audit;
        this.json = json;
        this.clock = clock;
    }

    @KafkaListener(id = "gateway-tenant-sync", topics = "${scm.tenant-sync.topic:scm.platform.events.v1}")
    @Transactional
    public void onPlatformEvent(String value) {
        JsonNode e;
        try {
            e = json.read(value);
        } catch (RuntimeException bad) {
            log.warn("Ignoring a platform event that is not JSON");
            return;
        }
        String type = text(e, "eventType");
        String eventId = text(e, "eventId");
        if (type == null || eventId == null || !TENANT_EVENTS.contains(type) || !"Tenant".equals(text(e, "aggregateType"))) {
            return;
        }
        ProcessedEvent.Key key = new ProcessedEvent.Key(CONSUMER, eventId);
        if (processed.existsById(key)) {
            return;
        }
        apply(type, e.path("payload"));
        processed.save(new ProcessedEvent(key, clock.instant()));
    }

    void apply(String type, JsonNode payload) {
        String tenantId = text(payload, "tenantId");
        String code = text(payload, "tenantCode");
        String platformStatus = text(payload, "status");
        if (tenantId == null || code == null || platformStatus == null || !isUuid(tenantId)
                || TenantGatewayConfig.PLATFORM_TENANT.equals(tenantId)) {
            return;
        }
        TenantGatewayConfig.Status status = switch (platformStatus) {
            case "ACTIVE" -> TenantGatewayConfig.Status.ACTIVE;
            case "SUSPENDED" -> TenantGatewayConfig.Status.SUSPENDED;
            default -> TenantGatewayConfig.Status.DISABLED;
        };
        var existing = tenants.findById(tenantId);
        if (existing.isPresent() && existing.get().getStatus() == status && existing.get().getTenantCode().equals(code)) {
            return;
        }
        TenantGatewayConfig t = existing.orElseGet(() -> new TenantGatewayConfig(tenantId, code, status));
        String before = existing.map(x -> x.getStatus().name()).orElse(null);
        t.sync(code, status);
        tenants.save(t);
        audit.configuration(tenantId, "GatewayTenantStatusSynced", "gateway.tenant.sync", "Tenant", code,
                Map.of("platformEvent", type, "platformStatus", platformStatus, "gatewayStatus", status.name(),
                        "previousGatewayStatus", before == null ? "NEW" : before));
        log.info("Tenant {} gateway status {} -> {} ({})", code, before, status, type);
    }

    private static String text(JsonNode node, String field) {
        JsonNode v = node.get(field);
        return v == null || v.isNull() ? null : v.asString();
    }

    private static boolean isUuid(String s) {
        try {
            return UUID.fromString(s).toString().equalsIgnoreCase(s);
        } catch (IllegalArgumentException e) {
            return false;
        }
    }
}
