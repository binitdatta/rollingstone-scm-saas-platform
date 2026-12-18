package com.rollingstone.scm.purchaseorder.config;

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
    OpenAPI purchaseOrderOpenApi() {
        return new OpenAPI()
                .info(new Info().title("Rollingstone SCM - Purchase Order API").version("v1")
                        .description("Purchase orders per tenant: order types (governed setup), orders with lines, delivery schedules, "
                                + "charges and taxes; submit, approval in amount tiers (four eyes), issue to the supplier with an immutable "
                                + "revision, supplier acknowledgments, changes as new revisions, line cancellations, holds, receipts with "
                                + "tolerances and discrepancies, close. Requires a Keycloak access token whose aud contains "
                                + "scm-purchase-order-service. Creating orders and recording receipts require an Idempotency-Key header."))
                .components(new Components().addSecuritySchemes("bearer-jwt",
                        new SecurityScheme().type(SecurityScheme.Type.HTTP).scheme("bearer").bearerFormat("JWT")))
                .addSecurityItem(new SecurityRequirement().addList("bearer-jwt"));
    }
}
