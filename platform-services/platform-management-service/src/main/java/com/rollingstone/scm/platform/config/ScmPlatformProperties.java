package com.rollingstone.scm.platform.config;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Typed configuration for this service ({@code scm.*} in application.yml).
 */
@ConfigurationProperties(prefix = "scm")
public record ScmPlatformProperties(
        @DefaultValue("platform-management-service") String serviceName,
        @DefaultValue("local") String environment,
        Outbox outbox,
        Provisioning provisioning,
        Ui ui) {

    /** Transactional outbox relay to Kafka. */
    public record Outbox(
            @DefaultValue("true") boolean relayEnabled,
            @DefaultValue("scm.platform.events.v1") String topic,
            @DefaultValue("6") int topicPartitions,
            @DefaultValue("1") short topicReplicas,
            @DefaultValue("50") int batchSize,
            @DefaultValue("10") int maxAttempts,
            @DefaultValue("30s") Duration lease,
            @DefaultValue("10s") Duration sendTimeout) {
    }

    /** Durable tenant provisioning worker. */
    public record Provisioning(
            @DefaultValue("true") boolean workerEnabled,
            @DefaultValue("3") int maxStepAttempts,
            @DefaultValue("10m") Duration staleAfter,
            @DefaultValue("localhost:3306") String defaultDatabaseHost,
            @DefaultValue("us-east-1") String defaultRegion) {
    }

    /** Links rendered by the Thymeleaf UI. */
    public record Ui(
            @DefaultValue("http://localhost:8080/admin/rollingstone-scm/console/") String keycloakAdminUrl,
            @DefaultValue("http://localhost:8080/realms/rollingstone-scm/account") String keycloakAccountUrl) {
    }
}
