package com.rollingstone.scm.gateway.config;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.springframework.cloud.circuitbreaker.resilience4j.Resilience4JCircuitBreakerFactory;
import org.springframework.cloud.circuitbreaker.resilience4j.Resilience4JConfigBuilder;
import org.springframework.cloud.client.circuitbreaker.Customizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientProviderBuilder;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.web.DefaultOAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizedClientRepository;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.servlet.function.RequestPredicates;
import org.springframework.web.servlet.function.RouterFunction;
import org.springframework.web.servlet.function.RouterFunctions;
import org.springframework.web.servlet.function.ServerResponse;

import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.timelimiter.TimeLimiterConfig;

import com.rollingstone.scm.gateway.runtime.CompiledTenant;
import com.rollingstone.scm.gateway.runtime.GatewayHandler;
import com.rollingstone.scm.gateway.runtime.RuntimeRegistry;
import com.rollingstone.scm.gateway.runtime.Snapshot;
import com.rollingstone.scm.gateway.model.TenantGatewayConfig;

/** Wires the dynamic gateway into Spring MVC: two router functions, CORS from published config, circuit breakers. */
@Configuration
public class GatewayRoutingConfig {

    /** Every method and path under /api/** and /bff/** goes through the gateway pipeline; nothing else does. */
    @Bean
    RouterFunction<ServerResponse> gatewayRoutes(GatewayHandler gateway) {
        return RouterFunctions.route()
                .route(RequestPredicates.path("/api/**"), gateway::bearer)
                .route(RequestPredicates.path("/bff/**"), gateway::session)
                .build();
    }

    /**
     * Browser preflights carry no token, so the tenant is unknown: an origin is answered if ANY active tenant lists it,
     * with the union of what those tenants allow. The real request is then checked against the token's own tenant.
     */
    @Bean
    CorsConfigurationSource gatewayCors(RuntimeRegistry registry) {
        return request -> {
            String origin = request.getHeader(HttpHeaders.ORIGIN);
            if (origin == null || !registry.anyTenantAllowsOrigin(origin)) {
                return null;
            }
            Set<String> methods = new LinkedHashSet<>();
            Set<String> headers = new LinkedHashSet<>();
            boolean credentials = false;
            long maxAge = Long.MAX_VALUE;
            for (CompiledTenant t : registry.all().values()) {
                if (!t.onboarded() || t.status() != TenantGatewayConfig.Status.ACTIVE) {
                    continue;
                }
                for (Snapshot.Cors c : t.snapshot().cors()) {
                    if (c.origin().equalsIgnoreCase(origin)) {
                        methods.addAll(c.methods());
                        headers.addAll(c.headers());
                        credentials |= c.allowCredentials();
                        maxAge = Math.min(maxAge, c.maxAgeSeconds());
                    }
                }
            }
            CorsConfiguration cfg = new CorsConfiguration();
            cfg.setAllowedOrigins(List.of(origin));
            cfg.setAllowedMethods(new ArrayList<>(methods));
            cfg.setAllowedHeaders(new ArrayList<>(headers));
            cfg.setExposedHeaders(List.of("X-Correlation-Id", "Retry-After", "ETag", "Location"));
            cfg.setAllowCredentials(credentials);
            cfg.setMaxAge(maxAge == Long.MAX_VALUE ? 600 : maxAge);
            return cfg;
        };
    }

    /** Refreshes expired access tokens of browser sessions before they are relayed on /bff/**. */
    @Bean
    OAuth2AuthorizedClientManager authorizedClientManager(ClientRegistrationRepository registrations,
                                                          OAuth2AuthorizedClientRepository authorizedClients) {
        DefaultOAuth2AuthorizedClientManager manager = new DefaultOAuth2AuthorizedClientManager(registrations, authorizedClients);
        manager.setAuthorizedClientProvider(OAuth2AuthorizedClientProviderBuilder.builder().authorizationCode().refreshToken().build());
        return manager;
    }

    /**
     * One circuit breaker per CIRCUIT_BREAKER filter id: opens when half of the last 10 calls (at least 4) failed to
     * reach the service, stays open 30 s, then lets 2 trial calls through. No time limiter: each upstream's own
     * response timeout (upstream_service.response_timeout_ms) already bounds every call.
     */
    @Bean
    Customizer<Resilience4JCircuitBreakerFactory> circuitBreakerDefaults() {
        return factory -> factory.configureDefault(id -> new Resilience4JConfigBuilder(id)
                .circuitBreakerConfig(CircuitBreakerConfig.custom()
                        .slidingWindowSize(10)
                        .minimumNumberOfCalls(4)
                        .failureRateThreshold(50)
                        .waitDurationInOpenState(Duration.ofSeconds(30))
                        .permittedNumberOfCallsInHalfOpenState(2)
                        .build())
                .timeLimiterConfig(TimeLimiterConfig.custom().timeoutDuration(Duration.ofMinutes(5)).build())
                .build());
    }
}
