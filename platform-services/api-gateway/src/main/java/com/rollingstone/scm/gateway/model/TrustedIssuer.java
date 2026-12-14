package com.rollingstone.scm.gateway.model;

import java.util.List;
import java.util.Optional;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import org.springframework.data.jpa.repository.JpaRepository;

/** An identity provider whose tokens a tenant accepts, and the audience those tokens must carry. */
@Entity
@Table(name = "trusted_issuer")
public class TrustedIssuer {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "issuer_id")
    private Long issuerId;

    @Column(name = "tenant_id", nullable = false, columnDefinition = "char(36)", length = 36)
    private String tenantId;

    @Column(name = "issuer_uri", nullable = false, length = 768)
    private String issuerUri;

    @Column(name = "audience", nullable = false, length = 255)
    private String audience;

    @Column(name = "enabled", nullable = false)
    private boolean enabled;

    protected TrustedIssuer() {
    }

    public TrustedIssuer(String tenantId, String issuerUri, String audience) {
        this.tenantId = tenantId;
        this.issuerUri = issuerUri;
        this.audience = audience;
        this.enabled = true;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public Long getIssuerId() { return issuerId; }
    public String getTenantId() { return tenantId; }
    public String getIssuerUri() { return issuerUri; }
    public String getAudience() { return audience; }
    public boolean isEnabled() { return enabled; }

    public interface Repository extends JpaRepository<TrustedIssuer, Long> {
        List<TrustedIssuer> findByTenantIdOrderByIssuerIdAsc(String tenantId);

        Optional<TrustedIssuer> findByTenantIdAndIssuerId(String tenantId, Long issuerId);

        boolean existsByTenantIdAndIssuerUriAndAudience(String tenantId, String issuerUri, String audience);
    }
}
