package com.rollingstone.scm.enterprise.config;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** Typed configuration for this service ({@code scm.*} in application.yml). */
@ConfigurationProperties(prefix = "scm")
public record ScmEnterpriseProperties(
        @DefaultValue("enterprise-service") String serviceName,
        @DefaultValue("local") String environment,
        @DefaultValue Outbox outbox,
        @DefaultValue TenantSync tenantSync,
        @DefaultValue Reference reference,
        @DefaultValue Ui ui) {

    /** Outbox relay: each row is published as a domain event AND as an audit envelope. */
    public record Outbox(
            @DefaultValue("true") boolean relayEnabled,
            @DefaultValue("scm.enterprise.events.v1") String topic,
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

    /**
     * reference-data-service, which owns currency, country and subdivision codes. Calls are made with this service's
     * own client-credentials token (client scm-enterprise-service).
     */
    public record Reference(
            @DefaultValue("true") boolean validationEnabled,
            @DefaultValue("http://localhost:7103") String baseUrl,
            @DefaultValue("http://localhost:8080/realms/rollingstone-scm/protocol/openid-connect/token") String tokenUri,
            @DefaultValue("scm-enterprise-service") String clientId,
            String clientSecret,
            @DefaultValue("5s") Duration timeout) {
    }

    public record Ui(
            @DefaultValue("http://localhost:8080/admin/rollingstone-scm/console/") String keycloakAdminUrl,
            @DefaultValue("http://localhost:8080/realms/rollingstone-scm/account") String keycloakAccountUrl,
            @DefaultValue("http://localhost:7101/ui/dashboard") String platformUiUrl,
            @DefaultValue("http://localhost:7102/ui/dashboard") String auditUiUrl,
            @DefaultValue("http://localhost:7100/ui/dashboard") String gatewayUiUrl,
            @DefaultValue("http://localhost:7103/ui/dashboard") String referenceUiUrl) {
    }
}
