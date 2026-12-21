package com.rollingstone.scm.ordermanagement.config;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** Typed configuration for this service ({@code scm.*} in application.yml). */
@ConfigurationProperties(prefix = "scm")
public record ScmOrderProperties(
        @DefaultValue("order-management-service") String serviceName,
        @DefaultValue("local") String environment,
        @DefaultValue Outbox outbox,
        @DefaultValue TenantSync tenantSync,
        @DefaultValue Remote remote,
        @DefaultValue Dispatch dispatch,
        @DefaultValue Ui ui) {

    /** Outbox relay: each row is published as a domain event AND as an audit envelope. */
    public record Outbox(
            @DefaultValue("true") boolean relayEnabled,
            @DefaultValue("scm.order.events.v1") String topic,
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
     * The services order management works with, called with this service's own client-credentials token (client
     * scm-order-management-service, realm roles platform-support + scm-integration): reference-data-service
     * (currencies), enterprise-service (legal entities, facilities), item-service (items, unit conversion),
     * customer-master-service (whether an account may order) and inventory-service (allocations, sent through the
     * command log over the trusted service path). Reads fail closed (503).
     */
    public record Remote(
            @DefaultValue("true") boolean validationEnabled,
            @DefaultValue("http://localhost:7103") String referenceUrl,
            @DefaultValue("http://localhost:7104") String enterpriseUrl,
            @DefaultValue("http://localhost:7105") String itemUrl,
            @DefaultValue("http://localhost:7108") String customerUrl,
            @DefaultValue("http://localhost:7111") String inventoryUrl,
            @DefaultValue("http://localhost:8080/realms/rollingstone-scm/protocol/openid-connect/token") String tokenUri,
            @DefaultValue("scm-order-management-service") String clientId,
            String clientSecret,
            @DefaultValue("5s") Duration timeout) {
    }

    /**
     * The command log dispatcher: PENDING inventory commands (allocate, release, issue) are sent every {@code interval};
     * a failed call is retried after {@code firstRetry}, doubling up to {@code maxBackoff}, and becomes FAILED after
     * {@code maxAttempts} (or at once when inventory refuses it) until an order manager resends it.
     */
    public record Dispatch(
            @DefaultValue("true") boolean enabled,
            @DefaultValue("5s") Duration interval,
            @DefaultValue("50") int batchSize,
            @DefaultValue("8") int maxAttempts,
            @DefaultValue("10s") Duration firstRetry,
            @DefaultValue("10m") Duration maxBackoff) {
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
            @DefaultValue("http://localhost:7110/ui/dashboard") String storeUiUrl,
            @DefaultValue("http://localhost:7111/ui/dashboard") String inventoryUiUrl,
            @DefaultValue("http://localhost:7112/ui/dashboard") String purchaseOrderUiUrl,
            @DefaultValue("http://localhost:7113/ui/dashboard") String inboundUiUrl) {
    }
}
