package com.rollingstone.scm.enterprise.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/** Where costs are booked; mapped to the finance system's code. */
@Entity
@Table(name = "cost_center")
public class CostCenter extends CodedEntity {

    @Column(name = "business_unit_id", nullable = false)
    private Long businessUnitId;

    @Column(name = "external_finance_code", length = 100)
    private String externalFinanceCode;

    protected CostCenter() {
    }

    public CostCenter(String tenantId, String code) {
        super(tenantId, code);
    }

    public void update(Long businessUnitId, String externalFinanceCode) {
        this.businessUnitId = businessUnitId;
        this.externalFinanceCode = externalFinanceCode;
    }

    public Long getBusinessUnitId() { return businessUnitId; }
    public String getExternalFinanceCode() { return externalFinanceCode; }

    public interface Repository extends CodedRepository<CostCenter> {
        java.util.Optional<CostCenter> findFirstByTenantIdAndExternalFinanceCode(String tenantId, String externalFinanceCode);

        long countByTenantIdAndBusinessUnitIdAndLifecycleStatus(String tenantId, Long businessUnitId, GovernedEntity.Lifecycle status);
        java.util.List<CostCenter> findByTenantIdAndBusinessUnitId(String tenantId, Long businessUnitId);

    }
}
