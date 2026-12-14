package com.rollingstone.scm.enterprise.config;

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
    OpenAPI enterpriseOpenApi() {
        return new OpenAPI()
                .info(new Info().title("Rollingstone SCM - Reference Data API").version("v1")
                        .description("Governed enterprise data per tenant: countries, subdivisions, currencies, exchange rates, "
                                + "units of measure and conversions, business calendars, reason codes, payment terms, "
                                + "incoterms, tax classifications, languages, document types; conversions and calendar "
                                + "arithmetic; reference validation for other services. Requires a Keycloak access token "
                                + "whose aud contains scm-enterprise-service. Platform users choose a tenant with X-Tenant-Id."))
                .components(new Components().addSecuritySchemes("bearer-jwt",
                        new SecurityScheme().type(SecurityScheme.Type.HTTP).scheme("bearer").bearerFormat("JWT")))
                .addSecurityItem(new SecurityRequirement().addList("bearer-jwt"));
    }
}
