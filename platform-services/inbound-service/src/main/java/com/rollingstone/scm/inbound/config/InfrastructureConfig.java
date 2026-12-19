package com.rollingstone.scm.inbound.config;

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

    /** Injected everywhere time matters, so tests can control "now". Always UTC. */
    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    /** The ASN database this service also owns (same MySQL server); its entities name it as their catalog. */
    public static final String ASN_SCHEMA = "scm_asn_db";

    /**
     * Two databases, one service: scm_asn_db is migrated first (classpath:db/asn, its own flyway_schema_history), then
     * scm_inbound_db (spring.flyway.*; its dev seed may write ASN rows too).
     */
    @Bean
    FlywayMigrationStrategy asnThenInbound() {
        return inbound -> {
            Flyway.configure(inbound.getConfiguration().getClassLoader())
                    .dataSource(inbound.getConfiguration().getDataSource())
                    .schemas(ASN_SCHEMA)
                    .defaultSchema(ASN_SCHEMA)
                    .locations("classpath:db/asn")
                    .validateMigrationNaming(true)
                    .load()
                    .migrate();
            inbound.migrate();
        };
    }

    @Bean
    OpenAPI inboundOpenApi() {
        return new OpenAPI()
                .info(new Info().title("Rollingstone SCM - Inbound API").version("v1")
                        .description("Receiving per tenant: inbound order types (governed setup), advance shipping notices checked "
                                + "against purchase orders, inbound orders from an ASN or a purchase order, receipts whose confirmation "
                                + "writes a command log sent to inventory-service and purchase-order-service (retried until confirmed), "
                                + "putaway tasks confirmed as inventory moves, discrepancies. Requires a Keycloak access token whose aud "
                                + "contains scm-inbound-service. Commands that create records require an Idempotency-Key header."))
                .components(new Components().addSecuritySchemes("bearer-jwt",
                        new SecurityScheme().type(SecurityScheme.Type.HTTP).scheme("bearer").bearerFormat("JWT")))
                .addSecurityItem(new SecurityRequirement().addList("bearer-jwt"));
    }
}
