package com.rollingstone.scm.gateway.management;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import tools.jackson.core.type.TypeReference;

import com.rollingstone.scm.gateway.common.json.JsonSupport;
import com.rollingstone.scm.gateway.management.ManagementDtos.*;
import com.rollingstone.scm.gateway.model.ApiConsumer;
import com.rollingstone.scm.gateway.model.ConsumerRouteAccess;
import com.rollingstone.scm.gateway.model.CorsPolicy;
import com.rollingstone.scm.gateway.model.GatewayRoute;
import com.rollingstone.scm.gateway.model.NetworkAccessRule;
import com.rollingstone.scm.gateway.model.RateLimitPolicy;
import com.rollingstone.scm.gateway.model.TenantGatewayConfig;
import com.rollingstone.scm.gateway.model.TrustedIssuer;
import com.rollingstone.scm.gateway.model.UpstreamService;
import com.rollingstone.scm.gateway.runtime.Cidr;
import com.rollingstone.scm.gateway.runtime.InvalidGatewayConfigException;
import com.rollingstone.scm.gateway.runtime.InvalidGatewayConfigException.Violation;
import com.rollingstone.scm.gateway.runtime.RouteCompiler;
import com.rollingstone.scm.gateway.runtime.Snapshot;

/** Reads a tenant's working copy (the editable tables) as views, or as a validated snapshot for a new revision. */
@Component
public class WorkingCopy {

    private final TrustedIssuer.Repository issuers;
    private final RateLimitPolicy.Repository policies;
    private final GatewayRoute.Repository routes;
    private final ApiConsumer.Repository consumers;
    private final ConsumerRouteAccess.Repository grants;
    private final NetworkAccessRule.Repository networkRules;
    private final CorsPolicy.Repository cors;
    private final UpstreamService.Repository upstreams;
    private final JsonSupport json;

    public WorkingCopy(TrustedIssuer.Repository issuers, RateLimitPolicy.Repository policies, GatewayRoute.Repository routes,
                       ApiConsumer.Repository consumers, ConsumerRouteAccess.Repository grants,
                       NetworkAccessRule.Repository networkRules, CorsPolicy.Repository cors,
                       UpstreamService.Repository upstreams, JsonSupport json) {
        this.issuers = issuers;
        this.policies = policies;
        this.routes = routes;
        this.consumers = consumers;
        this.grants = grants;
        this.networkRules = networkRules;
        this.cors = cors;
        this.upstreams = upstreams;
        this.json = json;
    }

    @Transactional(readOnly = true)
    public TenantDetail detail(TenantSummary summary, Snapshot live) {
        String t = summary.tenantId();
        Map<Long, String> serviceCodes = upstreams.findAll().stream()
                .collect(Collectors.toMap(UpstreamService::getServiceId, UpstreamService::getServiceCode));
        List<RateLimitPolicy> policyRows = policies.findByTenantIdOrderByPolicyCodeAsc(t);
        Map<Long, String> policyCodes = policyRows.stream().collect(Collectors.toMap(RateLimitPolicy::getPolicyId, RateLimitPolicy::getPolicyCode));
        List<GatewayRoute> routeRows = routes.findByTenantIdOrderByRouteOrderAscRouteCodeAsc(t);
        Map<Long, String> routeCodes = routeRows.stream().collect(Collectors.toMap(GatewayRoute::getRouteId, GatewayRoute::getRouteCode));
        Map<Long, List<ConsumerRouteAccess>> grantsByConsumer = grants.findByIdTenantId(t).stream()
                .collect(Collectors.groupingBy(g -> g.getId().consumerId()));

        List<IssuerView> issuerViews = issuers.findByTenantIdOrderByIssuerIdAsc(t).stream()
                .map(i -> new IssuerView(i.getIssuerId(), i.getIssuerUri(), i.getAudience(), i.isEnabled())).toList();
        List<PolicyView> policyViews = policyRows.stream().map(p -> new PolicyView(p.getPolicyId(), p.getPolicyCode(),
                p.getKeyStrategy(), p.getRequestsPerSecond(), p.getBurstCapacity(), p.isEnabled())).toList();
        List<RouteView> routeViews = routeRows.stream().map(r -> new RouteView(r.getRouteId(), r.getRouteCode(),
                r.getServiceId(), serviceCodes.get(r.getServiceId()), r.getPathPattern(), r.getHostPattern(), r.getRouteOrder(),
                r.getAuthMode(), r.isTokenRelay(), r.getRateLimitPolicyId() == null ? null : policyCodes.get(r.getRateLimitPolicyId()),
                r.isEnabled(), r.getMethods().stream().map(Enum::name).sorted().toList(),
                r.getRequiredScopes().stream().sorted().toList(),
                r.getFilters().stream().map(f -> new FilterView(f.getFilterOrder(), f.getFilterType(), config(f.getFilterConfig()))).toList(),
                r.version(), r.getUpdatedAt())).toList();
        List<ConsumerView> consumerViews = consumers.findByTenantIdOrderByOauthClientIdAsc(t).stream().map(c -> new ConsumerView(
                c.getConsumerId(), c.getIssuerId(), c.getOauthClientId(), c.getConsumerName(), c.getConsumerType(), c.isEnabled(),
                c.getCredentialSecretRef(), grantsByConsumer.getOrDefault(c.getConsumerId(), List.of()).stream()
                        .sorted(Comparator.comparing(g -> g.getId().routeId()))
                        .map(g -> new GrantView(g.getId().routeId(), routeCodes.get(g.getId().routeId()), g.getGrantedAt(), g.getExpiresAt()))
                        .toList(), c.version())).toList();
        List<NetworkRuleView> ruleViews = networkRules.findByTenantIdOrderByPriorityDescRuleIdAsc(t).stream()
                .map(n -> new NetworkRuleView(n.getRuleId(), n.getConsumerId(), n.getCidr(), n.getAction(), n.getPriority(), n.isEnabled()))
                .toList();
        List<CorsView> corsViews = cors.findByTenantIdOrderByOriginUriAsc(t).stream().map(c -> new CorsView(c.getCorsPolicyId(),
                c.getOriginUri(), strings(c.getAllowedMethods()), strings(c.getAllowedHeaders()), c.isAllowCredentials(),
                c.getMaxAgeSeconds())).toList();
        boolean differs = live == null || !sameContent(snapshotUnchecked(t, summary.tenantCode()), live);
        return new TenantDetail(summary, differs, issuerViews, policyViews, routeViews, consumerViews, ruleViews, corsViews);
    }

