package com.rollingstone.scm.supplier.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

/** A site of a supplier: factory, warehouse or office. Its code is unique within the supplier. */
@Entity
@Table(name = "supplier_site")
public class SupplierSite extends GovernedEntity {

    public enum SiteType { MANUFACTURING, WAREHOUSE, OFFICE, OTHER }

    @Column(name = "supplier_id", nullable = false)
    private Long supplierId;

    @Column(name = "code", nullable = false)
    private String code;

    @Column(name = "name", nullable = false)
    private String name;

    @Enumerated(EnumType.STRING)
    @Column(name = "site_type", nullable = false)
    private SiteType siteType;

    @Column(name = "time_zone", nullable = false)
    private String timeZone;

    protected SupplierSite() {
    }

    public SupplierSite(String tenantId) {
        super(tenantId);
    }

    public void update(Long supplierId, String code, String name, SiteType siteType, String timeZone) {
        this.supplierId = supplierId;
        this.code = code;
        this.name = name;
        this.siteType = siteType;
        this.timeZone = timeZone;
    }

    public Long getSupplierId() { return supplierId; }
    public String getCode() { return code; }
    public String getName() { return name; }
    public SiteType getSiteType() { return siteType; }
    public String getTimeZone() { return timeZone; }

    public interface Repository extends GovernedRepository<SupplierSite> {
        java.util.Optional<SupplierSite> findByTenantIdAndSupplierIdAndCode(String tenantId, Long supplierId, String code);
        java.util.List<SupplierSite> findByTenantIdAndSupplierId(String tenantId, Long supplierId);
        long countByTenantIdAndSupplierIdAndLifecycleStatus(String tenantId, Long supplierId, GovernedEntity.Lifecycle status);
        long countByTenantIdAndSupplierIdAndLifecycleStatusIn(String tenantId, Long supplierId, java.util.Collection<GovernedEntity.Lifecycle> statuses);
    }
}
