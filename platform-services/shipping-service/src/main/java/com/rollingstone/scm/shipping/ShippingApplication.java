package com.rollingstone.scm.shipping;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Shipping service: the outbound orders warehouse-outbound-service stages become shipments (one package per handed-off
 * tote). Packages are weighed, a parcel carrier service is chosen from carrier-master-service, the shipment is booked
 * and labelled by a built-in carrier simulator, put on the carrier's open manifest, and shipped when the manifest
 * closes; warehouse-outbound hears of it and tells order management. Owns scm_shipping_db.
 */
@SpringBootApplication
@EnableScheduling
@ConfigurationPropertiesScan
@EnableJpaRepositories(considerNestedRepositories = true)
public class ShippingApplication {

    public static void main(String[] args) {
        SpringApplication.run(ShippingApplication.class, args);
    }
}
