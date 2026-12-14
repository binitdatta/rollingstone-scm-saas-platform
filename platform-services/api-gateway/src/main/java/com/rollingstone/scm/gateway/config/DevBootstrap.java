package com.rollingstone.scm.gateway.config;

import java.time.Clock;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.annotation.Profile;
import org.springframework.context.event.EventListener;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import com.rollingstone.scm.gateway.audit.AuditEvents;
import com.rollingstone.scm.gateway.common.json.JsonSupport;
import com.rollingstone.scm.gateway.management.WorkingCopy;
import com.rollingstone.scm.gateway.model.ConfigRevision;
import com.rollingstone.scm.gateway.model.TenantGatewayConfig;

/**
 * Local profile only: the seeded tenants (PLATFORM, ACME, GLOBEX) get their seeded working copy published as
 * revision 1 on first start, so the demo routes work immediately. Real environments never skip the four-eyes flow;
 * this runs only while a seeded tenant has no revision at all.
 */
@Component
@Profile("local")
public class DevBootstrap {

    private static final Logger log = LoggerFactory.getLogger(DevBootstrap.class);
    private static final List<String> SEEDED = List.of(TenantGatewayConfig.PLATFORM_TENANT,
            "7c9e6679-7425-40de-944b-e07fc1f90ae7", "3f2b8e1a-5d4c-4b9a-8e7f-1a2b3c4d5e6f");

    private final TenantGatewayConfig.Repository tenants;
    private final ConfigRevision.Repository revisions;
    private final WorkingCopy workingCopy;
    private final AuditEvents audit;
    private final JsonSupport json;
    private final TransactionTemplate tx;
    private final Clock clock;

    public DevBootstrap(TenantGatewayConfig.Repository tenants, ConfigRevision.Repository revisions, WorkingCopy workingCopy,
                        AuditEvents audit, JsonSupport json, TransactionTemplate tx, Clock clock) {
        this.tenants = tenants;
        this.revisions = revisions;
        this.workingCopy = workingCopy;
        this.audit = audit;
        this.json = json;
        this.tx = tx;
        this.clock = clock;
    }

    @EventListener(ApplicationReadyEvent.class)
    @Order(1)
    public void publishSeededConfiguration() {
        for (String tenantId : SEEDED) {
            tx.executeWithoutResult(s -> tenants.findById(tenantId).ifPresent(t -> {
                if (t.getConfigRevision() != 0 || revisions.maxRevisionNo(tenantId) != 0) {
                    return;
                }
                ConfigRevision r = new ConfigRevision(tenantId, 1, json.write(workingCopy.snapshot(t)), "dev-seed (local profile)",
                        clock.instant());
                r.approve("dev-seed (local profile)");
                r.published(clock.instant());
                revisions.save(r);
                t.publish(1);
                tenants.save(t);
                audit.configuration(tenantId, "GatewayRevisionPublished", "gateway.revision.publish", "GatewayConfigRevision",
                        t.getTenantCode() + "#1", Map.of("revisionNo", 1, "source", "local dev seed"));
                log.info("Local profile: published the seeded gateway configuration of {} as revision 1", t.getTenantCode());
            }));
        }
    }
}
