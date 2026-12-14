package com.rollingstone.scm.supplier.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/** A shipping, billing, remittance or registered address of a supplier, optionally of one of its sites. */
@Entity
@Table(name = "supplier_address")
public class SupplierAddress extends GovernedEntity {

    @Column(name = "supplier_id", nullable = false)
    private Long supplierId;

    @Column(name = "site_id")
    private Long siteId;

    @Column(name = "address_type", nullable = false)
    private String addressType;

    @Column(name = "line1", nullable = false)
    private String line1;

    @Column(name = "line2")
    private String line2;

    @Column(name = "city", nullable = false)
    private String city;

    @Column(name = "subdivision")
    private String subdivision;

    @Column(name = "postal_code")
    private String postalCode;

    @Column(name = "country_code", nullable = false, columnDefinition = "char(2)")
    private String countryCode;

    protected SupplierAddress() {
    }

    public SupplierAddress(String tenantId) {
        super(tenantId);
    }

    public void update(Long supplierId, Long siteId, String addressType, String line1, String line2, String city, String subdivision, String postalCode, String countryCode) {
        this.supplierId = supplierId;
        this.siteId = siteId;
        this.addressType = addressType;
        this.line1 = line1;
        this.line2 = line2;
        this.city = city;
        this.subdivision = subdivision;
        this.postalCode = postalCode;
        this.countryCode = countryCode;
    }

    public Long getSupplierId() { return supplierId; }
    public Long getSiteId() { return siteId; }
    public String getAddressType() { return addressType; }
    public String getLine1() { return line1; }
    public String getLine2() { return line2; }
    public String getCity() { return city; }
    public String getSubdivision() { return subdivision; }
    public String getPostalCode() { return postalCode; }
    public String getCountryCode() { return countryCode; }

    public interface Repository extends GovernedRepository<SupplierAddress> {
        java.util.List<SupplierAddress> findByTenantIdAndSupplierId(String tenantId, Long supplierId);
        long countByTenantIdAndSupplierIdAndLifecycleStatus(String tenantId, Long supplierId, GovernedEntity.Lifecycle status);
        long countByTenantIdAndSupplierIdAndLifecycleStatusIn(String tenantId, Long supplierId, java.util.Collection<GovernedEntity.Lifecycle> statuses);
        long countByTenantIdAndSiteIdAndLifecycleStatus(String tenantId, Long siteId, GovernedEntity.Lifecycle status);
    }
}