    /** The working copy as a snapshot, after checking every rule. Throws with ALL violations found. */
    @Transactional(readOnly = true)
    public Snapshot snapshot(TenantGatewayConfig tenant) {
        Snapshot s = snapshotUnchecked(tenant.getTenantId(), tenant.getTenantCode());
        List<Violation> violations = validate(tenant.getTenantId(), s);
        if (!violations.isEmpty()) {
            throw new InvalidGatewayConfigException(violations);
        }
        return s;
    }

    Snapshot snapshotUnchecked(String t, String tenantCode) {
        Map<Long, UpstreamService> services = upstreams.findAll().stream()
                .collect(Collectors.toMap(UpstreamService::getServiceId, Function.identity()));
        List<Snapshot.Issuer> issuerList = issuers.findByTenantIdOrderByIssuerIdAsc(t).stream().filter(TrustedIssuer::isEnabled)
                .map(i -> new Snapshot.Issuer(i.getIssuerId(), i.getIssuerUri(), i.getAudience())).toList();
        List<Snapshot.RateLimit> limits = policies.findByTenantIdOrderByPolicyCodeAsc(t).stream().filter(RateLimitPolicy::isEnabled)
                .sorted(Comparator.comparing(RateLimitPolicy::getPolicyId))
                .map(p -> new Snapshot.RateLimit(p.getPolicyId(), p.getPolicyCode(), p.getKeyStrategy().name(),
                        p.getRequestsPerSecond(), p.getBurstCapacity())).toList();
        List<GatewayRoute> enabledRoutes = routes.findByTenantIdOrderByRouteOrderAscRouteCodeAsc(t).stream()
                .filter(GatewayRoute::isEnabled).sorted(Comparator.comparing(GatewayRoute::getRouteId)).toList();
        Set<Long> enabledRouteIds = enabledRoutes.stream().map(GatewayRoute::getRouteId).collect(Collectors.toSet());
        List<Snapshot.Route> routeList = enabledRoutes.stream().map(r -> new Snapshot.Route(r.getRouteId(), r.getRouteCode(),
                r.getServiceId(), services.containsKey(r.getServiceId()) ? services.get(r.getServiceId()).getServiceCode() : null,
                r.getPathPattern(), r.getHostPattern(), r.getRouteOrder(), r.getAuthMode().name(), r.isTokenRelay(),
                r.getRateLimitPolicyId(), r.getMethods().stream().map(Enum::name).sorted().toList(),
                r.getRequiredScopes().stream().sorted().toList(),
                r.getFilters().stream().map(f -> new Snapshot.Filter(f.getFilterType().name(), config(f.getFilterConfig()))).toList()))
                .toList();
        Map<Long, List<ConsumerRouteAccess>> grantsByConsumer = grants.findByIdTenantId(t).stream()
                .collect(Collectors.groupingBy(g -> g.getId().consumerId()));
        List<Snapshot.Consumer> consumerList = consumers.findByTenantIdOrderByOauthClientIdAsc(t).stream()
                .filter(ApiConsumer::isEnabled).sorted(Comparator.comparing(ApiConsumer::getConsumerId))
                .map(c -> new Snapshot.Consumer(c.getConsumerId(), c.getIssuerId(), c.getOauthClientId(), c.getConsumerName(),
                        c.getConsumerType().name(), grantsByConsumer.getOrDefault(c.getConsumerId(), List.of()).stream()
                        .filter(g -> enabledRouteIds.contains(g.getId().routeId()))
                        .sorted(Comparator.comparing(g -> g.getId().routeId()))
                        .map(g -> new Snapshot.Grant(g.getId().routeId(), g.getExpiresAt())).toList()))
                .toList();
        List<Snapshot.NetworkRule> rules = networkRules.findByTenantIdOrderByPriorityDescRuleIdAsc(t).stream()
                .filter(NetworkAccessRule::isEnabled)
                .map(n -> new Snapshot.NetworkRule(n.getRuleId(), n.getConsumerId(), n.getCidr(), n.getAction().name(), n.getPriority()))
                .toList();
        List<Snapshot.Cors> corsList = cors.findByTenantIdOrderByOriginUriAsc(t).stream()
                .map(c -> new Snapshot.Cors(c.getOriginUri(), strings(c.getAllowedMethods()), strings(c.getAllowedHeaders()),
                        c.isAllowCredentials(), c.getMaxAgeSeconds())).toList();
        return new Snapshot(Snapshot.FORMAT, t, tenantCode, issuerList, limits, routeList, consumerList, rules, corsList);
    }

