package com.rollingstone.scm.customer.config;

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
    OpenAPI customerOpenApi() {
        return new OpenAPI()
                .info(new Info().title("Rollingstone SCM - Customer Master API").version("v1")
                        .description("Governed customer data per tenant: customers and groups, accounts with credit reviews and holds, "
                                + "addresses with ship-to / bill-to roles, contacts, channels, service levels, delivery windows, shipping, "
                                + "tax and return terms, consent and privacy requests, hierarchies, customer item references and documents; "
                                + "customer profile, order readiness, delivery promise, item cross-reference, consent check and "
                                + "validation for other services. Requires a Keycloak access token "
                                + "whose aud contains scm-customer-master-service. Platform users choose a tenant with X-Tenant-Id."))
                .components(new Components().addSecuritySchemes("bearer-jwt",
                        new SecurityScheme().type(SecurityScheme.Type.HTTP).scheme("bearer").bearerFormat("JWT")))
                .addSecurityItem(new SecurityRequirement().addList("bearer-jwt"));
    }
}
