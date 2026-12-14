package com.rollingstone.scm.enterprise.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/** A named set of facilities that work together (e.g. the US grocery network). */
@Entity
@Table(name = "distribution_network")
public class DistributionNetwork extends CodedEntity {

    @Column(name = "enterprise_id", nullable = false)
    private Long enterpriseId;

    protected DistributionNetwork() {
    }

    public DistributionNetwork(String tenantId, String code) {
        super(tenantId, code);
    }

    public void update(Long enterpriseId) {
        this.enterpriseId = enterpriseId;
    }

    public Long getEnterpriseId() { return enterpriseId; }

    public interface Repository extends CodedRepository<DistributionNetwork> {
        java.util.List<DistributionNetwork> findByTenantIdAndEnterpriseId(String tenantId, Long enterpriseId);

        long countByTenantIdAndEnterpriseIdAndLifecycleStatus(String tenantId, Long enterpriseId, GovernedEntity.Lifecycle status);

    }
}
