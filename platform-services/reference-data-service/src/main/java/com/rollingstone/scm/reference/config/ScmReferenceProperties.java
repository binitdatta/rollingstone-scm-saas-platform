package com.rollingstone.scm.reference.config;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** Typed configuration for this service ({@code scm.*} in application.yml). */
@ConfigurationProperties(prefix = "scm")
public record ScmReferenceProperties(
        @DefaultValue("reference-data-service") String serviceName,
        @DefaultValue("local") String environment,
        @DefaultValue Outbox outbox,
        @DefaultValue TenantSync tenantSync,
        @DefaultValue Ui ui) {

    /** Outbox relay: each row is published as a domain event AND as an audit envelope. */
    public record Outbox(
            @DefaultValue("true") boolean relayEnabled,
            @DefaultValue("scm.reference.events.v1") String topic,
            @DefaultValue("scm.audit.events.v1") String auditTopic,
            @DefaultValue("50") int batchSize,
            @DefaultValue("10") int maxAttempts,
            @DefaultValue("30s") Duration lease,
            @DefaultValue("10s") Duration sendTimeout) {
    }

    /** Tenant registry follows platform-management-service's tenant lifecycle events. */
    public record TenantSync(
            @DefaultValue("true") boolean enabled,
            @DefaultValue("scm.platform.events.v1") String topic) {
    }

    public record Ui(
            @DefaultValue("http://localhost:8080/admin/rollingstone-scm/console/") String keycloakAdminUrl,
            @DefaultValue("http://localhost:8080/realms/rollingstone-scm/account") String keycloakAccountUrl,
            @DefaultValue("http://localhost:7101/ui/dashboard") String platformUiUrl,
            @DefaultValue("http://localhost:7102/ui/dashboard") String auditUiUrl,
            @DefaultValue("http://localhost:7100/ui/dashboard") String gatewayUiUrl) {
    }
}
