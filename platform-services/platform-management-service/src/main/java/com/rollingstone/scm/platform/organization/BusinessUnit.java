package com.rollingstone.scm.platform.organization;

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

/** Division / profit center under an organization (MDM-004). */
@Entity
@Table(name = "business_unit")
public class BusinessUnit {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "business_unit_id")
    private Long id;

    @Column(name = "tenant_id", nullable = false, updatable = false)
    private Long tenantId;

    @Column(name = "organization_id", nullable = false)
    private Long organizationId;

    @Column(name = "public_id", nullable = false, updatable = false, columnDefinition = "char(36)", length = 36)
    private String publicId;

    @Column(name = "unit_code", nullable = false, updatable = false, length = 64)
    private String unitCode;

    @Column(name = "unit_name", nullable = false, length = 200)
    private String unitName;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false)
    private Organization.Status status;

    @Generated(event = EventType.INSERT)
    @Column(name = "created_at", insertable = false, updatable = false)
    private Instant createdAt;

    @Version
    @Column(name = "row_version", nullable = false)
    private Long rowVersion;

    protected BusinessUnit() {
    }

    public BusinessUnit(Long tenantId, Long organizationId, String publicId, String unitCode, String unitName) {
        this.tenantId = tenantId;
        this.organizationId = organizationId;
        this.publicId = publicId;
        this.unitCode = unitCode;
        this.unitName = unitName;
        this.status = Organization.Status.ACTIVE;
    }

    public void update(String unitName, Organization.Status status) {
        this.unitName = unitName;
        this.status = status;
    }

    public Long getId() { return id; }
    public Long getTenantId() { return tenantId; }
    public Long getOrganizationId() { return organizationId; }
    public String getPublicId() { return publicId; }
    public String getUnitCode() { return unitCode; }
    public String getUnitName() { return unitName; }
    public Organization.Status getStatus() { return status; }
    public Instant getCreatedAt() { return createdAt; }
    public Long getRowVersion() { return rowVersion; }
}
