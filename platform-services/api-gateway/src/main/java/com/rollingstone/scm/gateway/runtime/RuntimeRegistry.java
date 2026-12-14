package com.rollingstone.scm.gateway.runtime;

import java.time.Clock;
import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.annotation.Order;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.rollingstone.scm.gateway.common.json.JsonSupport;
import com.rollingstone.scm.gateway.model.ConfigRevision;
import com.rollingstone.scm.gateway.model.TenantGatewayConfig;
import com.rollingstone.scm.gateway.model.UpstreamService;

/**
 * What this gateway instance enforces right now. Every few seconds it reads tenant_gateway_config and the upstream
 * registry; a tenant whose live revision number changed gets its snapshot loaded and compiled. Requests always see one
 * complete, consistent revision per tenant (the map is swapped atomically), never a half-applied change.
 */
@Component
public class RuntimeRegistry {

    private static final Logger log = LoggerFactory.getLogger(RuntimeRegistry.class);

    public record LoadError(long revisionNo, String message, Instant at) {
    }

    private final TenantGatewayConfig.Repository tenants;
    private final ConfigRevision.Repository revisions;
    private final UpstreamService.Repository upstreamRows;
    private final UpstreamRegistry upstreams;
    private final RouteCompiler compiler;
    private final JsonSupport json;
    private final Clock clock;

    private volatile Map<String, CompiledTenant> byTenant = Map.of();
    private volatile Set<String> trustedIssuers = Set.of();
    private volatile Map<String, LoadError> errors = Map.of();
    private volatile Instant lastRefresh;

    public RuntimeRegistry(TenantGatewayConfig.Repository tenants, ConfigRevision.Repository revisions,
                           UpstreamService.Repository upstreamRows, UpstreamRegistry upstreams, RouteCompiler compiler,
                           JsonSupport json, Clock clock) {
        this.tenants = tenants;
        this.revisions = revisions;
        this.upstreamRows = upstreamRows;
        this.upstreams = upstreams;
        this.compiler = compiler;
        this.json = json;
        this.clock = clock;
    }

    @EventListener(ApplicationReadyEvent.class)
    @Order(10)
    public void onStartup() {
        refresh();
    }

    @Scheduled(fixedDelayString = "${scm.runtime.refresh-interval:5s}", initialDelayString = "${scm.runtime.refresh-interval:5s}")
    public void scheduledRefresh() {
        try {
            refresh();
        } catch (RuntimeException e) {
            // Database unavailable: keep serving the last good configuration.
            log.warn("Gateway configuration refresh failed; still enforcing the previous configuration: {}", e.getMessage());
        }
    }

    public synchronized void refresh() {
        upstreams.refresh(upstreamRows.findAll());
        Map<String, CompiledTenant> current = byTenant;
        Map<String, CompiledTenant> next = new HashMap<>();
        Map<String, LoadError> nextErrors = new LinkedHashMap<>();
        for (TenantGatewayConfig t : tenants.findAll()) {
            CompiledTenant existing = current.get(t.getTenantId());
            long live = t.getConfigRevision();
            if (live == 0) {
                next.put(t.getTenantId(), new CompiledTenant(t.getTenantId(), t.getTenantCode(), t.getStatus(), 0, null,
                        java.util.List.of(), Map.of(), java.util.List.of()));
                continue;
            }
            if (existing != null && existing.revisionNo() == live && existing.onboarded()) {
                next.put(t.getTenantId(), existing.status() == t.getStatus() ? existing
                        : withStatus(existing, t.getStatus()));
                continue;
            }
            try {
                ConfigRevision r = revisions.findByTenantIdAndRevisionNo(t.getTenantId(), live)
                        .orElseThrow(() -> new IllegalStateException("revision " + live + " does not exist"));
                Snapshot s = json.mapper().readValue(r.getConfigSnapshot(), Snapshot.class);
                next.put(t.getTenantId(), compiler.compile(t.getStatus(), live, s));
                log.info("Tenant {} now enforces gateway revision {}", t.getTenantCode(), live);
            } catch (RuntimeException e) {
                // Never fall open: keep the previous revision if there is one; otherwise the tenant stays not onboarded.
                log.error("Cannot load gateway revision {} of tenant {}: {}", live, t.getTenantCode(), e.getMessage());
                nextErrors.put(t.getTenantCode(), new LoadError(live, e.getMessage(), clock.instant()));
                if (existing != null) {
                    next.put(t.getTenantId(), withStatus(existing, t.getStatus()));
                }
            }
        }
        byTenant = Map.copyOf(next);
        trustedIssuers = next.values().stream().filter(CompiledTenant::onboarded)
                .flatMap(c -> c.snapshot().issuers().stream()).map(Snapshot.Issuer::issuerUri)
                .collect(Collectors.toUnmodifiableSet());
        errors = Map.copyOf(nextErrors);
        lastRefresh = clock.instant();
    }

    private static CompiledTenant withStatus(CompiledTenant c, TenantGatewayConfig.Status status) {
        return new CompiledTenant(c.tenantId(), c.tenantCode(), status, c.revisionNo(), c.snapshot(), c.routes(),
                c.rateLimits(), c.networkRules());
    }

    public CompiledTenant tenant(String tenantId) {
        return byTenant.get(tenantId);
    }

    public Map<String, CompiledTenant> all() {
        return byTenant;
    }

    /** Issuers some tenant trusts; tokens from any other issuer are rejected before their signature is even fetched. */
    public boolean isTrustedIssuer(String issuer) {
        return trustedIssuers.contains(issuer);
    }

    public boolean anyTenantAllowsOrigin(String origin) {
        return byTenant.values().stream().anyMatch(t -> t.onboarded() && t.status() == TenantGatewayConfig.Status.ACTIVE
                && t.corsOriginAllowed(origin));
    }

    public Map<String, LoadError> errors() {
        return errors;
    }

    public Instant lastRefresh() {
        return lastRefresh;
    }
}
