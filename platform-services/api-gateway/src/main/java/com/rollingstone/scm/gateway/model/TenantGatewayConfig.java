package com.rollingstone.scm.gateway.model;

import java.time.Instant;
import java.util.List;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import org.springframework.data.jpa.repository.JpaRepository;

/** One row per tenant: its gateway status and which configuration revision is live. */
@Entity
@Table(name = "tenant_gateway_config")
public class TenantGatewayConfig {

    /** Platform staff tokens have no tenant_id claim; they use this reserved pseudo-tenant. */
    public static final String PLATFORM_TENANT = "00000000-0000-0000-0000-000000000000";

    public enum Status { ACTIVE, SUSPENDED, DISABLED }

    @Id
    @Column(name = "tenant_id", columnDefinition = "char(36)", length = 36)
    private String tenantId;

    @Column(name = "tenant_code", nullable = false, length = 64)
    private String tenantCode;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false)
    private Status status;

    @Column(name = "config_revision", nullable = false)
    private Long configRevision;

    @Column(name = "updated_at", nullable = false, insertable = false, updatable = false)
    private Instant updatedAt;

    protected TenantGatewayConfig() {
    }

    public TenantGatewayConfig(String tenantId, String tenantCode, Status status) {
        this.tenantId = tenantId;
        this.tenantCode = tenantCode;
        this.status = status;
        this.configRevision = 0L;
    }

    public boolean isPlatform() {
        return PLATFORM_TENANT.equals(tenantId);
    }

    public void sync(String tenantCode, Status status) {
        this.tenantCode = tenantCode;
        this.status = status;
    }

    public void publish(long revisionNo) {
        this.configRevision = revisionNo;
    }

    public String getTenantId() { return tenantId; }
    public String getTenantCode() { return tenantCode; }
    public Status getStatus() { return status; }
    public long getConfigRevision() { return configRevision; }
    public Instant getUpdatedAt() { return updatedAt; }

    public interface Repository extends JpaRepository<TenantGatewayConfig, String> {
        List<TenantGatewayConfig> findAllByOrderByTenantCodeAsc();
    }
}
