package com.rollingstone.scm.inventory.config;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** Typed configuration for this service ({@code scm.*} in application.yml). */
@ConfigurationProperties(prefix = "scm")
public record ScmInventoryProperties(
        @DefaultValue("inventory-service") String serviceName,
        @DefaultValue("local") String environment,
        @DefaultValue Outbox outbox,
        @DefaultValue TenantSync tenantSync,
        @DefaultValue Remote remote,
        @DefaultValue Engine engine,
        @DefaultValue Ui ui) {

    /** Outbox relay: each row is published as a domain event AND as an audit envelope. */
    public record Outbox(
            @DefaultValue("true") boolean relayEnabled,
            @DefaultValue("scm.inventory.events.v1") String topic,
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
     * The services that own the codes inventory stores: reference-data-service (countries), enterprise-service
     * (facilities, legal entities), item-service (items) and warehouse-config-service (locations). Calls are made with
     * this service's own client-credentials token (client scm-inventory-service).
     */
    public record Remote(
            @DefaultValue("true") boolean validationEnabled,
            @DefaultValue("http://localhost:7103") String referenceUrl,
            @DefaultValue("http://localhost:7104") String enterpriseUrl,
            @DefaultValue("http://localhost:7105") String itemUrl,
            @DefaultValue("http://localhost:7107") String warehouseUrl,
            @DefaultValue("http://localhost:8080/realms/rollingstone-scm/protocol/openid-connect/token") String tokenUri,
            @DefaultValue("scm-inventory-service") String clientId,
            String clientSecret,
            @DefaultValue("5s") Duration timeout) {
    }

    /**
     * Background jobs of the stock engine: releasing allocations and holds whose expiry has passed. Each run handles
     * at most {@code batchSize} records per kind, one transaction per record.
     */
    public record Engine(
            @DefaultValue("true") boolean expiryEnabled,
            @DefaultValue("60s") Duration expiryInterval,
            @DefaultValue("50") int batchSize) {
    }

    public record Ui(
            @DefaultValue("http://localhost:8080/admin/rollingstone-scm/console/") String keycloakAdminUrl,
            @DefaultValue("http://localhost:8080/realms/rollingstone-scm/account") String keycloakAccountUrl,
            @DefaultValue("http://localhost:7101/ui/dashboard") String platformUiUrl,
            @DefaultValue("http://localhost:7102/ui/dashboard") String auditUiUrl,
            @DefaultValue("http://localhost:7100/ui/dashboard") String gatewayUiUrl,
            @DefaultValue("http://localhost:7103/ui/dashboard") String referenceUiUrl,
            @DefaultValue("http://localhost:7104/ui/dashboard") String enterpriseUiUrl,
            @DefaultValue("http://localhost:7105/ui/dashboard") String itemUiUrl,
            @DefaultValue("http://localhost:7106/ui/dashboard") String supplierUiUrl,
            @DefaultValue("http://localhost:7107/ui/dashboard") String warehouseUiUrl,
            @DefaultValue("http://localhost:7108/ui/dashboard") String customerUiUrl,
            @DefaultValue("http://localhost:7109/ui/dashboard") String carrierUiUrl,
            @DefaultValue("http://localhost:7110/ui/dashboard") String storeUiUrl) {
    }
}
