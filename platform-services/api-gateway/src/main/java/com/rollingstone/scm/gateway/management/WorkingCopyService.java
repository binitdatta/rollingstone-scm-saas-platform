package com.rollingstone.scm.gateway.management;

import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.rollingstone.scm.gateway.audit.AuditEvents;
import com.rollingstone.scm.gateway.common.error.ApiException;
import com.rollingstone.scm.gateway.common.json.JsonSupport;
import com.rollingstone.scm.gateway.management.ManagementDtos.*;
import com.rollingstone.scm.gateway.model.ApiConsumer;
import com.rollingstone.scm.gateway.model.ConsumerRouteAccess;
import com.rollingstone.scm.gateway.model.CorsPolicy;
import com.rollingstone.scm.gateway.model.GatewayRoute;
import com.rollingstone.scm.gateway.model.NetworkAccessRule;
import com.rollingstone.scm.gateway.model.RateLimitPolicy;
import com.rollingstone.scm.gateway.model.RouteFilter;
import com.rollingstone.scm.gateway.model.TenantGatewayConfig;
import com.rollingstone.scm.gateway.model.TrustedIssuer;
import com.rollingstone.scm.gateway.model.UpstreamService;
import com.rollingstone.scm.gateway.runtime.Cidr;
import com.rollingstone.scm.gateway.runtime.RouteCompiler;
import com.rollingstone.scm.gateway.runtime.Snapshot;

/**
 * Edits to the working copy. Nothing here changes live traffic: a change only takes effect once it is part of a
 * revision that a second person approved and someone published. Every edit is audited in the same transaction.
 */
@Service
public class WorkingCopyService {

    private final TenantScope scope;
    private final TrustedIssuer.Repository issuers;
    private final RateLimitPolicy.Repository policies;
    private final GatewayRoute.Repository routes;
    private final ApiConsumer.Repository consumers;
    private final ConsumerRouteAccess.Repository grants;
    private final NetworkAccessRule.Repository networkRules;
    private final CorsPolicy.Repository cors;
    private final UpstreamService.Repository upstreams;
    private final AuditEvents audit;
    private final JsonSupport json;
    private final Clock clock;

    public WorkingCopyService(TenantScope scope, TrustedIssuer.Repository issuers, RateLimitPolicy.Repository policies,
                              GatewayRoute.Repository routes, ApiConsumer.Repository consumers,
                              ConsumerRouteAccess.Repository grants, NetworkAccessRule.Repository networkRules,
                              CorsPolicy.Repository cors, UpstreamService.Repository upstreams, AuditEvents audit,
                              JsonSupport json, Clock clock) {
        this.scope = scope;
        this.issuers = issuers;
        this.policies = policies;
        this.routes = routes;
        this.consumers = consumers;
        this.grants = grants;
        this.networkRules = networkRules;
        this.cors = cors;
        this.upstreams = upstreams;
        this.audit = audit;
        this.json = json;
        this.clock = clock;
    }

    // ---------------- trusted issuers ----------------

    @Transactional
    public long addIssuer(String tenantId, IssuerRequest req) {
        scope.requireForWrite(tenantId);
        if (issuers.existsByTenantIdAndIssuerUriAndAudience(tenantId, req.issuerUri(), req.audience())) {
            throw new ApiException.Conflict("ISSUER_EXISTS", "This issuer and audience are already trusted");
        }
        TrustedIssuer i = issuers.save(new TrustedIssuer(tenantId, req.issuerUri(), req.audience()));
        audit.configuration(tenantId, "GatewayTrustedIssuerAdded", "gateway.issuer.add", "TrustedIssuer",
                String.valueOf(i.getIssuerId()), Map.of("issuerUri", req.issuerUri(), "audience", req.audience()));
        return i.getIssuerId();
    }

    @Transactional
    public void setIssuerEnabled(String tenantId, long issuerId, boolean enabled) {
        scope.requireForWrite(tenantId);
        TrustedIssuer i = issuers.findByTenantIdAndIssuerId(tenantId, issuerId)
                .orElseThrow(() -> new ApiException.NotFound("Trusted issuer", issuerId));
        i.setEnabled(enabled);
        audit.configuration(tenantId, enabled ? "GatewayTrustedIssuerEnabled" : "GatewayTrustedIssuerDisabled",
                "gateway.issuer.update", "TrustedIssuer", String.valueOf(issuerId), Map.of("enabled", enabled));
    }

    // ---------------- rate limit policies ----------------

