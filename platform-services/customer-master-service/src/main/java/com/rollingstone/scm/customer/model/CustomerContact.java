package com.rollingstone.scm.customer.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/** A person to talk to at the customer. Name, e-mail and phone are personal data: redacted in history and events. */
@Entity
@Table(name = "customer_contact")
public class CustomerContact extends GovernedEntity {

    @Column(name = "customer_id", nullable = false)
    private Long customerId;

    @Column(name = "contact_code", nullable = false)
    private String contactCode;

    @Column(name = "contact_name", nullable = false)
    private String contactName;

    @Column(name = "email")
    private String email;

    @Column(name = "phone")
    private String phone;

    @Column(name = "contact_role", nullable = false)
    private String contactRole;

    protected CustomerContact() {
    }

    public CustomerContact(String tenantId) {
        super(tenantId);
    }

    public Long getCustomerId() { return customerId; }
    public void setCustomerId(Long customerId) { this.customerId = customerId; }
    public String getContactCode() { return contactCode; }
    public void setContactCode(String contactCode) { this.contactCode = contactCode; }
    public String getContactName() { return contactName; }
    public void setContactName(String contactName) { this.contactName = contactName; }
    public String getEmail() { return email; }
    public void setEmail(String email) { this.email = email; }
    public String getPhone() { return phone; }
    public void setPhone(String phone) { this.phone = phone; }
    public String getContactRole() { return contactRole; }
    public void setContactRole(String contactRole) { this.contactRole = contactRole; }

    public interface Repository extends GovernedRepository<CustomerContact> {
        java.util.Optional<CustomerContact> findByTenantIdAndCustomerIdAndContactCode(String tenantId, Long customerId, String contactCode);
        java.util.List<CustomerContact> findByTenantIdAndCustomerId(String tenantId, Long customerId);
    }
}
