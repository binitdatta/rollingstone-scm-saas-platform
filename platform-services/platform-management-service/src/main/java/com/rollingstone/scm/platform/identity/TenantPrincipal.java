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

import org.hibernate.annotations.Generated;
import org.hibernate.generator.EventType;

/**
 * Tenant membership of an identity (SEC-003): a human user, a service account or an AI agent, identified by the
 * immutable (issuer, subject) pair from the token - never by username or e-mail, which can be changed or reused.
 */
@Entity
@Table(name = "tenant_principal")
public class TenantPrincipal {

    public enum PrincipalType { USER, SERVICE, AGENT }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "principal_id")
    private Long id;

    @Column(name = "tenant_id", nullable = false, updatable = false)
    private Long tenantId;

    @Column(name = "issuer_uri", nullable = false, updatable = false, length = 768)
    private String issuerUri;

    @Column(name = "subject_id", nullable = false, updatable = false, length = 255)
    private String subjectId;

    @Enumerated(EnumType.STRING)
    @Column(name = "principal_type", nullable = false)
    private PrincipalType principalType;

    @Column(name = "display_name", length = 200)
    private String displayName;

    @Column(name = "enabled", nullable = false)
    private boolean enabled;

    @Generated(event = EventType.INSERT)
    @Column(name = "created_at", insertable = false, updatable = false)
    private Instant createdAt;

    protected TenantPrincipal() {
    }

    public TenantPrincipal(Long tenantId, String issuerUri, String subjectId, PrincipalType principalType,
                           String displayName) {
        this.tenantId = tenantId;
        this.issuerUri = issuerUri;
        this.subjectId = subjectId;
        this.principalType = principalType;
        this.displayName = displayName;
        this.enabled = true;
    }

    public void update(String displayName, PrincipalType principalType, boolean enabled) {
        this.displayName = displayName;
        this.principalType = principalType;
        this.enabled = enabled;
    }

    public Long getId() { return id; }
    public Long getTenantId() { return tenantId; }
    public String getIssuerUri() { return issuerUri; }
    public String getSubjectId() { return subjectId; }
    public PrincipalType getPrincipalType() { return principalType; }
    public String getDisplayName() { return displayName; }
    public boolean isEnabled() { return enabled; }
    public Instant getCreatedAt() { return createdAt; }
}
