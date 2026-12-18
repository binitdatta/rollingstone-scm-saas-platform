package com.rollingstone.scm.inventory.config;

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
    OpenAPI inventoryOpenApi() {
        return new OpenAPI()
                .info(new Info().title("Rollingstone SCM - Inventory API").version("v1")
                        .description("Authoritative stock per tenant: balances by facility, owner, item, location, handling unit, lot and "
                                + "status; receipts, moves, allocations, issues, holds, status changes, adjustments with approval, cycle "
                                + "counts, recalls, snapshots and reconciliation - every change an immutable ledger transaction. "
                                + "Requires a Keycloak access token whose aud contains scm-inventory-service. Stock commands require an "
                                + "Idempotency-Key header."))
                .components(new Components().addSecuritySchemes("bearer-jwt",
                        new SecurityScheme().type(SecurityScheme.Type.HTTP).scheme("bearer").bearerFormat("JWT")))
                .addSecurityItem(new SecurityRequirement().addList("bearer-jwt"));
    }
}
