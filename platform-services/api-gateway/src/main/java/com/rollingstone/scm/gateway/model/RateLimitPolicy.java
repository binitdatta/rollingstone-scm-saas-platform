package com.rollingstone.scm.gateway.model;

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

import org.springframework.data.jpa.repository.JpaRepository;

/** Token bucket: refills requests_per_second tokens per second up to burst_capacity; one token per request. */
@Entity
@Table(name = "rate_limit_policy")
public class RateLimitPolicy {

    /** What one bucket is shared by. */
    public enum KeyStrategy { TENANT, CLIENT, SUBJECT, IP }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "policy_id")
    private Long policyId;

    @Column(name = "tenant_id", nullable = false, columnDefinition = "char(36)", length = 36)
    private String tenantId;

    @Column(name = "policy_code", nullable = false, length = 64)
    private String policyCode;

    @Enumerated(EnumType.STRING)
    @Column(name = "key_strategy", nullable = false)
    private KeyStrategy keyStrategy;

    @Column(name = "requests_per_second", nullable = false, columnDefinition = "int unsigned")
    private Integer requestsPerSecond;

    @Column(name = "burst_capacity", nullable = false, columnDefinition = "int unsigned")
    private Integer burstCapacity;

    @Column(name = "enabled", nullable = false)
    private boolean enabled;

    protected RateLimitPolicy() {
    }

    public RateLimitPolicy(String tenantId, String policyCode, KeyStrategy keyStrategy, int requestsPerSecond, int burstCapacity) {
        this.tenantId = tenantId;
        this.policyCode = policyCode;
        this.keyStrategy = keyStrategy;
        this.requestsPerSecond = requestsPerSecond;
        this.burstCapacity = burstCapacity;
        this.enabled = true;
    }

    public void update(KeyStrategy keyStrategy, int requestsPerSecond, int burstCapacity, boolean enabled) {
        this.keyStrategy = keyStrategy;
        this.requestsPerSecond = requestsPerSecond;
        this.burstCapacity = burstCapacity;
        this.enabled = enabled;
    }

    public Long getPolicyId() { return policyId; }
    public String getTenantId() { return tenantId; }
    public String getPolicyCode() { return policyCode; }
    public KeyStrategy getKeyStrategy() { return keyStrategy; }
    public int getRequestsPerSecond() { return requestsPerSecond; }
    public int getBurstCapacity() { return burstCapacity; }
    public boolean isEnabled() { return enabled; }

    public interface Repository extends JpaRepository<RateLimitPolicy, Long> {
        List<RateLimitPolicy> findByTenantIdOrderByPolicyCodeAsc(String tenantId);

        Optional<RateLimitPolicy> findByTenantIdAndPolicyCode(String tenantId, String policyCode);
    }
}
