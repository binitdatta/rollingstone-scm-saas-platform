package com.rollingstone.scm.customer.model;

import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.time.LocalDate;

/** How long an account may return goods and whether a return authorization is needed, for a period. */
@Entity
@Table(name = "customer_return_policy")
public class CustomerReturnPolicy extends GovernedEntity {

    @Column(name = "account_id", nullable = false)
    private Long accountId;

    @Column(name = "policy_code", nullable = false)
    private String policyCode;

    @Column(name = "return_days", nullable = false, columnDefinition = "int unsigned")
    private Integer returnDays;

    @Column(name = "authorization_required", nullable = false, columnDefinition = "tinyint unsigned")
    private Boolean authorizationRequired;

    @Convert(converter = CalendarDateConverter.class)
    @Column(name = "valid_from", nullable = false, columnDefinition = "date")
    private LocalDate validFrom;

    @Convert(converter = CalendarDateConverter.class)
    @Column(name = "valid_to", columnDefinition = "date")
    private LocalDate validTo;

    protected CustomerReturnPolicy() {
    }

    public CustomerReturnPolicy(String tenantId) {
        super(tenantId);
    }

    public Long getAccountId() { return accountId; }
    public void setAccountId(Long accountId) { this.accountId = accountId; }
    public String getPolicyCode() { return policyCode; }
    public void setPolicyCode(String policyCode) { this.policyCode = policyCode; }
    public Integer getReturnDays() { return returnDays; }
    public void setReturnDays(Integer returnDays) { this.returnDays = returnDays; }
    public Boolean isAuthorizationRequired() { return authorizationRequired; }
    public void setAuthorizationRequired(Boolean authorizationRequired) { this.authorizationRequired = authorizationRequired; }
    public LocalDate getValidFrom() { return validFrom; }
    public void setValidFrom(LocalDate validFrom) { this.validFrom = validFrom; }
    public LocalDate getValidTo() { return validTo; }
    public void setValidTo(LocalDate validTo) { this.validTo = validTo; }

    public interface Repository extends GovernedRepository<CustomerReturnPolicy> {
        java.util.List<CustomerReturnPolicy> findByTenantIdAndAccountId(String tenantId, Long accountId);
    }
}
