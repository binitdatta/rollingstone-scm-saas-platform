package com.rollingstone.scm.supplier.config;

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
    OpenAPI supplierOpenApi() {
        return new OpenAPI()
                .info(new Info().title("Rollingstone SCM - Supplier Master API").version("v1")
                        .description("Governed supplier data per tenant: suppliers and categories, sites, addresses, contacts, "
                                + "qualification, certifications and risk assessments, contracts, payment terms, masked bank details, "
                                + "EDI / API integration, sourced items with lead times, lanes, capacity and contract prices; "
                                + "sourcing options for an item, price for a quantity, supplier validation for other services. Requires a Keycloak access token "
                                + "whose aud contains scm-supplier-service. Platform users choose a tenant with X-Tenant-Id."))
                .components(new Components().addSecuritySchemes("bearer-jwt",
                        new SecurityScheme().type(SecurityScheme.Type.HTTP).scheme("bearer").bearerFormat("JWT")))
                .addSecurityItem(new SecurityRequirement().addList("bearer-jwt"));
    }
}
