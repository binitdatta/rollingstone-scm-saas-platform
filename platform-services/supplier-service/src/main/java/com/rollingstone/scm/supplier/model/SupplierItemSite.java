package com.rollingstone.scm.supplier.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/** Where a supplier makes or ships an item from: the site, the country of origin and the production and handling lead time. */
@Entity
@Table(name = "supplier_item_site")
public class SupplierItemSite extends GovernedEntity {

    @Column(name = "supplier_id", nullable = false)
    private Long supplierId;

    @Column(name = "supplier_item_id", nullable = false)
    private Long supplierItemId;

    @Column(name = "site_id", nullable = false)
    private Long siteId;

    @Column(name = "origin_country", nullable = false, columnDefinition = "char(2)")
    private String originCountry;

    @Column(name = "production_lead_days", nullable = false, columnDefinition = "int unsigned")
    private Integer productionLeadDays;

    @Column(name = "handling_lead_days", nullable = false, columnDefinition = "int unsigned")
    private Integer handlingLeadDays;

    protected SupplierItemSite() {
    }

    public SupplierItemSite(String tenantId) {
        super(tenantId);
    }

    public void update(Long supplierId, Long supplierItemId, Long siteId, String originCountry, Integer productionLeadDays, Integer handlingLeadDays) {
        this.supplierId = supplierId;
        this.supplierItemId = supplierItemId;
        this.siteId = siteId;
        this.originCountry = originCountry;
        this.productionLeadDays = productionLeadDays;
        this.handlingLeadDays = handlingLeadDays;
    }

    public Long getSupplierId() { return supplierId; }
    public Long getSupplierItemId() { return supplierItemId; }
    public Long getSiteId() { return siteId; }
    public String getOriginCountry() { return originCountry; }
    public Integer getProductionLeadDays() { return productionLeadDays; }
    public Integer getHandlingLeadDays() { return handlingLeadDays; }

    public interface Repository extends GovernedRepository<SupplierItemSite> {
        java.util.Optional<SupplierItemSite> findByTenantIdAndSupplierItemIdAndSiteId(String tenantId, Long supplierItemId, Long siteId);
        java.util.List<SupplierItemSite> findByTenantIdAndSupplierItemId(String tenantId, Long supplierItemId);
        long countByTenantIdAndSupplierItemIdAndLifecycleStatus(String tenantId, Long supplierItemId, GovernedEntity.Lifecycle status);
        long countByTenantIdAndSiteIdAndLifecycleStatus(String tenantId, Long siteId, GovernedEntity.Lifecycle status);
        java.util.List<SupplierItemSite> findByTenantIdAndSupplierId(String tenantId, Long supplierId);
        long countByTenantIdAndSupplierIdAndLifecycleStatus(String tenantId, Long supplierId, GovernedEntity.Lifecycle status);
        long countByTenantIdAndSupplierIdAndLifecycleStatusIn(String tenantId, Long supplierId, java.util.Collection<GovernedEntity.Lifecycle> statuses);
    }
}
