package com.rollingstone.scm.item.config;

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
    OpenAPI itemOpenApi() {
        return new OpenAPI()
                .info(new Info().title("Rollingstone SCM - Item Master API").version("v1")
                        .description("Governed item data per tenant: merchandise hierarchy, brands, products, items (SKUs) with packaging "
                                + "levels, barcodes, variant attributes, substitutes and kits; handling, temperature and hazmat profiles; "
                                + "facility settings, documents, trade classification and assortments; barcode scan, unit conversion, "
                                + "kit explosion and item validation for other services. Requires a Keycloak access token "
                                + "whose aud contains scm-item-service. Platform users choose a tenant with X-Tenant-Id."))
                .components(new Components().addSecuritySchemes("bearer-jwt",
                        new SecurityScheme().type(SecurityScheme.Type.HTTP).scheme("bearer").bearerFormat("JWT")))
                .addSecurityItem(new SecurityRequirement().addList("bearer-jwt"));
    }
}
