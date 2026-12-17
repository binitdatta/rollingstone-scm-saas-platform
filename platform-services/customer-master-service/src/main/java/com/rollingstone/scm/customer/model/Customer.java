package com.rollingstone.scm.customer.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

/** Every party the tenant sells to: a person, a business or a public body. Addressed by its code. */
@Entity
@Table(name = "customer")
public class Customer extends GovernedEntity {

    public enum CustomerType { PERSON, BUSINESS, GOVERNMENT }

    public enum Status { PENDING, ACTIVE, BLOCKED, CLOSED }

    @Column(name = "code", nullable = false, updatable = false)
    private String code;

    @Enumerated(EnumType.STRING)
    @Column(name = "customer_type", nullable = false)
    private CustomerType customerType;

    @Column(name = "display_name", nullable = false)
    private String displayName;

    @Column(name = "legal_name")
    private String legalName;

    @Column(name = "group_id")
    private Long groupId;

    @Column(name = "external_party_ref")
    private String externalPartyRef;

    @Column(name = "default_currency", nullable = false, columnDefinition = "char(3)")
    private String defaultCurrency;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false)
    private Status status;

    protected Customer() {
    }

    public Customer(String tenantId, String code) {
        super(tenantId);
        this.code = code;
    }

    public String getCode() { return code; }
    public CustomerType getCustomerType() { return customerType; }
    public void setCustomerType(CustomerType customerType) { this.customerType = customerType; }
    public String getDisplayName() { return displayName; }
    public void setDisplayName(String displayName) { this.displayName = displayName; }
    public String getLegalName() { return legalName; }
    public void setLegalName(String legalName) { this.legalName = legalName; }
    public Long getGroupId() { return groupId; }
    public void setGroupId(Long groupId) { this.groupId = groupId; }
    public String getExternalPartyRef() { return externalPartyRef; }
    public void setExternalPartyRef(String externalPartyRef) { this.externalPartyRef = externalPartyRef; }
    public String getDefaultCurrency() { return defaultCurrency; }
    public void setDefaultCurrency(String defaultCurrency) { this.defaultCurrency = defaultCurrency; }
    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }

    public interface Repository extends GovernedRepository<Customer> {
        java.util.Optional<Customer> findByTenantIdAndCode(String tenantId, String code);
        boolean existsByTenantIdAndCode(String tenantId, String code);
        long countByTenantIdAndGroupIdAndLifecycleStatus(String tenantId, Long groupId, GovernedEntity.Lifecycle status);
        @org.springframework.data.jpa.repository.Query("select e from Customer e where e.tenantId = :tenantId"
                + " and (:status is null or e.lifecycleStatus = :status)"
                + " and (:q is null or lower(e.code) like :q or lower(e.displayName) like :q)")
        org.springframework.data.domain.Page<Customer> search(@org.springframework.data.repository.query.Param("tenantId") String tenantId,
                @org.springframework.data.repository.query.Param("status") GovernedEntity.Lifecycle status,
                @org.springframework.data.repository.query.Param("q") String q, org.springframework.data.domain.Pageable pageable);
    }
}
