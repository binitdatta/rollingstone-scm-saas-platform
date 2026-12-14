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

/**
 * Enterprise / legal entity / division hierarchy inside one tenant (MDM-002, MDM-003, MDM-005).
 *
 * <p>The parent reference is a plain id, not a JPA association: the composite foreign key
 * {@code (tenant_id, parent_organization_id)} guarantees in the database that a parent always belongs to the same
 * tenant, which an object graph cannot guarantee on its own.</p>
 */
@Entity
@Table(name = "organization")
public class Organization {

    public enum Type { ENTERPRISE, LEGAL_ENTITY, DIVISION }

    public enum Status { ACTIVE, INACTIVE }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "organization_id")
    private Long id;

    @Column(name = "tenant_id", nullable = false, updatable = false)
    private Long tenantId;

    @Column(name = "public_id", nullable = false, updatable = false, columnDefinition = "char(36)", length = 36)
    private String publicId;

    @Column(name = "parent_organization_id")
    private Long parentOrganizationId;

    @Column(name = "organization_code", nullable = false, updatable = false, length = 64)
    private String organizationCode;

    @Column(name = "organization_name", nullable = false, length = 200)
    private String organizationName;

    @Enumerated(EnumType.STRING)
    @Column(name = "organization_type", nullable = false)
    private Type organizationType;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false)
    private Status status;

    @Column(name = "tax_identifier", length = 100)
    private String taxIdentifier;

    @Column(name = "country_code", columnDefinition = "char(2)", length = 2)
    private String countryCode;

    @Generated(event = EventType.INSERT)
    @Column(name = "created_at", insertable = false, updatable = false)
    private Instant createdAt;

    @Generated(event = {EventType.INSERT, EventType.UPDATE})
    @Column(name = "updated_at", insertable = false, updatable = false)
    private Instant updatedAt;

    @Version
    @Column(name = "row_version", nullable = false)
    private Long rowVersion;

    protected Organization() {
    }

    public Organization(Long tenantId, String publicId, Long parentOrganizationId, String organizationCode,
                        String organizationName, Type organizationType, String taxIdentifier, String countryCode) {
        this.tenantId = tenantId;
        this.publicId = publicId;
        this.parentOrganizationId = parentOrganizationId;
        this.organizationCode = organizationCode;
        this.organizationName = organizationName;
        this.organizationType = organizationType;
        this.taxIdentifier = taxIdentifier;
        this.countryCode = countryCode;
        this.status = Status.ACTIVE;
    }

    public void update(Long parentOrganizationId, String organizationName, Type organizationType, Status status,
                       String taxIdentifier, String countryCode) {
        this.parentOrganizationId = parentOrganizationId;
        this.organizationName = organizationName;
        this.organizationType = organizationType;
        this.status = status;
        this.taxIdentifier = taxIdentifier;
        this.countryCode = countryCode;
    }

    public Long getId() { return id; }
    public Long getTenantId() { return tenantId; }
    public String getPublicId() { return publicId; }
    public Long getParentOrganizationId() { return parentOrganizationId; }
    public String getOrganizationCode() { return organizationCode; }
    public String getOrganizationName() { return organizationName; }
    public Type getOrganizationType() { return organizationType; }
    public Status getStatus() { return status; }
    public String getTaxIdentifier() { return taxIdentifier; }
    public String getCountryCode() { return countryCode; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
    public Long getRowVersion() { return rowVersion; }
}
