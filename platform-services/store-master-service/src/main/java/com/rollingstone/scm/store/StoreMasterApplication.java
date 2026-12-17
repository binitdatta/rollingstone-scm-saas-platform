package com.rollingstone.scm.store;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.scheduling.annotation.EnableScheduling;

/** Store master data service: stores, their layout, hours, replenishment, assortment and fulfillment. See README.md for the design and RUNBOOK.md for running it. */
@SpringBootApplication
@EnableScheduling
@ConfigurationPropertiesScan
@EnableJpaRepositories(considerNestedRepositories = true)
public class StoreMasterApplication {

    public static void main(String[] args) {
        SpringApplication.run(StoreMasterApplication.class, args);
    }
}