    /** @return true if created */
    @Transactional
    public boolean putPolicy(String tenantId, String code, PolicyRequest req) {
        scope.requireForWrite(tenantId);
        requireCode(code);
        var existing = policies.findByTenantIdAndPolicyCode(tenantId, code.toUpperCase());
        RateLimitPolicy p = existing.orElseGet(() -> new RateLimitPolicy(tenantId, code.toUpperCase(), req.keyStrategy(),
                req.requestsPerSecond(), req.burstCapacity()));
        p.update(req.keyStrategy(), req.requestsPerSecond(), req.burstCapacity(), req.enabled());
        policies.save(p);
        audit.configuration(tenantId, existing.isPresent() ? "GatewayRateLimitPolicyUpdated" : "GatewayRateLimitPolicyCreated",
                "gateway.rate-limit.put", "RateLimitPolicy", p.getPolicyCode(), Map.of("keyStrategy", req.keyStrategy().name(),
                        "requestsPerSecond", req.requestsPerSecond(), "burstCapacity", req.burstCapacity(), "enabled", req.enabled()));
        return existing.isEmpty();
    }

    // ---------------- routes ----------------

    /** Create or replace a route. expectedVersion (If-Match) is optional; when given it must match. */
    @Transactional
    public boolean putRoute(String tenantId, String routeCode, RouteRequest req, Long expectedVersion) {
        scope.requireForWrite(tenantId);
        requireCode(routeCode);
        UpstreamService service = upstreams.findByServiceCode(req.serviceCode())
                .orElseThrow(() -> new ApiException.BusinessRule("UNKNOWN_UPSTREAM", "No upstream service '" + req.serviceCode() + "'"));
        Long policyId = null;
        if (req.rateLimitPolicyCode() != null && !req.rateLimitPolicyCode().isBlank()) {
            policyId = policies.findByTenantIdAndPolicyCode(tenantId, req.rateLimitPolicyCode().toUpperCase())
                    .orElseThrow(() -> new ApiException.BusinessRule("UNKNOWN_RATE_LIMIT_POLICY",
                            "No rate limit policy '" + req.rateLimitPolicyCode() + "' in this tenant")).getPolicyId();
        }
        List<Snapshot.Filter> filters = req.filters() == null ? List.of()
                : req.filters().stream().map(f -> new Snapshot.Filter(f.type().name(), f.config())).toList();
        checkRouteShape(req, filters);

        var existing = routes.findByTenantIdAndRouteCode(tenantId, routeCode);
        if (existing.isPresent() && expectedVersion != null && existing.get().version() != expectedVersion) {
            throw new ApiException.PreconditionFailed("Route", expectedVersion, existing.get().version());
        }
        GatewayRoute route = existing.orElseGet(() -> new GatewayRoute(tenantId, service.getServiceId(), routeCode));
        Set<GatewayRoute.Method> methods = req.methods() == null ? Set.of() : new LinkedHashSet<>(req.methods());
        Set<String> scopes = req.requiredScopes() == null ? Set.of() : new LinkedHashSet<>(req.requiredScopes());
        route.update(service.getServiceId(), req.pathPattern(), blankToNull(req.hostPattern()), req.order(), req.authMode(),
                req.tokenRelay(), policyId, req.enabled(), methods, scopes);
        route.clearFilters();
        route = routes.saveAndFlush(route);
        List<RouteFilter> rows = new ArrayList<>();
        for (int i = 0; i < filters.size(); i++) {
            rows.add(new RouteFilter((i + 1) * 10, RouteFilter.Type.valueOf(filters.get(i).type()), json.write(filters.get(i).config())));
        }
        route.addFilters(rows);
        routes.saveAndFlush(route);
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("service", req.serviceCode());
        details.put("pathPattern", req.pathPattern());
        details.put("methods", methods.stream().map(Enum::name).toList());
        details.put("authMode", req.authMode().name());
        details.put("enabled", req.enabled());
        details.put("filters", filters.stream().map(Snapshot.Filter::type).toList());
        audit.configuration(tenantId, existing.isPresent() ? "GatewayRouteUpdated" : "GatewayRouteCreated", "gateway.route.put",
                "GatewayRoute", routeCode, details);
        return existing.isEmpty();
    }

    @Transactional
    public void deleteRoute(String tenantId, String routeCode) {
        scope.requireForWrite(tenantId);
        GatewayRoute route = routes.findByTenantIdAndRouteCode(tenantId, routeCode)
                .orElseThrow(() -> new ApiException.NotFound("Route", routeCode));
        List<ConsumerRouteAccess> routeGrants = grants.findByIdTenantId(tenantId).stream()
                .filter(g -> g.getId().routeId().equals(route.getRouteId())).toList();
        grants.deleteAll(routeGrants);
        grants.flush();
        routes.delete(route);
        audit.configuration(tenantId, "GatewayRouteDeleted", "gateway.route.delete", "GatewayRoute", routeCode,
                Map.of("grantsRemoved", routeGrants.size()));
    }

