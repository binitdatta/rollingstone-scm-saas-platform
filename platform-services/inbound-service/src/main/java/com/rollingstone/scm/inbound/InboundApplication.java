package com.rollingstone.scm.inbound;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Inbound service: ASNs announced against live purchase orders, inbound orders, receipts with a command log to
 * inventory-service and purchase-order-service, putaway confirmed by inventory moves, and receiving discrepancies.
 * Owns scm_inbound_db and scm_asn_db (one connection, both schemas on the same MySQL server).
 */
@SpringBootApplication
@EnableScheduling
@ConfigurationPropertiesScan
@EnableJpaRepositories(considerNestedRepositories = true)
public class InboundApplication {

    public static void main(String[] args) {
        SpringApplication.run(InboundApplication.class, args);
    }
}
