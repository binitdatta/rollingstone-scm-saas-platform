package com.rollingstone.scm.platform;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Platform Management Service - the SaaS control plane of Rollingstone SCM.
 *
 * <p>Owns tenants and their lifecycle (SaaS-001..018), the enterprise / organization / business-unit hierarchy
 * (MDM-001..005), subscriptions, entitlements, tenant configuration, feature flags, trusted identity providers
 * and data placement. Every other service treats the tenant public UUID published here as the tenant key.</p>
 */
@SpringBootApplication
@ConfigurationPropertiesScan
@EnableScheduling
// Repositories are declared next to the aggregate they serve (e.g. ProvisioningJob.Repository); Spring Data ignores
// nested repository interfaces unless told otherwise.
@EnableJpaRepositories(considerNestedRepositories = true)
public class PlatformManagementApplication {

    public static void main(String[] args) {
        SpringApplication.run(PlatformManagementApplication.class, args);
    }
}
