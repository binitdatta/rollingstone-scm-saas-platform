package com.rollingstone.scm.gateway.management;

import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.cloud.circuitbreaker.resilience4j.Resilience4JCircuitBreakerFactory;
import org.springframework.stereotype.Component;

import com.rollingstone.scm.gateway.runtime.CompiledTenant;
import com.rollingstone.scm.gateway.runtime.RateLimiter;
import com.rollingstone.scm.gateway.runtime.RuntimeRegistry;
import com.rollingstone.scm.gateway.runtime.UpstreamRegistry;

/** What THIS gateway instance is enforcing right now (as opposed to what the database says should be live). */
@Component
public class RuntimeView {

    public record TenantRuntime(String tenantId, String tenantCode, String status, long revisionNo, boolean onboarded,
                                int routes, int consumers) {
    }

    public record UpstreamRuntime(long serviceId, String code, String target, boolean enabled) {
    }

    public record Breaker(String id, String state, float failureRate, int bufferedCalls, int failedCalls, long notPermittedCalls) {
    }

    public record Runtime(Instant lastRefresh, List<TenantRuntime> tenants, List<UpstreamRuntime> upstreams,
                          List<Breaker> circuitBreakers, int rateLimitBuckets, Map<String, RuntimeRegistry.LoadError> loadErrors) {
    }

    private final RuntimeRegistry registry;
    private final UpstreamRegistry upstreams;
    private final RateLimiter rateLimiter;
    private final ObjectProvider<Resilience4JCircuitBreakerFactory> breakers;
    private final TenantScope scope;

    public RuntimeView(RuntimeRegistry registry, UpstreamRegistry upstreams, RateLimiter rateLimiter,
                       ObjectProvider<Resilience4JCircuitBreakerFactory> breakers, TenantScope scope) {
        this.registry = registry;
        this.upstreams = upstreams;
        this.rateLimiter = rateLimiter;
        this.breakers = breakers;
        this.scope = scope;
    }

    public Runtime current() {
        List<TenantRuntime> tenants = registry.all().values().stream().filter(t -> scope.canSee(t.tenantId()))
                .sorted(Comparator.comparing(CompiledTenant::tenantCode))
                .map(t -> new TenantRuntime(t.tenantId(), t.tenantCode(), t.status().name(), t.revisionNo(), t.onboarded(),
                        t.routes().size(), t.onboarded() ? t.snapshot().consumers().size() : 0)).toList();
        boolean global = scope.global();
        List<UpstreamRuntime> ups = upstreams.all().values().stream().sorted(Comparator.comparing(UpstreamRegistry.Upstream::code))
                .map(u -> new UpstreamRuntime(u.serviceId(), u.code(), u.target().toString(), u.enabled())).toList();
        List<Breaker> cbs = List.of();
        Resilience4JCircuitBreakerFactory factory = breakers.getIfAvailable();
        if (factory != null) {
            cbs = factory.getCircuitBreakerRegistry().getAllCircuitBreakers().stream()
                    .sorted(Comparator.comparing(cb -> cb.getName()))
                    .map(cb -> new Breaker(cb.getName(), cb.getState().name(), cb.getMetrics().getFailureRate(),
                            cb.getMetrics().getNumberOfBufferedCalls(), cb.getMetrics().getNumberOfFailedCalls(),
                            cb.getMetrics().getNumberOfNotPermittedCalls())).toList();
        }
        return new Runtime(registry.lastRefresh(), tenants, ups, global ? cbs : List.of(), global ? rateLimiter.bucketCount() : 0,
                global ? registry.errors() : Map.of());
    }
}
