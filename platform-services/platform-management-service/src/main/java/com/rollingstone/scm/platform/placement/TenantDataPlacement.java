package com.rollingstone.scm.platform.placement;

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

/**
 * Where one service keeps one tenant's data (SaaS-005, table {@code tenant_database_registry}).
 *
 * <p>Only a reference to the credential is stored ({@code vault://...}); the secret itself lives in the secrets
 * manager. A database dump of this schema must never yield passwords to tenant databases.</p>
 */
@Entity
@Table(name = "tenant_database_registry")
public class TenantDataPlacement {

    public enum Status { PENDING, ACTIVE, RETIRED }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "placement_id")
    private Long id;

    @Column(name = "tenant_id", nullable = false, updatable = false)
    private Long tenantId;

    @Column(name = "service_code", nullable = false, updatable = false, length = 64)
    private String serviceCode;

    @Column(name = "database_host", nullable = false, length = 255)
    private String databaseHost;

    @Column(name = "database_name", nullable = false, length = 64)
    private String databaseName;

    @Column(name = "credential_secret_ref", nullable = false, length = 512)
    private String credentialSecretRef;

    @Column(name = "region_code", length = 64)
    private String regionCode;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false)
    private Status status;

    protected TenantDataPlacement() {
    }

    public TenantDataPlacement(Long tenantId, String serviceCode, String databaseHost, String databaseName,
                               String credentialSecretRef, String regionCode, Status status) {
        this.tenantId = tenantId;
        this.serviceCode = serviceCode;
        update(databaseHost, databaseName, credentialSecretRef, regionCode, status);
    }

    public final void update(String databaseHost, String databaseName, String credentialSecretRef, String regionCode,
                             Status status) {
        this.databaseHost = databaseHost;
        this.databaseName = databaseName;
        this.credentialSecretRef = credentialSecretRef;
        this.regionCode = regionCode;
        this.status = status;
    }

    public void retire() {
        this.status = Status.RETIRED;
    }

    public Long getId() { return id; }
    public Long getTenantId() { return tenantId; }
    public String getServiceCode() { return serviceCode; }
    public String getDatabaseHost() { return databaseHost; }
    public String getDatabaseName() { return databaseName; }
    public String getCredentialSecretRef() { return credentialSecretRef; }
    public String getRegionCode() { return regionCode; }
    public Status getStatus() { return status; }

    public interface Repository extends JpaRepository<TenantDataPlacement, Long> {
        List<TenantDataPlacement> findByTenantIdOrderByServiceCode(Long tenantId);

        Optional<TenantDataPlacement> findByTenantIdAndId(Long tenantId, Long id);

        Optional<TenantDataPlacement> findByTenantIdAndServiceCode(Long tenantId, String serviceCode);
    }
}
