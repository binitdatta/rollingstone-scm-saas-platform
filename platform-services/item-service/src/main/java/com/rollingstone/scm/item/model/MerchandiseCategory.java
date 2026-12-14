package com.rollingstone.scm.item.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/** A node of the merchandise hierarchy (department > category > class); products hang on leaves. */
@Entity
@Table(name = "merchandise_category")
public class MerchandiseCategory extends CodedEntity {

    @Column(name = "parent_id")
    private Long parentId;

    protected MerchandiseCategory() {
    }

    public MerchandiseCategory(String tenantId, String code) {
        super(tenantId, code);
    }

    public void update(Long parentId) {
        this.parentId = parentId;
    }

    public Long getParentId() { return parentId; }

    public interface Repository extends CodedRepository<MerchandiseCategory> {
        long countByTenantIdAndParentIdAndLifecycleStatus(String tenantId, Long parentId, GovernedEntity.Lifecycle status);
        long countByTenantIdAndParentIdAndLifecycleStatusIn(String tenantId, Long parentId, java.util.Collection<GovernedEntity.Lifecycle> statuses);
        java.util.List<MerchandiseCategory> findByTenantId(String tenantId);
    }
}
