package com.rollingstone.scm.customer.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

/** The role an address plays for an account (ship-to, bill-to, sold-to, return-to), one default per role. */
@Entity
@Table(name = "account_address")
public class AccountAddress extends GovernedEntity {

    public enum AddressRole { SHIP_TO, BILL_TO, SOLD_TO, RETURN_TO }

    @Column(name = "customer_id", nullable = false)
    private Long customerId;

    @Column(name = "account_id", nullable = false)
    private Long accountId;

    @Column(name = "address_id", nullable = false)
    private Long addressId;

    @Enumerated(EnumType.STRING)
    @Column(name = "address_role", nullable = false)
    private AddressRole addressRole;

    @Column(name = "is_default", nullable = false, columnDefinition = "tinyint unsigned")
    private Boolean isDefault;

    protected AccountAddress() {
    }

    public AccountAddress(String tenantId) {
        super(tenantId);
    }

    public Long getCustomerId() { return customerId; }
    public void setCustomerId(Long customerId) { this.customerId = customerId; }
    public Long getAccountId() { return accountId; }
    public void setAccountId(Long accountId) { this.accountId = accountId; }
    public Long getAddressId() { return addressId; }
    public void setAddressId(Long addressId) { this.addressId = addressId; }
    public AddressRole getAddressRole() { return addressRole; }
    public void setAddressRole(AddressRole addressRole) { this.addressRole = addressRole; }
    public Boolean isDefault() { return isDefault; }
    public void setIsDefault(Boolean isDefault) { this.isDefault = isDefault; }

    public interface Repository extends GovernedRepository<AccountAddress> {
        java.util.List<AccountAddress> findByTenantIdAndAccountId(String tenantId, Long accountId);
        java.util.List<AccountAddress> findByTenantIdAndAddressId(String tenantId, Long addressId);
    }
}
