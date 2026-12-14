package com.rollingstone.scm.enterprise.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/** A person or desk to contact at a facility (site manager, dock office, ...). */
@Entity
@Table(name = "facility_contact")
public class FacilityContact extends GovernedEntity {

    @Column(name = "facility_id", nullable = false)
    private Long facilityId;

    @Column(name = "contact_role", nullable = false, length = 64)
    private String contactRole;

    @Column(name = "display_name", nullable = false, length = 200)
    private String displayName;

    @Column(name = "email", length = 254)
    private String email;

    @Column(name = "phone", length = 40)
    private String phone;

    protected FacilityContact() {
    }

    public FacilityContact(String tenantId) {
        super(tenantId);
    }

    public void update(Long facilityId, String contactRole, String displayName, String email, String phone) {
        this.facilityId = facilityId;
        this.contactRole = contactRole;
        this.displayName = displayName;
        this.email = email;
        this.phone = phone;
    }

    public Long getFacilityId() { return facilityId; }
    public String getContactRole() { return contactRole; }
    public String getDisplayName() { return displayName; }
    public String getEmail() { return email; }
    public String getPhone() { return phone; }

    public interface Repository extends GovernedRepository<FacilityContact> {
        java.util.List<FacilityContact> findByTenantIdAndFacilityId(String tenantId, Long facilityId);

    }
}
