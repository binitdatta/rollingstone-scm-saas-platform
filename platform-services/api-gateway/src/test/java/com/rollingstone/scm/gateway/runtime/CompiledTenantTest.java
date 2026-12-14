package com.rollingstone.scm.gateway.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.rollingstone.scm.gateway.model.TenantGatewayConfig;

class CompiledTenantTest {

    static final String ACME = "7c9e6679-7425-40de-944b-e07fc1f90ae7";
    static final String ISS = "http://localhost:8080/realms/rollingstone-scm";

    static Snapshot snapshot(List<Snapshot.NetworkRule> rules) {
        Snapshot.Route tenants = new Snapshot.Route(101, "platform-tenants", 1, "platform-management", "/api/platform/v1/tenants/**",
                null, 10, "JWT", false, 2L, List.of("GET"), List.of(), List.of(new Snapshot.Filter("REWRITE_PATH",
                Map.of("regexp", "/api/platform/(?<segment>.*)", "replacement", "/api/${segment}"))));
        Snapshot.Route write = new Snapshot.Route(104, "audit-write", 2, "audit", "/api/audit/v1/audit-events",
                "*.acme.example", 40, "JWT", false, null, List.of("POST"), List.of("scm.audit.write"), List.of());
        return new Snapshot(Snapshot.FORMAT, ACME, "ACME", List.of(new Snapshot.Issuer(2, ISS, "scm-api-gateway")),
                List.of(new Snapshot.RateLimit(2, "STANDARD", "CLIENT", 20, 40)), List.of(write, tenants),
                List.of(new Snapshot.Consumer(2, 2, "scm-gateway-acme-app", "ERP", "EXTERNAL_SYSTEM",
                        List.of(new Snapshot.Grant(101, null), new Snapshot.Grant(104, Instant.parse("2026-01-01T00:00:00Z"))))),
                rules, List.of(new Snapshot.Cors("http://localhost:4200", List.of("GET"), List.of("Authorization"), false, 600)));
    }

    static CompiledTenant compile(List<Snapshot.NetworkRule> rules) {
        return new RouteCompiler(null).compile(TenantGatewayConfig.Status.ACTIVE, 1, snapshot(rules));
    }

    @Test
    void routesAreOrderedAndMatchMethodPathAndHost() {
        CompiledTenant t = compile(List.of());
        assertThat(t.routes()).extracting(r -> r.route().code()).containsExactly("platform-tenants", "audit-write");
        CompiledTenant.CompiledRoute tenants = t.routes().get(0);
        assertThat(tenants.pathMatches("/api/platform/v1/tenants/abc")).isTrue();
        assertThat(tenants.pathMatches("/api/platform/v1/modules")).isFalse();
        assertThat(tenants.methodAllowed("GET")).isTrue();
        assertThat(tenants.methodAllowed("DELETE")).isFalse();
        CompiledTenant.CompiledRoute write = t.routes().get(1);
        assertThat(write.hostMatches("api.acme.example")).isTrue();
        assertThat(write.hostMatches("acme.example.evil.com")).isFalse();
        assertThat(write.hostMatches("localhost")).isFalse();
    }

    @Test
    void issuerMustMatchWithTheTenantsAudience() {
        CompiledTenant t = compile(List.of());
        assertThat(t.trustedIssuer(ISS, List.of("scm-api-gateway", "scm-audit-service"))).isPresent();
        assertThat(t.trustedIssuer(ISS, List.of("scm-platform-service"))).isEmpty();
        assertThat(t.trustedIssuer("https://evil.example/realms/x", List.of("scm-api-gateway"))).isEmpty();
    }

    @Test
    void consumersNeedTheRightIssuerAndAnUnexpiredGrant() {
        CompiledTenant t = compile(List.of());
        Snapshot.Consumer c = t.consumer(2, "scm-gateway-acme-app").orElseThrow();
        assertThat(t.consumer(1, "scm-gateway-acme-app")).isEmpty();
        assertThat(t.consumer(2, "someone-else")).isEmpty();
        Instant now = Instant.parse("2026-12-13T00:00:00Z");
        assertThat(CompiledTenant.granted(c, 101, now)).isTrue();
        assertThat(CompiledTenant.granted(c, 104, now)).as("expired grant").isFalse();
        assertThat(CompiledTenant.granted(c, 999, now)).isFalse();
    }

    @Test
    void networkRulesFirstMatchByPriorityAndAllowListsDenyTheRest() {
        assertThat(compile(List.of()).networkAllows(2L, "203.0.113.9")).as("no rules = open").isTrue();

        CompiledTenant allowList = compile(List.of(new Snapshot.NetworkRule(1, null, "10.0.0.0/8", "ALLOW", 10)));
        assertThat(allowList.networkAllows(2L, "10.1.2.3")).isTrue();
        assertThat(allowList.networkAllows(2L, "203.0.113.9")).as("allow-list").isFalse();

        CompiledTenant layered = compile(List.of(
                new Snapshot.NetworkRule(1, null, "10.0.0.0/8", "ALLOW", 10),
                new Snapshot.NetworkRule(2, null, "10.66.0.0/16", "DENY", 100)));
        assertThat(layered.networkAllows(2L, "10.66.1.1")).as("higher priority deny wins").isFalse();
        assertThat(layered.networkAllows(2L, "10.1.1.1")).isTrue();

        CompiledTenant perConsumer = compile(List.of(new Snapshot.NetworkRule(1, 3L, "127.0.0.0/8", "DENY", 100)));
        assertThat(perConsumer.networkAllows(3L, "127.0.0.1")).isFalse();
        assertThat(perConsumer.networkAllows(2L, "127.0.0.1")).as("rule of another consumer").isTrue();
    }

    @Test
    void corsOriginsAreExact() {
        CompiledTenant t = compile(List.of());
        assertThat(t.corsOriginAllowed("http://localhost:4200")).isTrue();
        assertThat(t.corsOriginAllowed("http://localhost:4201")).isFalse();
    }
}
