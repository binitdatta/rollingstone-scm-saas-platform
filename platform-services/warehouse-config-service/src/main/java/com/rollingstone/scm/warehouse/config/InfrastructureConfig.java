package com.rollingstone.scm.warehouse.config;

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
    OpenAPI warehouseOpenApi() {
        return new OpenAPI()
                .info(new Info().title("Rollingstone SCM - Warehouse Configuration API").version("v1")
                        .description("Governed warehouse configuration per tenant: warehouses, zones, aisles, racks and locations with capacity, "
                                + "storage compatibility, dock doors, yard positions, equipment, work areas and packing stations, pick paths, "
                                + "putaway / allocation / picking / replenishment strategies, wave and label templates; warehouse layout, location "
                                + "by barcode, putaway candidates and effective strategies for other services. Requires a Keycloak access token "
                                + "whose aud contains scm-warehouse-config-service. Platform users choose a tenant with X-Tenant-Id."))
                .components(new Components().addSecuritySchemes("bearer-jwt",
                        new SecurityScheme().type(SecurityScheme.Type.HTTP).scheme("bearer").bearerFormat("JWT")))
                .addSecurityItem(new SecurityRequirement().addList("bearer-jwt"));
    }
}
