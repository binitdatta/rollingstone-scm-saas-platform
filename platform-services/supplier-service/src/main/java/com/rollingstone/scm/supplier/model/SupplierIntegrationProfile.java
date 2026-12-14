package com.rollingstone.scm.supplier.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

/** How the tenant exchanges documents with a supplier: EDI, API, SFTP or portal, with the partner id and references to endpoint and credentials. */
@Entity
@Table(name = "supplier_integration_profile")
public class SupplierIntegrationProfile extends GovernedEntity {

    public enum Channel { EDI, API, SFTP, PORTAL }

    @Column(name = "supplier_id", nullable = false)
    private Long supplierId;

    @Enumerated(EnumType.STRING)
    @Column(name = "channel", nullable = false)
    private Channel channel;

    @Column(name = "partner_identifier", nullable = false)
    private String partnerIdentifier;

    @Column(name = "endpoint_config_ref")
    private String endpointConfigRef;

    @Column(name = "credential_secret_ref")
    private String credentialSecretRef;

    protected SupplierIntegrationProfile() {
    }

    public SupplierIntegrationProfile(String tenantId) {
        super(tenantId);
    }

    public void update(Long supplierId, Channel channel, String partnerIdentifier, String endpointConfigRef, String credentialSecretRef) {
        this.supplierId = supplierId;
        this.channel = channel;
        this.partnerIdentifier = partnerIdentifier;
        this.endpointConfigRef = endpointConfigRef;
        this.credentialSecretRef = credentialSecretRef;
    }

    public Long getSupplierId() { return supplierId; }
    public Channel getChannel() { return channel; }
    public String getPartnerIdentifier() { return partnerIdentifier; }
    public String getEndpointConfigRef() { return endpointConfigRef; }
    public String getCredentialSecretRef() { return credentialSecretRef; }

    public interface Repository extends GovernedRepository<SupplierIntegrationProfile> {
        java.util.Optional<SupplierIntegrationProfile> findByTenantIdAndSupplierIdAndChannelAndPartnerIdentifier(String tenantId, Long supplierId, SupplierIntegrationProfile.Channel channel, String partnerIdentifier);
        java.util.List<SupplierIntegrationProfile> findByTenantIdAndSupplierId(String tenantId, Long supplierId);
        long countByTenantIdAndSupplierIdAndLifecycleStatus(String tenantId, Long supplierId, GovernedEntity.Lifecycle status);
        long countByTenantIdAndSupplierIdAndLifecycleStatusIn(String tenantId, Long supplierId, java.util.Collection<GovernedEntity.Lifecycle> statuses);
    }
}
