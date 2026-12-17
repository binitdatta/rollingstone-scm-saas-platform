package com.rollingstone.scm.carrier.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/** A person or desk to call at a carrier (dispatch, claims, billing). Name, e-mail and phone are redacted in history and events. */
@Entity
@Table(name = "carrier_contact")
public class CarrierContact extends GovernedEntity {

    @Column(name = "carrier_id", nullable = false)
    private Long carrierId;

    @Column(name = "contact_role", nullable = false)
    private String contactRole;

    @Column(name = "contact_name", nullable = false)
    private String contactName;

    @Column(name = "email")
    private String email;

    @Column(name = "phone")
    private String phone;

    protected CarrierContact() {
    }

    public CarrierContact(String tenantId) {
        super(tenantId);
    }

    public Long getCarrierId() { return carrierId; }
    public void setCarrierId(Long carrierId) { this.carrierId = carrierId; }
    public String getContactRole() { return contactRole; }
    public void setContactRole(String contactRole) { this.contactRole = contactRole; }
    public String getContactName() { return contactName; }
    public void setContactName(String contactName) { this.contactName = contactName; }
    public String getEmail() { return email; }
    public void setEmail(String email) { this.email = email; }
    public String getPhone() { return phone; }
    public void setPhone(String phone) { this.phone = phone; }

    public interface Repository extends GovernedRepository<CarrierContact> {
        java.util.List<CarrierContact> findByTenantIdAndCarrierId(String tenantId, Long carrierId);
    }
}
