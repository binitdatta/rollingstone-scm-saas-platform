package com.rollingstone.scm.gateway.runtime;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * The complete, self-contained gateway configuration of one tenant, as stored in gateway_config_revision.config_snapshot.
 * Only enabled items are included: what is in a published snapshot is exactly what the gateway enforces.
 * Upstream services are referenced by id and resolved live from the global registry.
 */
public record Snapshot(
        int format,
        String tenantId,
        String tenantCode,
        List<Issuer> issuers,
        List<RateLimit> rateLimits,
        List<Route> routes,
        List<Consumer> consumers,
        List<NetworkRule> networkRules,
        List<Cors> cors) {

    public static final int FORMAT = 1;

    public record Issuer(long id, String issuerUri, String audience) {
    }

    public record RateLimit(long id, String code, String keyStrategy, int requestsPerSecond, int burstCapacity) {
    }

    public record Route(long id, String code, long serviceId, String serviceCode, String pathPattern, String hostPattern,
                        int order, String authMode, boolean tokenRelay, Long rateLimitPolicyId, List<String> methods,
                        List<String> requiredScopes, List<Filter> filters) {
    }

    public record Filter(String type, Map<String, Object> config) {
    }

    public record Consumer(long id, long issuerId, String clientId, String name, String type, List<Grant> grants) {
    }

    public record Grant(long routeId, Instant expiresAt) {
    }

    public record NetworkRule(long id, Long consumerId, String cidr, String action, int priority) {
    }

    public record Cors(String origin, List<String> methods, List<String> headers, boolean allowCredentials, int maxAgeSeconds) {
    }
}
