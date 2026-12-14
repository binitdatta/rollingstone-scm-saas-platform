package com.rollingstone.scm.gateway.management;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.rollingstone.scm.gateway.runtime.InvalidGatewayConfigException.Violation;
import com.rollingstone.scm.gateway.runtime.Snapshot;

class WorkingCopyValidationTest {

    static final String T = "7c9e6679-7425-40de-944b-e07fc1f90ae7";

    static Snapshot.Route route(String code, String authMode, String path, Long policy, List<Snapshot.Filter> filters) {
        return new Snapshot.Route(1, code, 1, "platform-management", path, null, 10, authMode, false, policy, List.of(),
                List.of(), filters);
    }

    static Snapshot snapshot(List<Snapshot.Issuer> issuers, List<Snapshot.Route> routes, List<Snapshot.NetworkRule> rules) {
        return new Snapshot(Snapshot.FORMAT, T, "ACME", issuers, List.of(new Snapshot.RateLimit(2, "STANDARD", "CLIENT", 1, 1)),
                routes, List.of(new Snapshot.Consumer(1, 9, "app", "app", "SERVICE", List.of())), rules, List.of());
    }

    @Test
    void aValidConfigurationHasNoViolations() {
        Snapshot s = snapshot(List.of(new Snapshot.Issuer(9, "http://kc/realms/x", "scm-api-gateway")),
                List.of(route("ok", "JWT", "/api/platform/**", 2L, List.of(new Snapshot.Filter("RETRY", Map.of("retries", 2))))),
                List.of(new Snapshot.NetworkRule(1, null, "10.0.0.0/8", "ALLOW", 1)));
        assertThat(WorkingCopy.validate(T, s)).isEmpty();
    }

    @Test
    void reportsEveryProblemAtOnce() {
        Snapshot s = snapshot(List.of(), List.of(
                        route("bad-prefix", "JWT", "/bff/x/**", null, List.of()),
                        route("bad-session", "OAUTH2_SESSION", "/api/x/**", null, List.of()),
                        route("bad-policy", "JWT", "/api/x/**", 77L, List.of()),
                        route("bad-filters", "JWT", "/api/y/**", null, List.of(
                                new Snapshot.Filter("REWRITE_PATH", Map.of("regexp", "(", "replacement", "/x")),
                                new Snapshot.Filter("STRIP_PREFIX", Map.of("parts", 99)),
                                new Snapshot.Filter("REQUEST_SIZE", Map.of("maxSize", "1GB")),
                                new Snapshot.Filter("CIRCUIT_BREAKER", Map.of("id", "has space"))))),
                List.of(new Snapshot.NetworkRule(1, null, "not-a-cidr", "DENY", 1)));
        List<Violation> v = WorkingCopy.validate(T, s);
        assertThat(v).extracting(Violation::field).contains("issuers", "routes[bad-prefix].pathPattern",
                "routes[bad-session].pathPattern", "routes[bad-policy].rateLimitPolicy", "routes[bad-filters].filters[0]",
                "routes[bad-filters].filters[1]", "routes[bad-filters].filters[2]", "routes[bad-filters].filters[3]",
                "consumers[app]", "networkRules[1].cidr");
    }
}
