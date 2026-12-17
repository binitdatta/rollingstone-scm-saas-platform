package com.rollingstone.scm.store.config;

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
    OpenAPI storeOpenApi() {
        return new OpenAPI()
                .info(new Info().title("Rollingstone SCM - Store Master API").version("v1")
                        .description("Governed store data per tenant: stores on their enterprise facilities with formats and "
                                + "clusters; departments, storage areas and shelves; opening, fulfillment and receiving hours "
                                + "with calendar exceptions; receiving limits, supply sources and delivery schedules; "
                                + "assortments, item stock levels and shelf placements; fulfillment capabilities, pickup and "
                                + "service regions; contacts and POS codes. Store profile, hours, readiness, delivery slots, "
                                + "replenishment, item locations, fulfillment-store lookup, POS resolution and validation for "
                                + "other services. Requires a Keycloak access token whose aud contains scm-store-master-service. "
                                + "Platform users choose a tenant with X-Tenant-Id."))
                .components(new Components().addSecuritySchemes("bearer-jwt",
                        new SecurityScheme().type(SecurityScheme.Type.HTTP).scheme("bearer").bearerFormat("JWT")))
                .addSecurityItem(new SecurityRequirement().addList("bearer-jwt"));
    }
}
