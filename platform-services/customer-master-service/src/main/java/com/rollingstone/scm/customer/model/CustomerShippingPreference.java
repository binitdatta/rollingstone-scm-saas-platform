package com.rollingstone.scm.customer.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/** How an account wants to be shipped to: carrier and service, ship complete, instructions. One per account. */
@Entity
@Table(name = "customer_shipping_preference")
public class CustomerShippingPreference extends GovernedEntity {

    @Column(name = "account_id", nullable = false)
    private Long accountId;

    @Column(name = "carrier_ref")
    private String carrierRef;

    @Column(name = "service_ref")
    private String serviceRef;

    @Column(name = "ship_complete", nullable = false, columnDefinition = "tinyint unsigned")
    private Boolean shipComplete;

    @Column(name = "shipping_instruction")
    private String shippingInstruction;

    protected CustomerShippingPreference() {
    }

    public CustomerShippingPreference(String tenantId) {
        super(tenantId);
    }

    public Long getAccountId() { return accountId; }
    public void setAccountId(Long accountId) { this.accountId = accountId; }
    public String getCarrierRef() { return carrierRef; }
    public void setCarrierRef(String carrierRef) { this.carrierRef = carrierRef; }
    public String getServiceRef() { return serviceRef; }
    public void setServiceRef(String serviceRef) { this.serviceRef = serviceRef; }
    public Boolean isShipComplete() { return shipComplete; }
    public void setShipComplete(Boolean shipComplete) { this.shipComplete = shipComplete; }
    public String getShippingInstruction() { return shippingInstruction; }
    public void setShippingInstruction(String shippingInstruction) { this.shippingInstruction = shippingInstruction; }

    public interface Repository extends GovernedRepository<CustomerShippingPreference> {
        java.util.List<CustomerShippingPreference> findByTenantIdAndAccountId(String tenantId, Long accountId);
    }
}
