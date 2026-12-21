package com.rollingstone.scm.ordermanagement;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Order management service: customer orders taken through sales channels, stock reserved for them in inventory-service
 * through a command log (what cannot be reserved is backordered), holds, cancellations, and fulfillment orders
 * released per facility to warehouse-outbound-service, which reports picks, short picks and shipments back over Kafka.
 * Owns scm_order_management_db.
 */
@SpringBootApplication
@EnableScheduling
@ConfigurationPropertiesScan
@EnableJpaRepositories(considerNestedRepositories = true)
public class OrderManagementApplication {

    public static void main(String[] args) {
        SpringApplication.run(OrderManagementApplication.class, args);
    }
}
