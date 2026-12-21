package com.rollingstone.scm.warehouseoutbound;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Warehouse outbound service: the fulfillment orders order-management-service releases become outbound orders of one
 * facility, are released to picking (pick work per location, a pick line per reserved balance), picked into containers
 * (stock issued in inventory-service through a command log), reported short (reservation released, order management
 * backorders it) and handed off to staging. A staged order is announced (OutboundStaged) to shipping-service, which
 * ships it; its ShipmentShipped marks the order SHIPPED here and order management hears OutboundShipped.
 * Owns scm_warehouse_outbound_order_db and scm_picking_db (same MySQL server, one datasource, one transaction).
 */
@SpringBootApplication
@EnableScheduling
@ConfigurationPropertiesScan
@EnableJpaRepositories(considerNestedRepositories = true)
public class WarehouseOutboundApplication {

    public static void main(String[] args) {
        SpringApplication.run(WarehouseOutboundApplication.class, args);
    }
}
