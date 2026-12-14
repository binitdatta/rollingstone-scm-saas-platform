package com.rollingstone.scm.enterprise.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/** A division or profit center inside an organization. */
@Entity
@Table(name = "business_unit")
public class BusinessUnit extends CodedEntity {

    @Column(name = "organization_id", nullable = false)
    private Long organizationId;

    protected BusinessUnit() {
    }

    public BusinessUnit(String tenantId, String code) {
        super(tenantId, code);
    }

    public void update(Long organizationId) {
        this.organizationId = organizationId;
    }

    public Long getOrganizationId() { return organizationId; }

    public interface Repository extends CodedRepository<BusinessUnit> {
        long countByTenantIdAndOrganizationIdAndLifecycleStatus(String tenantId, Long organizationId, GovernedEntity.Lifecycle status);
        java.util.List<BusinessUnit> findByTenantIdAndOrganizationId(String tenantId, Long organizationId);

    }
}
