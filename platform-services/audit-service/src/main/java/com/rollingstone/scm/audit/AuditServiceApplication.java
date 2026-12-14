package com.rollingstone.scm.audit;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Audit Service - the central, append-only evidence store of Rollingstone SCM.
 *
 * <p>Audit is "originating domain, centrally aggregated" (spec §37): every service records what happened in its own
 * domain and publishes audit events; this service ingests them from Kafka, stores them immutably, and serves
 * tenant-scoped search, retention, legal holds and evidence exports. It also collects Keycloak login and admin
 * events, because identity is owned by Keycloak, not by any SCM service.</p>
 *
 * <p>Capabilities: SEC-014 authentication audit, SEC-015 authorization audit, SEC-016 administrative audit,
 * SHR-009 business audit trail, AIG-010 AI execution audit.</p>
 */
@SpringBootApplication
@ConfigurationPropertiesScan
@EnableScheduling
@EnableJpaRepositories(considerNestedRepositories = true)
public class AuditServiceApplication {

    public static void main(String[] args) {
        SpringApplication.run(AuditServiceApplication.class, args);
    }
}
