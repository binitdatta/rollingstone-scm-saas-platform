package com.rollingstone.scm.warehouseoutbound.config;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** Typed configuration for this service ({@code scm.*} in application.yml). */
@ConfigurationProperties(prefix = "scm")
public record ScmOutboundProperties(
        @DefaultValue("warehouse-outbound-service") String serviceName,
        @DefaultValue("local") String environment,
        @DefaultValue Outbox outbox,
        @DefaultValue TenantSync tenantSync,
        @DefaultValue OrderEvents orderEvents,
        @DefaultValue ShippingEvents shippingEvents,
        @DefaultValue Remote remote,
        @DefaultValue Dispatch dispatch,
        @DefaultValue Ui ui) {

    /** Outbox relay: each row is published as a domain event AND as an audit envelope. */
    public record Outbox(
            @DefaultValue("true") boolean relayEnabled,
            @DefaultValue("scm.warehouse-outbound.events.v1") String topic,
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
     * Released fulfillment orders from order-management-service ({@code FulfillmentReleased} on scm.order.events.v1):
     * each becomes an outbound order. Off = nothing arrives from order management (tests of the warehouse alone).
     */
    public record OrderEvents(
            @DefaultValue("true") boolean enabled,
            @DefaultValue("scm.order.events.v1") String topic) {
    }

    /**
     * What shipping-service reports about the shipments it makes of staged orders (scm.shipping.events.v1):
     * created, booked, voided and manifested move the shipment shown here; ShipmentShipped ships the order and tells
     * order management (OutboundShipped). Off = staged orders stay STAGED (tests of the warehouse alone).
     */
    public record ShippingEvents(
            @DefaultValue("true") boolean enabled,
            @DefaultValue("scm.shipping.events.v1") String topic) {
    }

    /**
     * The services the warehouse works with, called with this service's own client-credentials token (client
     * scm-warehouse-outbound-service, realm roles platform-support + scm-integration): enterprise-service (facilities),
     * warehouse-config-service (staging locations) and inventory-service (what an allocation holds; issue and release
     * sent through the command log over the trusted service path). Reads fail closed (503).
     */
    public record Remote(
            @DefaultValue("true") boolean validationEnabled,
            @DefaultValue("http://localhost:7104") String enterpriseUrl,
            @DefaultValue("http://localhost:7107") String warehouseUrl,
            @DefaultValue("http://localhost:7111") String inventoryUrl,
            @DefaultValue("http://localhost:8080/realms/rollingstone-scm/protocol/openid-connect/token") String tokenUri,
            @DefaultValue("scm-warehouse-outbound-service") String clientId,
            String clientSecret,
            @DefaultValue("5s") Duration timeout) {
    }

    /**
     * The command log dispatcher: PENDING inventory commands (issue at pick confirm, release for short picks and
     * cancellations) are sent every {@code interval}; a failed call is retried after {@code firstRetry}, doubling up to
     * {@code maxBackoff}, and becomes FAILED after {@code maxAttempts} (or at once when inventory refuses it) until a
     * warehouse supervisor resends it.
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
            @DefaultValue("http://localhost:7113/ui/dashboard") String inboundUiUrl,
            @DefaultValue("http://localhost:7114/ui/dashboard") String orderManagementUiUrl,
            @DefaultValue("http://localhost:7116/ui/dashboard") String shippingUiUrl) {
    }
}
