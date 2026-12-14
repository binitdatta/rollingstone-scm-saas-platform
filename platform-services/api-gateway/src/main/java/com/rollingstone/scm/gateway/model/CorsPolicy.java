package com.rollingstone.scm.gateway.model;

import java.util.List;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import org.springframework.data.jpa.repository.JpaRepository;

/** A browser origin allowed to call a tenant's APIs. allowed_methods / allowed_headers are JSON string arrays. */
@Entity
@Table(name = "cors_policy")
public class CorsPolicy {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "cors_policy_id")
    private Long corsPolicyId;

    @Column(name = "tenant_id", nullable = false, columnDefinition = "char(36)", length = 36)
    private String tenantId;

    @Column(name = "origin_uri", nullable = false, length = 512)
    private String originUri;

    @Column(name = "allowed_methods", nullable = false, columnDefinition = "json")
    private String allowedMethods;

    @Column(name = "allowed_headers", nullable = false, columnDefinition = "json")
    private String allowedHeaders;

    @Column(name = "allow_credentials", nullable = false)
    private boolean allowCredentials;

    @Column(name = "max_age_seconds", nullable = false, columnDefinition = "int unsigned")
    private Integer maxAgeSeconds;

    protected CorsPolicy() {
    }

    public CorsPolicy(String tenantId, String originUri, String allowedMethods, String allowedHeaders,
                      boolean allowCredentials, int maxAgeSeconds) {
        this.tenantId = tenantId;
        this.originUri = originUri;
        this.allowedMethods = allowedMethods;
        this.allowedHeaders = allowedHeaders;
        this.allowCredentials = allowCredentials;
        this.maxAgeSeconds = maxAgeSeconds;
    }

    public Long getCorsPolicyId() { return corsPolicyId; }
    public String getTenantId() { return tenantId; }
    public String getOriginUri() { return originUri; }
    public String getAllowedMethods() { return allowedMethods; }
    public String getAllowedHeaders() { return allowedHeaders; }
    public boolean isAllowCredentials() { return allowCredentials; }
    public int getMaxAgeSeconds() { return maxAgeSeconds; }

    public interface Repository extends JpaRepository<CorsPolicy, Long> {
        List<CorsPolicy> findByTenantIdOrderByOriginUriAsc(String tenantId);
    }
}
