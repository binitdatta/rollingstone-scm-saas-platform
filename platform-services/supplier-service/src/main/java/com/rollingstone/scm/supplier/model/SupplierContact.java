package com.rollingstone.scm.supplier.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/** A person at a supplier to talk to: commercial, escalation, quality, logistics or finance. */
@Entity
@Table(name = "supplier_contact")
public class SupplierContact extends GovernedEntity {

    @Column(name = "supplier_id", nullable = false)
    private Long supplierId;

    @Column(name = "site_id")
    private Long siteId;

    @Column(name = "contact_role", nullable = false)
    private String contactRole;

    @Column(name = "name", nullable = false)
    private String name;

    @Column(name = "email")
    private String email;

    @Column(name = "phone")
    private String phone;

    protected SupplierContact() {
    }

    public SupplierContact(String tenantId) {
        super(tenantId);
    }

    public void update(Long supplierId, Long siteId, String contactRole, String name, String email, String phone) {
        this.supplierId = supplierId;
        this.siteId = siteId;
        this.contactRole = contactRole;
        this.name = name;
        this.email = email;
        this.phone = phone;
    }

    public Long getSupplierId() { return supplierId; }
    public Long getSiteId() { return siteId; }
    public String getContactRole() { return contactRole; }
    public String getName() { return name; }
    public String getEmail() { return email; }
    public String getPhone() { return phone; }

    public interface Repository extends GovernedRepository<SupplierContact> {
        java.util.List<SupplierContact> findByTenantIdAndSupplierId(String tenantId, Long supplierId);
        long countByTenantIdAndSupplierIdAndLifecycleStatus(String tenantId, Long supplierId, GovernedEntity.Lifecycle status);
        long countByTenantIdAndSupplierIdAndLifecycleStatusIn(String tenantId, Long supplierId, java.util.Collection<GovernedEntity.Lifecycle> statuses);
        long countByTenantIdAndSiteIdAndLifecycleStatus(String tenantId, Long siteId, GovernedEntity.Lifecycle status);
    }
}
