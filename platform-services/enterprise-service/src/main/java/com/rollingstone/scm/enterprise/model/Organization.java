package com.rollingstone.scm.enterprise.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/** A unit of the operating hierarchy (division, region, ...); a tree per enterprise via parent. */
@Entity
@Table(name = "organization")
public class Organization extends CodedEntity {

    @Column(name = "enterprise_id", nullable = false)
    private Long enterpriseId;

    @Column(name = "legal_entity_id")
    private Long legalEntityId;

    @Column(name = "organization_type_id", nullable = false)
    private Long organizationTypeId;

    @Column(name = "parent_id")
    private Long parentId;

    protected Organization() {
    }

    public Organization(String tenantId, String code) {
        super(tenantId, code);
    }

    public void update(Long enterpriseId, Long legalEntityId, Long organizationTypeId, Long parentId) {
        this.enterpriseId = enterpriseId;
        this.legalEntityId = legalEntityId;
        this.organizationTypeId = organizationTypeId;
        this.parentId = parentId;
    }

    public Long getEnterpriseId() { return enterpriseId; }
    public Long getLegalEntityId() { return legalEntityId; }
    public Long getOrganizationTypeId() { return organizationTypeId; }
    public Long getParentId() { return parentId; }

    public interface Repository extends CodedRepository<Organization> {
        long countByTenantIdAndEnterpriseIdAndLifecycleStatus(String tenantId, Long enterpriseId, GovernedEntity.Lifecycle status);
        long countByTenantIdAndLegalEntityIdAndLifecycleStatus(String tenantId, Long legalEntityId, GovernedEntity.Lifecycle status);
        long countByTenantIdAndOrganizationTypeIdAndLifecycleStatus(String tenantId, Long organizationTypeId, GovernedEntity.Lifecycle status);
        long countByTenantIdAndParentIdAndLifecycleStatus(String tenantId, Long parentId, GovernedEntity.Lifecycle status);
        java.util.List<Organization> findByTenantIdAndEnterpriseId(String tenantId, Long enterpriseId);

    }
}
