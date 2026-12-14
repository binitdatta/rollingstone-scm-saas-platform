package com.rollingstone.scm.gateway.config;

import java.time.Clock;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;

@Configuration
public class InfrastructureConfig {

    /** Injected everywhere time matters, so tests can control "now". Always UTC. */
    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    @Bean
    OpenAPI gatewayOpenApi() {
        return new OpenAPI()
                .info(new Info().title("Rollingstone SCM - API Gateway management API").version("v1")
                        .description("Per-tenant gateway configuration: trusted issuers, routes, API consumers and grants, "
                                + "rate limits, network rules and CORS; revisions with four-eyes approval; upstream "
                                + "registry; runtime state. Requires a Keycloak access token whose aud contains "
                                + "scm-api-gateway. Proxied traffic (/api/**) is not described here."))
                .components(new Components().addSecuritySchemes("bearer-jwt",
                        new SecurityScheme().type(SecurityScheme.Type.HTTP).scheme("bearer").bearerFormat("JWT")))
                .addSecurityItem(new SecurityRequirement().addList("bearer-jwt"));
    }
}