    // ---------------- consumers and grants ----------------

    @Transactional
    public long addConsumer(String tenantId, ConsumerRequest req) {
        scope.requireForWrite(tenantId);
        issuers.findByTenantIdAndIssuerId(tenantId, req.issuerId())
                .orElseThrow(() -> new ApiException.BusinessRule("UNKNOWN_ISSUER", "Issuer " + req.issuerId() + " is not trusted by this tenant"));
        if (consumers.existsByTenantIdAndIssuerIdAndOauthClientId(tenantId, req.issuerId(), req.clientId())) {
            throw new ApiException.Conflict("CONSUMER_EXISTS", "Client '" + req.clientId() + "' is already registered for this issuer");
        }
        ApiConsumer c = new ApiConsumer(tenantId, req.issuerId(), req.clientId(), req.name(), req.type(), blankToNull(req.credentialSecretRef()));
        c.update(req.name(), req.type(), blankToNull(req.credentialSecretRef()), req.enabled());
        c = consumers.save(c);
        audit.configuration(tenantId, "GatewayConsumerRegistered", "gateway.consumer.add", "ApiConsumer", req.clientId(),
                Map.of("type", req.type().name(), "issuerId", req.issuerId(), "enabled", req.enabled()));
        return c.getConsumerId();
    }

    @Transactional
    public void updateConsumer(String tenantId, long consumerId, ConsumerUpdateRequest req, Long expectedVersion) {
        scope.requireForWrite(tenantId);
        ApiConsumer c = consumers.findByTenantIdAndConsumerId(tenantId, consumerId)
                .orElseThrow(() -> new ApiException.NotFound("API consumer", consumerId));
        if (expectedVersion != null && c.version() != expectedVersion) {
            throw new ApiException.PreconditionFailed("API consumer", expectedVersion, c.version());
        }
        c.update(req.name(), req.type(), blankToNull(req.credentialSecretRef()), req.enabled());
        audit.configuration(tenantId, "GatewayConsumerUpdated", "gateway.consumer.update", "ApiConsumer", c.getOauthClientId(),
                Map.of("type", req.type().name(), "enabled", req.enabled()));
    }

    /** Replaces the consumer's grants with exactly the listed routes. */
    @Transactional
    public void replaceGrants(String tenantId, long consumerId, GrantsRequest req) {
        scope.requireForWrite(tenantId);
        ApiConsumer c = consumers.findByTenantIdAndConsumerId(tenantId, consumerId)
                .orElseThrow(() -> new ApiException.NotFound("API consumer", consumerId));
        Map<Long, ConsumerRouteAccess> wanted = new LinkedHashMap<>();
        for (GrantRequest g : req.grants()) {
            GatewayRoute r = routes.findByTenantIdAndRouteCode(tenantId, g.routeCode())
                    .orElseThrow(() -> new ApiException.BusinessRule("UNKNOWN_ROUTE", "No route '" + g.routeCode() + "' in this tenant"));
            if (g.expiresAt() != null && !g.expiresAt().isAfter(clock.instant())) {
                throw new ApiException.BusinessRule("GRANT_ALREADY_EXPIRED", "Grant for " + g.routeCode() + " expires in the past");
            }
            wanted.put(r.getRouteId(), new ConsumerRouteAccess(new ConsumerRouteAccess.Key(tenantId, consumerId, r.getRouteId()),
                    clock.instant(), g.expiresAt()));
        }
        List<ConsumerRouteAccess> current = grants.findByIdTenantIdAndIdConsumerId(tenantId, consumerId);
        grants.deleteAll(current);
        grants.flush();
        grants.saveAll(wanted.values());
        audit.configuration(tenantId, "GatewayConsumerGrantsReplaced", "gateway.consumer.grants", "ApiConsumer",
                c.getOauthClientId(), Map.of("routes", req.grants().stream().map(GrantRequest::routeCode).toList()));
    }

    // ---------------- network rules ----------------

