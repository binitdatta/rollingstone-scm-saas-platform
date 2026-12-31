package com.rollingstone.scm.warehouseoutbound.config;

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

    /** The picking database this service also owns (same MySQL server); its entities name it as their catalog. */
    public static final String PICKING_SCHEMA = "scm_picking_db";
    /** The wave database, owned the same way. */
    public static final String WAVE_SCHEMA = "scm_wave_db";

    /** Injected everywhere time matters, so tests can control "now". Always UTC. */
    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    /**
     * Three databases, one service: scm_picking_db and scm_wave_db are migrated first (classpath:db/picking and db/wave,
     * each with its own flyway_schema_history), then scm_warehouse_outbound_order_db (spring.flyway.*; its dev seed writes picking rows too).
     */
    @Bean
    FlywayMigrationStrategy pickingThenOutbound() {
        return outbound -> {
            for (String[] db : new String[][] {{PICKING_SCHEMA, "classpath:db/picking"}, {WAVE_SCHEMA, "classpath:db/wave"}}) {
                Flyway.configure(outbound.getConfiguration().getClassLoader())
                        .dataSource(outbound.getConfiguration().getDataSource())
                        .schemas(db[0])
                        .defaultSchema(db[0])
                        .locations(db[1])
                        .validateMigrationNaming(true)
                        .load()
                        .migrate();
            }
            outbound.migrate();
        };
    }

    @Bean
    OpenAPI warehouseOutboundOpenApi() {
        return new OpenAPI()
                .info(new Info().title("Rollingstone SCM - Warehouse Outbound API").version("v1")
                        .description("Outbound execution per tenant: pick strategies (governed setup); outbound orders built from the "
                                + "fulfillment orders order-management-service releases (Kafka), holds, cancellations; release to picking "
                                + "builds a pick run with pick work per source location from what inventory-service reserved; pick "
                                + "confirmations into containers and short picks write a command log that issues or releases the stock in "
                                + "inventory (retried until confirmed); containers handed off to staging; a staged order "
                                + "goes to shipping-service (OutboundStaged) and is SHIPPED when it reports ShipmentShipped. What happens is published on scm.warehouse-outbound.events.v1 for order "
                                + "management. Requires a Keycloak access token whose aud contains scm-warehouse-outbound-service. "
                                + "Commands that create records require an Idempotency-Key header."))
                .components(new Components().addSecuritySchemes("bearer-jwt",
                        new SecurityScheme().type(SecurityScheme.Type.HTTP).scheme("bearer").bearerFormat("JWT")))
                .addSecurityItem(new SecurityRequirement().addList("bearer-jwt"));
    }
}
