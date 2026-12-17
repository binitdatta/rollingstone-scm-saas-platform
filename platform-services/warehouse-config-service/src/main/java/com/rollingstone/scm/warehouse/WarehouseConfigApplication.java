package com.rollingstone.scm.warehouse;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.scheduling.annotation.EnableScheduling;

/** Warehouse configuration service (MDM-051 .. MDM-063, MDM-093 .. MDM-095). See README.md for the design and RUNBOOK.md for running it. */
@SpringBootApplication
@EnableScheduling
@ConfigurationPropertiesScan
@EnableJpaRepositories(considerNestedRepositories = true)
public class WarehouseConfigApplication {

    public static void main(String[] args) {
        SpringApplication.run(WarehouseConfigApplication.class, args);
    }
}
