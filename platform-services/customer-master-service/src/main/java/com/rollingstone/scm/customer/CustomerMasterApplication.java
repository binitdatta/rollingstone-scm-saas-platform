package com.rollingstone.scm.customer;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.scheduling.annotation.EnableScheduling;

/** Customer master data service (MDM-069 .. MDM-072). See README.md for the design and RUNBOOK.md for running it. */
@SpringBootApplication
@EnableScheduling
@ConfigurationPropertiesScan
@EnableJpaRepositories(considerNestedRepositories = true)
public class CustomerMasterApplication {

    public static void main(String[] args) {
        SpringApplication.run(CustomerMasterApplication.class, args);
    }
}
