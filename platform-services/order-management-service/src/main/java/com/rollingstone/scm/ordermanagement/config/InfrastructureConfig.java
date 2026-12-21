package com.rollingstone.scm.ordermanagement.config;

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
    OpenAPI orderManagementOpenApi() {
        return new OpenAPI()
                .info(new Info().title("Rollingstone SCM - Order Management API").version("v1")
                        .description("Customer orders per tenant: sales channels (governed setup), orders with lines, addresses and "
                                + "delivery groups taken through a channel, checked with customer-master, item, enterprise and reference "
                                + "data; placing an order writes a command log that reserves stock in inventory-service (retried until "
                                + "confirmed; what cannot be reserved is backordered), holds, cancellations, fulfillment orders released per "
                                + "facility, followed through warehouse-outbound (picks, short picks, shipments). Requires a Keycloak access token whose aud contains "
                                + "scm-order-management-service. Commands that create records require an Idempotency-Key header."))
                .components(new Components().addSecuritySchemes("bearer-jwt",
                        new SecurityScheme().type(SecurityScheme.Type.HTTP).scheme("bearer").bearerFormat("JWT")))
                .addSecurityItem(new SecurityRequirement().addList("bearer-jwt"));
    }
}
