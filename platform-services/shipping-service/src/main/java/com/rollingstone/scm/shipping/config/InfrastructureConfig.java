package com.rollingstone.scm.shipping.config;

import java.time.Clock;

import org.flywaydb.core.Flyway;
import org.springframework.boot.flyway.autoconfigure.FlywayMigrationStrategy;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;

@Configuration
public class InfrastructureConfig {

    /** The transportation database this service also owns (same MySQL server); its entities name it as their catalog. */
    public static final String TRANSPORT_SCHEMA = "scm_transportation_execution_db";

    /** Two databases, one service: transportation first (classpath:db/transport, its own flyway_schema_history), then scm_shipping_db. */
    @Bean
    FlywayMigrationStrategy transportThenShipping() {
        return main -> {
            Flyway.configure(main.getConfiguration().getClassLoader())
                    .dataSource(main.getConfiguration().getDataSource())
                    .schemas(TRANSPORT_SCHEMA)
                    .defaultSchema(TRANSPORT_SCHEMA)
                    .locations("classpath:db/transport")
                    .validateMigrationNaming(true)
                    .load()
                    .migrate();
            main.migrate();
        };
    }

    /** Injected everywhere time matters, so tests can control "now". Always UTC. */
    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    @Bean
    OpenAPI shippingOpenApi() {
        return new OpenAPI()
                .info(new Info().title("Rollingstone SCM - Shipping API").version("v1")
                        .description("Shipping per tenant: the outbound orders warehouse-outbound-service stages (Kafka) become "
                                + "shipments with one package per tote; packages are weighed, a parcel carrier service is chosen from "
                                + "carrier-master-service, the shipment is booked and labelled by a built-in carrier simulator, put on the "
                                + "carrier's open manifest and shipped when a supervisor closes the manifest. Heavy shipments go by truck instead: loads are "
                                + "planned, priced from the carriers' contracts, offered, loaded, followed to the signed delivery and checked against "
                                + "the carrier's invoice. What happens is published on "
                                + "scm.shipping.events.v1; warehouse-outbound follows it and tells order management. Requires a Keycloak "
                                + "access token whose aud contains scm-shipping-service."))
                .components(new Components().addSecuritySchemes("bearer-jwt",
                        new SecurityScheme().type(SecurityScheme.Type.HTTP).scheme("bearer").bearerFormat("JWT")))
                .addSecurityItem(new SecurityRequirement().addList("bearer-jwt"));
    }
}
