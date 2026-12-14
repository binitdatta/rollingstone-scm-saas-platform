package com.rollingstone.scm.platform.identity;

import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import org.hibernate.annotations.Generated;
import org.hibernate.generator.EventType;

/**
 * A token issuer trusted for a tenant (SEC-001). Gateways and services use this to know which issuer + audience
 * combinations are valid for the tenant and which claim carries the tenant id.
 */
@Entity
@Table(name = "tenant_identity_provider")
public class TenantIdentityProvider {

    public enum ProviderType { KEYCLOAK, OIDC }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "identity_provider_id")
    private Long id;

    @Column(name = "tenant_id", nullable = false, updatable = false)
    private Long tenantId;

    @Column(name = "issuer_uri", nullable = false, length = 768)
    private String issuerUri;

    @Column(name = "realm_name", length = 128)
    private String realmName;

    @Enumerated(EnumType.STRING)
    @Column(name = "provider_type", nullable = false)
    private ProviderType providerType;

    @Column(name = "expected_audience", nullable = false, length = 255)
    private String expectedAudience;

    @Column(name = "tenant_claim_name", nullable = false, length = 128)
    private String tenantClaimName;

    @Column(name = "enabled", nullable = false)
    private boolean enabled;

    @Generated(event = EventType.INSERT)
    @Column(name = "created_at", insertable = false, updatable = false)
    private Instant createdAt;

    @Version
    @Column(name = "row_version", nullable = false)
    private Long rowVersion;

    protected TenantIdentityProvider() {
    }

    public TenantIdentityProvider(Long tenantId, String issuerUri, String realmName, ProviderType providerType,
                                  String expectedAudience, String tenantClaimName, boolean enabled) {
        this.tenantId = tenantId;
        update(issuerUri, realmName, providerType, expectedAudience, tenantClaimName, enabled);
    }

    public final void update(String issuerUri, String realmName, ProviderType providerType, String expectedAudience,
                             String tenantClaimName, boolean enabled) {
        this.issuerUri = issuerUri;
        this.realmName = realmName;
        this.providerType = providerType;
        this.expectedAudience = expectedAudience;
        this.tenantClaimName = tenantClaimName;
        this.enabled = enabled;
    }

    public Long getId() { return id; }
    public Long getTenantId() { return tenantId; }
    public String getIssuerUri() { return issuerUri; }
    public String getRealmName() { return realmName; }
    public ProviderType getProviderType() { return providerType; }
    public String getExpectedAudience() { return expectedAudience; }
    public String getTenantClaimName() { return tenantClaimName; }
    public boolean isEnabled() { return enabled; }
    public Instant getCreatedAt() { return createdAt; }
    public Long getRowVersion() { return rowVersion; }
}
