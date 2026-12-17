package com.rollingstone.scm.store.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/** A person or desk at a store (manager, receiving, pickup desk). Name, e-mail and phone are redacted in history and events. */
@Entity
@Table(name = "store_contact")
public class StoreContact extends GovernedEntity {

    @Column(name = "store_id", nullable = false)
    private Long storeId;

    @Column(name = "contact_role", nullable = false)
    private String contactRole;

    @Column(name = "contact_name", nullable = false)
    private String contactName;

    @Column(name = "email")
    private String email;

    @Column(name = "phone")
    private String phone;

    protected StoreContact() {
    }

    public StoreContact(String tenantId) {
        super(tenantId);
    }

    public Long getStoreId() { return storeId; }
    public void setStoreId(Long storeId) { this.storeId = storeId; }
    public String getContactRole() { return contactRole; }
    public void setContactRole(String contactRole) { this.contactRole = contactRole; }
    public String getContactName() { return contactName; }
    public void setContactName(String contactName) { this.contactName = contactName; }
    public String getEmail() { return email; }
    public void setEmail(String email) { this.email = email; }
    public String getPhone() { return phone; }
    public void setPhone(String phone) { this.phone = phone; }

    public interface Repository extends GovernedRepository<StoreContact> {
        java.util.List<StoreContact> findByTenantIdAndStoreId(String tenantId, Long storeId);
    }
}
