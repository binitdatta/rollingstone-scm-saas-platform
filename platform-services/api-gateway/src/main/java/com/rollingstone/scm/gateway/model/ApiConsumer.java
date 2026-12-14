package com.rollingstone.scm.gateway.model;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import org.springframework.data.jpa.repository.JpaRepository;

/**
 * An OAuth client registered to call a tenant's APIs through the gateway (SEC-010). The gateway is default-deny:
 * a valid token from an unregistered or disabled client is refused, and a registered client only reaches the routes
 * granted to it in consumer_route_access.
 */
@Entity
@Table(name = "api_consumer")
public class ApiConsumer {

    public enum Type { WEB, MOBILE, EXTERNAL_SYSTEM, SERVICE, AI_AGENT }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "consumer_id")
    private Long consumerId;

    @Column(name = "tenant_id", nullable = false, columnDefinition = "char(36)", length = 36)
    private String tenantId;

    @Column(name = "issuer_id", nullable = false)
    private Long issuerId;

    @Column(name = "oauth_client_id", nullable = false, length = 255)
    private String oauthClientId;

    @Column(name = "consumer_name", nullable = false, length = 200)
    private String consumerName;

    @Enumerated(EnumType.STRING)
    @Column(name = "consumer_type", nullable = false)
    private Type consumerType;

    @Column(name = "enabled", nullable = false)
    private boolean enabled;

    /** Where the client secret lives (e.g. a Vault path) - never the secret itself. */
    @Column(name = "credential_secret_ref", length = 512)
    private String credentialSecretRef;

    @Column(name = "created_at", nullable = false, insertable = false, updatable = false)
    private Instant createdAt;

    @Version
    @Column(name = "row_version", nullable = false)
    private Long rowVersion;

    protected ApiConsumer() {
    }

    public ApiConsumer(String tenantId, Long issuerId, String oauthClientId, String consumerName, Type consumerType,
                       String credentialSecretRef) {
        this.tenantId = tenantId;
        this.issuerId = issuerId;
        this.oauthClientId = oauthClientId;
        this.consumerName = consumerName;
        this.consumerType = consumerType;
        this.credentialSecretRef = credentialSecretRef;
        this.enabled = false;
    }

    public void update(String consumerName, Type consumerType, String credentialSecretRef, boolean enabled) {
        this.consumerName = consumerName;
        this.consumerType = consumerType;
        this.credentialSecretRef = credentialSecretRef;
        this.enabled = enabled;
    }

    public Long getConsumerId() { return consumerId; }
    public String getTenantId() { return tenantId; }
    public Long getIssuerId() { return issuerId; }
    public String getOauthClientId() { return oauthClientId; }
    public String getConsumerName() { return consumerName; }
    public Type getConsumerType() { return consumerType; }
    public boolean isEnabled() { return enabled; }
    public String getCredentialSecretRef() { return credentialSecretRef; }
    public Instant getCreatedAt() { return createdAt; }
    /** Not a bean getter on purpose: Spring Data reads the version field itself to tell new rows (null) from existing ones. */
    public long version() { return rowVersion == null ? 0 : rowVersion; }

    public interface Repository extends JpaRepository<ApiConsumer, Long> {
        List<ApiConsumer> findByTenantIdOrderByOauthClientIdAsc(String tenantId);

        Optional<ApiConsumer> findByTenantIdAndConsumerId(String tenantId, Long consumerId);

        boolean existsByTenantIdAndIssuerIdAndOauthClientId(String tenantId, Long issuerId, String oauthClientId);
    }
}
