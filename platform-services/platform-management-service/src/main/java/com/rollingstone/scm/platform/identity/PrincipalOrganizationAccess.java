package com.rollingstone.scm.platform.identity;

import java.io.Serializable;
import java.time.Instant;
import java.util.Objects;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;

/** Organization-level data scope of a principal (ABAC below the tenant), optionally time-boxed. */
@Entity
@Table(name = "principal_organization_access")
@IdClass(PrincipalOrganizationAccess.Key.class)
public class PrincipalOrganizationAccess {

    @Id
    @Column(name = "tenant_id")
    private Long tenantId;

    @Id
    @Column(name = "principal_id")
    private Long principalId;

    @Id
    @Column(name = "organization_id")
    private Long organizationId;

    @Column(name = "granted_by", nullable = false, length = 255)
    private String grantedBy;

    @Column(name = "granted_at", nullable = false)
    private Instant grantedAt;

    @Column(name = "expires_at")
    private Instant expiresAt;

    protected PrincipalOrganizationAccess() {
    }

    public PrincipalOrganizationAccess(Long tenantId, Long principalId, Long organizationId, String grantedBy,
                                       Instant grantedAt, Instant expiresAt) {
        this.tenantId = tenantId;
        this.principalId = principalId;
        this.organizationId = organizationId;
        this.grantedBy = grantedBy;
        this.grantedAt = grantedAt;
        this.expiresAt = expiresAt;
    }

    public void regrant(String grantedBy, Instant grantedAt, Instant expiresAt) {
        this.grantedBy = grantedBy;
        this.grantedAt = grantedAt;
        this.expiresAt = expiresAt;
    }

    public Long getTenantId() { return tenantId; }
    public Long getPrincipalId() { return principalId; }
    public Long getOrganizationId() { return organizationId; }
    public String getGrantedBy() { return grantedBy; }
    public Instant getGrantedAt() { return grantedAt; }
    public Instant getExpiresAt() { return expiresAt; }

    public static class Key implements Serializable {
        private Long tenantId;
        private Long principalId;
        private Long organizationId;

        protected Key() {
        }

        public Key(Long tenantId, Long principalId, Long organizationId) {
            this.tenantId = tenantId;
            this.principalId = principalId;
            this.organizationId = organizationId;
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof Key k && Objects.equals(tenantId, k.tenantId) && Objects.equals(principalId, k.principalId)
                    && Objects.equals(organizationId, k.organizationId);
        }

        @Override
        public int hashCode() {
            return Objects.hash(tenantId, principalId, organizationId);
        }
    }
}