    @Transactional
    public long addNetworkRule(String tenantId, NetworkRuleRequest req) {
        scope.requireForWrite(tenantId);
        try {
            Cidr.parse(req.cidr());
        } catch (IllegalArgumentException e) {
            throw new ApiException.BadRequest("INVALID_CIDR", e.getMessage());
        }
        if (req.consumerId() != null) {
            consumers.findByTenantIdAndConsumerId(tenantId, req.consumerId())
                    .orElseThrow(() -> new ApiException.BusinessRule("UNKNOWN_CONSUMER", "No consumer " + req.consumerId() + " in this tenant"));
        }
        NetworkAccessRule n = networkRules.save(new NetworkAccessRule(tenantId, req.consumerId(), req.cidr().trim(), req.action(), req.priority()));
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("cidr", req.cidr());
        d.put("action", req.action().name());
        d.put("priority", req.priority());
        d.put("consumerId", req.consumerId());
        audit.configuration(tenantId, "GatewayNetworkRuleAdded", "gateway.network-rule.add", "NetworkAccessRule",
                String.valueOf(n.getRuleId()), d);
        return n.getRuleId();
    }

    @Transactional
    public void deleteNetworkRule(String tenantId, long ruleId) {
        scope.requireForWrite(tenantId);
        NetworkAccessRule n = networkRules.findById(ruleId).filter(r -> r.getTenantId().equals(tenantId))
                .orElseThrow(() -> new ApiException.NotFound("Network rule", ruleId));
        networkRules.delete(n);
        audit.configuration(tenantId, "GatewayNetworkRuleDeleted", "gateway.network-rule.delete", "NetworkAccessRule",
                String.valueOf(ruleId), Map.of("cidr", n.getCidr(), "action", n.getAction().name()));
    }

    // ---------------- CORS ----------------

    @Transactional
    public long addCors(String tenantId, CorsRequest req) {
        scope.requireForWrite(tenantId);
        if (cors.findByTenantIdOrderByOriginUriAsc(tenantId).stream().anyMatch(c -> c.getOriginUri().equalsIgnoreCase(req.origin()))) {
            throw new ApiException.Conflict("CORS_ORIGIN_EXISTS", "Origin " + req.origin() + " is already listed");
        }
        CorsPolicy c = cors.save(new CorsPolicy(tenantId, req.origin(),
                json.write(req.methods().stream().map(Enum::name).distinct().toList()),
                json.write(req.headers().stream().distinct().toList()), req.allowCredentials(), req.maxAgeSeconds()));
        audit.configuration(tenantId, "GatewayCorsOriginAdded", "gateway.cors.add", "CorsPolicy", req.origin(),
                Map.of("methods", req.methods().stream().map(Enum::name).toList(), "allowCredentials", req.allowCredentials()));
        return c.getCorsPolicyId();
    }

    @Transactional
    public void deleteCors(String tenantId, long corsId) {
        scope.requireForWrite(tenantId);
        CorsPolicy c = cors.findById(corsId).filter(p -> p.getTenantId().equals(tenantId))
                .orElseThrow(() -> new ApiException.NotFound("CORS policy", corsId));
        cors.delete(c);
        audit.configuration(tenantId, "GatewayCorsOriginDeleted", "gateway.cors.delete", "CorsPolicy", c.getOriginUri(), Map.of());
    }

    // ---------------- helpers ----------------

    /** Immediate feedback on the shape of one route; the full cross-checks run when a revision is created. */
    private static void checkRouteShape(RouteRequest req, List<Snapshot.Filter> filters) {
        String prefix = req.authMode() == GatewayRoute.AuthMode.JWT ? "/api/" : "/bff/";
        if (!req.pathPattern().startsWith(prefix)) {
            throw new ApiException.BusinessRule("INVALID_ROUTE", req.authMode() + " routes must start with " + prefix);
        }
        try {
            RouteCompiler.parsePath(req.pathPattern());
        } catch (RuntimeException e) {
            throw new ApiException.BusinessRule("INVALID_ROUTE", "Not a valid path pattern: " + e.getMessage());
        }
        if (req.hostPattern() != null && !req.hostPattern().isBlank() && !RouteCompiler.HOST_PATTERN.matcher(req.hostPattern()).matches()) {
            throw new ApiException.BusinessRule("INVALID_ROUTE", "hostPattern must be a host name, optionally starting with '*.'");
        }
        for (Snapshot.Filter f : filters) {
            try {
                RouteCompiler.validateFilter(f);
            } catch (RuntimeException e) {
                throw new ApiException.BusinessRule("INVALID_FILTER", f.type() + ": " + e.getMessage());
            }
        }
    }

    private static void requireCode(String code) {
        if (code == null || !code.toLowerCase().matches(ManagementDtos.CODE)) {
            throw new ApiException.BadRequest("INVALID_CODE", "Codes are 3-64 characters: letters, digits and '-'");
        }
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    TenantGatewayConfig tenant(String tenantId) {
        return scope.require(tenantId);
    }
}