    /** Every rule a revision must satisfy; the runtime compiler relies on these. */
    static List<Violation> validate(String tenantId, Snapshot s) {
        List<Violation> v = new ArrayList<>();
        Set<Long> issuerIds = s.issuers().stream().map(Snapshot.Issuer::id).collect(Collectors.toSet());
        Set<Long> limitIds = s.rateLimits().stream().map(Snapshot.RateLimit::id).collect(Collectors.toSet());
        if (!s.routes().isEmpty() && s.issuers().isEmpty()) {
            v.add(new Violation("issuers", "enabled routes need at least one enabled trusted issuer"));
        }
        for (Snapshot.Route r : s.routes()) {
            String f = "routes[" + r.code() + "]";
            if (r.serviceCode() == null) {
                v.add(new Violation(f + ".service", "upstream service " + r.serviceId() + " does not exist"));
            }
            String prefix = "JWT".equals(r.authMode()) ? "/api/" : "/bff/";
            if (r.pathPattern() == null || !r.pathPattern().startsWith(prefix)) {
                v.add(new Violation(f + ".pathPattern", r.authMode() + " routes must start with " + prefix));
            } else {
                try {
                    RouteCompiler.parsePath(r.pathPattern());
                } catch (RuntimeException e) {
                    v.add(new Violation(f + ".pathPattern", "not a valid path pattern: " + e.getMessage()));
                }
            }
            if (r.hostPattern() != null && !r.hostPattern().isBlank() && !RouteCompiler.HOST_PATTERN.matcher(r.hostPattern()).matches()) {
                v.add(new Violation(f + ".hostPattern", "must be a host name, optionally starting with '*.'"));
            }
            if (r.rateLimitPolicyId() != null && !limitIds.contains(r.rateLimitPolicyId())) {
                v.add(new Violation(f + ".rateLimitPolicy", "uses a rate limit policy that is disabled"));
            }
            for (int i = 0; i < r.filters().size(); i++) {
                try {
                    RouteCompiler.validateFilter(r.filters().get(i));
                } catch (RuntimeException e) {
                    v.add(new Violation(f + ".filters[" + i + "]", r.filters().get(i).type() + ": " + e.getMessage()));
                }
            }
        }
        for (Snapshot.Consumer c : s.consumers()) {
            if (!issuerIds.contains(c.issuerId())) {
                v.add(new Violation("consumers[" + c.clientId() + "]", "its trusted issuer " + c.issuerId() + " is disabled"));
            }
        }
        for (Snapshot.NetworkRule n : s.networkRules()) {
            try {
                Cidr.parse(n.cidr());
            } catch (IllegalArgumentException e) {
                v.add(new Violation("networkRules[" + n.id() + "].cidr", e.getMessage()));
            }
        }
        if (!Objects.equals(tenantId, s.tenantId())) {
            v.add(new Violation("tenantId", "snapshot belongs to another tenant"));
        }
        return v;
    }

    /** Same configuration content, ignoring nothing but object identity. */
    boolean sameContent(Snapshot a, Snapshot b) {
        return json.write(a).equals(json.write(b));
    }

    Map<String, Object> config(String text) {
        return json.mapper().readValue(text, new TypeReference<Map<String, Object>>() { });
    }

    List<String> strings(String text) {
        return json.mapper().readValue(text, new TypeReference<List<String>>() { });
    }
}
