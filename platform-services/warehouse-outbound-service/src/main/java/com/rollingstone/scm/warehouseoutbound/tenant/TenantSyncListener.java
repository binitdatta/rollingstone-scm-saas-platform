package com.rollingstone.scm.warehouseoutbound.tenant;

import java.time.Clock;
import java.util.Set;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import tools.jackson.databind.JsonNode;

import com.rollingstone.scm.warehouseoutbound.common.json.JsonSupport;

/**
 * Keeps tenant_registry in step with platform-management-service (the owner of tenants), from
 * {@code scm.platform.events.v1}:
 * <ul>
 *   <li>ACTIVE -> ACTIVE: the first time, and on every return to ACTIVE, the platform template is applied in the
 *       same transaction (additive, so a resumed tenant keeps its own changes).</li>
 *   <li>SUSPENDED -> SUSPENDED (closed to the tenant's users, kept intact); DECOMMISSIONED -> OFFBOARDED.</li>
 *   <li>PENDING / PROVISIONING / FAILED: nothing yet - the tenant does not exist for the warehouse.</li>
 * </ul>
 * Events carry the platform's tenant version: an older one never overwrites a newer state (out-of-order delivery).
 * Exactly-once effect: inbox_event holds the ids of applied events, written in the same transaction.
 */
@Component
@ConditionalOnProperty(name = "scm.tenant-sync.enabled", havingValue = "true", matchIfMissing = true)
public class TenantSyncListener {

    static final String CONSUMER = "warehouse-outbound-tenant-sync";
    private static final Logger log = LoggerFactory.getLogger(TenantSyncListener.class);
    private static final Set<String> TENANT_EVENTS = Set.of("TenantCreated", "TenantUpdated", "TenantActivated",
            "TenantSuspended", "TenantResumed", "TenantDecommissioned", "TenantLifecycleCompleted");

    private final TenantRegistry.Repository registry;
    private final InboxEvent.Repository inbox;
    private final TemplateProvisioner provisioner;
    private final JsonSupport json;
    private final Clock clock;
    private final PickingTenantMirror mirror;

    public TenantSyncListener(TenantRegistry.Repository registry, InboxEvent.Repository inbox, TemplateProvisioner provisioner,
                              JsonSupport json, Clock clock, PickingTenantMirror mirror) {
        this.mirror = mirror;
        this.registry = registry;
        this.inbox = inbox;
        this.provisioner = provisioner;
        this.json = json;
        this.clock = clock;
    }

    @KafkaListener(id = "warehouse-outbound-tenant-sync", topics = "${scm.tenant-sync.topic:scm.platform.events.v1}")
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
        UUID eventId = uuid(text(e, "eventId"));
        if (type == null || eventId == null || !TENANT_EVENTS.contains(type) || !"Tenant".equals(text(e, "aggregateType"))) {
            return;
        }
        JsonNode payload = e.path("payload");
        String tenantId = text(payload, "tenantId");
        String code = text(payload, "tenantCode");
        String platformStatus = text(payload, "status");
        long version = e.path("aggregateVersion").asLong(0);
        if (tenantId == null || code == null || platformStatus == null || uuid(tenantId) == null || TenantRegistry.PLATFORM.equals(tenantId)) {
            return;
        }
        if (inbox.existsById(new InboxEvent.Key(tenantId, CONSUMER, eventId))) {
            return;
        }
        TenantRegistry.Status status = switch (platformStatus) {
            case "ACTIVE" -> TenantRegistry.Status.ACTIVE;
            case "SUSPENDED" -> TenantRegistry.Status.SUSPENDED;
            case "DECOMMISSIONED" -> TenantRegistry.Status.OFFBOARDED;
            default -> null;
        };
        TenantRegistry existing = registry.findById(tenantId).orElse(null);
        if (existing == null && status == null) {
            return; // not live yet; nothing to record (inbox rows need a registered tenant)
        }
        if (existing != null && version < existing.getSourceVersion()) {
            log.info("Ignoring stale {} for tenant {} (event version {} < known {})", type, code, version, existing.getSourceVersion());
            inbox.save(new InboxEvent(tenantId, CONSUMER, eventId, clock.instant()));
            return;
        }
        TenantRegistry.Status before = existing == null ? null : existing.getStatus();
        TenantRegistry.Status after = status == null ? before : status;
        if (existing == null) {
            registry.findByTenantCode(code).filter(t -> !t.getTenantId().equals(tenantId)).ifPresent(clash -> {
                throw new IllegalStateException("Tenant code " + code + " already belongs to tenant " + clash.getTenantId());
            });
            registry.saveAndFlush(new TenantRegistry(tenantId, code, after, version, clock.instant()));
        } else {
            existing.sync(code, after, version, clock.instant());
            registry.saveAndFlush(existing);
        }
        inbox.save(new InboxEvent(tenantId, CONSUMER, eventId, clock.instant()));
        mirror.syncAll();
        if (after == TenantRegistry.Status.ACTIVE && before != TenantRegistry.Status.ACTIVE) {
            provisioner.apply(tenantId, "tenant sync: " + type);
        }
        if (before != after) {
            log.info("Tenant {} warehouse outbound status {} -> {} ({})", code, before, after, type);
        }
    }

    private static String text(JsonNode node, String field) {
        JsonNode v = node.get(field);
        return v == null || v.isNull() ? null : v.asString();
    }

    private static UUID uuid(String s) {
        try {
            return s == null ? null : UUID.fromString(s);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
