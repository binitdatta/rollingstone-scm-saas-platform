package com.rollingstone.scm.shipping.config;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** Typed configuration for this service ({@code scm.*} in application.yml). */
@ConfigurationProperties(prefix = "scm")
public record ScmShippingProperties(
        @DefaultValue("shipping-service") String serviceName,
        @DefaultValue("local") String environment,
        @DefaultValue Outbox outbox,
        @DefaultValue TenantSync tenantSync,
        @DefaultValue OutboundEvents outboundEvents,
        @DefaultValue Remote remote,
        @DefaultValue Transport transport,
        @DefaultValue Ui ui) {

    /** Outbox relay: each row is published as a domain event AND as an audit envelope. */
    public record Outbox(
            @DefaultValue("true") boolean relayEnabled,
            @DefaultValue("scm.shipping.events.v1") String topic,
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
     * Staged outbound orders from warehouse-outbound-service ({@code OutboundStaged} on scm.warehouse-outbound.events.v1):
     * each becomes a shipment. Off = nothing arrives from the warehouse (a smoke instance next to the real one).
     */
    public record OutboundEvents(
            @DefaultValue("true") boolean enabled,
            @DefaultValue("scm.warehouse-outbound.events.v1") String topic) {
    }

    /**
     * carrier-master-service, called with this service's own client-credentials token (client scm-shipping-service, realm
     * role platform-support to read the tenant named in X-Tenant-Id): the carrier, its services and their limits. Reads
     * fail closed (503): nothing is booked on a guess.
     */
    public record Remote(
            @DefaultValue("true") boolean validationEnabled,
            @DefaultValue("http://localhost:7109") String carrierUrl,
            @DefaultValue("http://localhost:8080/realms/rollingstone-scm/protocol/openid-connect/token") String tokenUri,
            @DefaultValue("scm-shipping-service") String clientId,
            String clientSecret,
            @DefaultValue("5s") Duration timeout) {
    }

    /** Truck loads. A carrier's invoice up to this much above the agreed price is approved without asking anyone. */
    public record Transport(@DefaultValue("2") java.math.BigDecimal invoiceTolerancePercent) {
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
            @DefaultValue("http://localhost:7115/ui/dashboard") String warehouseOutboundUiUrl) {
    }
}
