package com.rollingstone.scm.carrier.config;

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
    OpenAPI carrierOpenApi() {
        return new OpenAPI()
                .info(new Info().title("Rollingstone SCM - Carrier Master API").version("v1")
                        .description("Governed carrier data per tenant: carriers with sites, contacts, fleet and integration "
                                + "profiles; services and their limits; transport zones, lanes, carrier lanes and capacity; "
                                + "contracts with rate cards, accessorial rates and fuel surcharges; insurance and compliance "
                                + "documents that decide a carrier's qualification; carrier profile, readiness, shipping options "
                                + "(rate shopping), zone lookup, expiring compliance and validation for other services. Requires "
                                + "a Keycloak access token whose aud contains scm-carrier-master-service. Platform users choose a tenant with X-Tenant-Id."))
                .components(new Components().addSecuritySchemes("bearer-jwt",
                        new SecurityScheme().type(SecurityScheme.Type.HTTP).scheme("bearer").bearerFormat("JWT")))
                .addSecurityItem(new SecurityRequirement().addList("bearer-jwt"));
    }
}
