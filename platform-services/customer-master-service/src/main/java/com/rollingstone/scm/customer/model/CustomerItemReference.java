package com.rollingstone.scm.customer.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/** The customer's own code for one of our items on an account (what their purchase orders say). */
@Entity
@Table(name = "customer_item_reference")
public class CustomerItemReference extends GovernedEntity {

    @Column(name = "account_id", nullable = false)
    private Long accountId;

    @Column(name = "item_ref", nullable = false)
    private String itemRef;

    @Column(name = "customer_item_code", nullable = false)
    private String customerItemCode;

    @Column(name = "customer_uom_code")
    private String customerUomCode;

    protected CustomerItemReference() {
    }

    public CustomerItemReference(String tenantId) {
        super(tenantId);
    }

    public Long getAccountId() { return accountId; }
    public void setAccountId(Long accountId) { this.accountId = accountId; }
    public String getItemRef() { return itemRef; }
    public void setItemRef(String itemRef) { this.itemRef = itemRef; }
    public String getCustomerItemCode() { return customerItemCode; }
    public void setCustomerItemCode(String customerItemCode) { this.customerItemCode = customerItemCode; }
    public String getCustomerUomCode() { return customerUomCode; }
    public void setCustomerUomCode(String customerUomCode) { this.customerUomCode = customerUomCode; }

    public interface Repository extends GovernedRepository<CustomerItemReference> {
        java.util.Optional<CustomerItemReference> findByTenantIdAndAccountIdAndCustomerItemCode(String tenantId, Long accountId, String customerItemCode);
        java.util.List<CustomerItemReference> findByTenantIdAndAccountId(String tenantId, Long accountId);
    }
}
