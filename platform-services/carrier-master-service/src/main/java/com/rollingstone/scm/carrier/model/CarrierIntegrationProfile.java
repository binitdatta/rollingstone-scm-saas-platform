package com.rollingstone.scm.carrier.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

/** How the tenant exchanges tenders and tracking with a carrier (API, EDI, SFTP, portal). Secrets are vault references. */
@Entity
@Table(name = "carrier_integration_profile")
public class CarrierIntegrationProfile extends GovernedEntity {

    public enum Channel { API, EDI, SFTP, PORTAL }

    @Column(name = "carrier_id", nullable = false)
    private Long carrierId;

    @Enumerated(EnumType.STRING)
    @Column(name = "channel", nullable = false)
    private Channel channel;

    @Column(name = "partner_identifier", nullable = false)
    private String partnerIdentifier;

    @Column(name = "endpoint_ref")
    private String endpointRef;

    @Column(name = "secret_ref")
    private String secretRef;

    protected CarrierIntegrationProfile() {
    }

    public CarrierIntegrationProfile(String tenantId) {
        super(tenantId);
    }

    public Long getCarrierId() { return carrierId; }
    public void setCarrierId(Long carrierId) { this.carrierId = carrierId; }
    public Channel getChannel() { return channel; }
    public void setChannel(Channel channel) { this.channel = channel; }
    public String getPartnerIdentifier() { return partnerIdentifier; }
    public void setPartnerIdentifier(String partnerIdentifier) { this.partnerIdentifier = partnerIdentifier; }
    public String getEndpointRef() { return endpointRef; }
    public void setEndpointRef(String endpointRef) { this.endpointRef = endpointRef; }
    public String getSecretRef() { return secretRef; }
    public void setSecretRef(String secretRef) { this.secretRef = secretRef; }

    public interface Repository extends GovernedRepository<CarrierIntegrationProfile> {
        java.util.List<CarrierIntegrationProfile> findByTenantIdAndCarrierId(String tenantId, Long carrierId);
    }
}
