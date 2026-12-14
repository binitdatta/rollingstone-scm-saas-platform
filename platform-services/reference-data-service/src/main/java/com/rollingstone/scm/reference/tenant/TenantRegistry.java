package com.rollingstone.scm.reference.tenant;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import org.springframework.data.jpa.repository.JpaRepository;

/**
 * This service's copy of the tenants it serves, kept in step with platform-management-service through Kafka
 * (see TenantSyncListener). Every reference row has a foreign key to it, so data can only exist for known tenants.
 * {@code source_version} is the platform's tenant version: an older event never overwrites a newer state.
 */
@Entity
@Table(name = "tenant_registry")
public class TenantRegistry {

    public enum Status { ACTIVE, SUSPENDED, OFFBOARDED }

    /** The platform template is stored under this pseudo-tenant. */
    public static final String PLATFORM = "00000000-0000-0000-0000-000000000000";

    @Id
    @Column(name = "tenant_id", length = 64)
    private String tenantId;

    @Column(name = "tenant_code", nullable = false, length = 100)
    private String tenantCode;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false)
    private Status status;

    @Column(name = "source_version", nullable = false)
    private Long sourceVersion;

    @Column(name = "synchronized_at", nullable = false)
    private Instant synchronizedAt;

    protected TenantRegistry() {
    }

    public TenantRegistry(String tenantId, String tenantCode, Status status, long sourceVersion, Instant now) {
        this.tenantId = tenantId;
        this.tenantCode = tenantCode;
        this.status = status;
        this.sourceVersion = sourceVersion;
        this.synchronizedAt = now;
    }

    public void sync(String tenantCode, Status status, long sourceVersion, Instant now) {
        this.tenantCode = tenantCode;
        this.status = status;
        this.sourceVersion = sourceVersion;
        this.synchronizedAt = now;
    }

    public boolean isTemplate() { return PLATFORM.equals(tenantId); }
    public String getTenantId() { return tenantId; }
    public String getTenantCode() { return tenantCode; }
    public Status getStatus() { return status; }
    public long getSourceVersion() { return sourceVersion; }
    public Instant getSynchronizedAt() { return synchronizedAt; }

    public interface Repository extends JpaRepository<TenantRegistry, String> {
        List<TenantRegistry> findAllByOrderByTenantCode();

        List<TenantRegistry> findByStatus(Status status);

        Optional<TenantRegistry> findByTenantCode(String tenantCode);
    }
}
