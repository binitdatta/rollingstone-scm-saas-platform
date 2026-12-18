package com.rollingstone.scm.inventory.engine;

import java.time.Clock;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.rollingstone.scm.inventory.common.security.Actor;
import com.rollingstone.scm.inventory.config.ScmInventoryProperties;
import com.rollingstone.scm.inventory.stock.Allocation;
import com.rollingstone.scm.inventory.stock.InventoryHold;

/**
 * Releases allocations and holds whose expiresAt has passed, as the service itself (actor inventory-service).
 * Each one in its own transaction in its own tenant, so one failure does not stop the rest; a failed one is retried
 * on the next run.
 */
@Component
public class ExpiryJob {

    private static final Logger log = LoggerFactory.getLogger(ExpiryJob.class);
    private static final List<Allocation.Status> OPEN_ALLOCATIONS = List.of(Allocation.Status.ALLOCATED, Allocation.Status.PARTIALLY_ALLOCATED,
            Allocation.Status.PARTIALLY_CONSUMED);
    private static final List<InventoryHold.Status> OPEN_HOLDS = List.of(InventoryHold.Status.ACTIVE, InventoryHold.Status.PARTIALLY_RELEASED);

    private final ScmInventoryProperties properties;
    private final CommandRunner runner;
    private final AllocationService allocationService;
    private final QualityService quality;
    private final Allocation.Repository allocations;
    private final InventoryHold.Repository holds;
    private final Clock clock;

    public ExpiryJob(ScmInventoryProperties properties, CommandRunner runner, AllocationService allocationService, QualityService quality,
                     Allocation.Repository allocations, InventoryHold.Repository holds, Clock clock) {
        this.properties = properties;
        this.runner = runner;
        this.allocationService = allocationService;
        this.quality = quality;
        this.allocations = allocations;
        this.holds = holds;
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${scm.engine.expiry-interval:PT60S}", initialDelayString = "PT30S")
    public void run() {
        if (!properties.engine().expiryEnabled()) {
            return;
        }
        int batch = properties.engine().batchSize();
        for (Allocation a : allocations.expired(OPEN_ALLOCATIONS, clock.instant(), PageRequest.of(0, batch))) {
            try {
                runner.system(a.getTenantId(), a.getAllocationKey(), ctx -> {
                    Allocation fresh = allocations.findById(a.getId()).orElseThrow();
                    if (fresh.getStatus().open()) {
                        allocationService.release(ctx, fresh, null, "EXPIRED", Allocation.Status.EXPIRED);
                    }
                    return null;
                });
                log.info("Allocation {} expired and was released (tenant {})", a.getAllocationKey(), a.getTenantId());
            } catch (RuntimeException e) {
                log.warn("Could not expire allocation {}: {}", a.getAllocationKey(), e.getMessage());
            }
        }
        for (InventoryHold h : holds.expired(OPEN_HOLDS, clock.instant(), PageRequest.of(0, batch))) {
            try {
                runner.system(h.getTenantId(), h.getHoldNumber(), ctx -> {
                    InventoryHold fresh = holds.findById(h.getId()).orElseThrow();
                    if (fresh.getStatus() != InventoryHold.Status.RELEASED) {
                        quality.releaseHold(ctx, fresh, null, "EXPIRED", Actor.SYSTEM, Map.of("expired", true));
                    }
                    return null;
                });
                log.info("Hold {} expired and was released (tenant {})", h.getHoldNumber(), h.getTenantId());
            } catch (RuntimeException e) {
                log.warn("Could not expire hold {}: {}", h.getHoldNumber(), e.getMessage());
            }
        }
    }
}
