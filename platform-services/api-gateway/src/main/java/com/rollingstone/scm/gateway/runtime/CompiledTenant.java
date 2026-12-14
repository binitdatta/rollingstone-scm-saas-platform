package com.rollingstone.scm.gateway.runtime;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

import org.springframework.http.server.PathContainer;
import org.springframework.web.servlet.function.HandlerFunction;
import org.springframework.web.servlet.function.ServerResponse;
import org.springframework.web.util.pattern.PathPattern;

import com.rollingstone.scm.gateway.model.TenantGatewayConfig;

/** A tenant's published revision, compiled for fast matching. Immutable; replaced as a whole on every publish. */
public record CompiledTenant(String tenantId, String tenantCode, TenantGatewayConfig.Status status, long revisionNo,
                             Snapshot snapshot, List<CompiledRoute> routes, Map<Long, Snapshot.RateLimit> rateLimits,
                             List<CompiledRule> networkRules) {

    public record CompiledRoute(Snapshot.Route route, PathPattern pattern, Pattern host, HandlerFunction<ServerResponse> handler) {

        public boolean pathMatches(String path) {
            return pattern.matches(PathContainer.parsePath(path));
        }

        public boolean hostMatches(String requestHost) {
            return host == null || (requestHost != null && host.matcher(requestHost).matches());
        }

        public boolean methodAllowed(String method) {
            return route.methods().isEmpty() || route.methods().contains(method);
        }
    }

    public record CompiledRule(Snapshot.NetworkRule rule, Cidr cidr) {
    }

    public boolean onboarded() {
        return snapshot != null;
    }

    public Optional<Snapshot.Issuer> trustedIssuer(String issuer, List<String> audiences) {
        if (snapshot == null || issuer == null) {
            return Optional.empty();
        }
        return snapshot.issuers().stream()
                .filter(i -> i.issuerUri().equals(issuer) && audiences.contains(i.audience())).findFirst();
    }

    public Optional<Snapshot.Consumer> consumer(long issuerId, String clientId) {
        return snapshot.consumers().stream()
                .filter(c -> c.issuerId() == issuerId && c.clientId().equals(clientId)).findFirst();
    }

    public static boolean granted(Snapshot.Consumer consumer, long routeId, Instant now) {
        return consumer.grants().stream()
                .anyMatch(g -> g.routeId() == routeId && (g.expiresAt() == null || g.expiresAt().isAfter(now)));
    }

    /** Highest priority first, first match decides; with ALLOW rules and no match, the answer is deny. */
    public boolean networkAllows(Long consumerId, String clientIp) {
        boolean anyAllow = false;
        for (CompiledRule r : networkRules) {
            Long ruleConsumer = r.rule().consumerId();
            if (ruleConsumer != null && !ruleConsumer.equals(consumerId)) {
                continue;
            }
            boolean allow = "ALLOW".equals(r.rule().action());
            anyAllow |= allow;
            if (r.cidr().contains(clientIp)) {
                return allow;
            }
        }
        return !anyAllow;
    }

    public boolean corsOriginAllowed(String origin) {
        return snapshot.cors().stream().anyMatch(c -> c.origin().equalsIgnoreCase(origin));
    }
}
