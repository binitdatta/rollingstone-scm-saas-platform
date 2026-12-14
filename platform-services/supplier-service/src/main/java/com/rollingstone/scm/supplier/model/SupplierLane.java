package com.rollingstone.scm.supplier.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/** How goods travel from a supplier site to one of the tenant's facilities: transit days and the incoterm. */
@Entity
@Table(name = "supplier_lane")
public class SupplierLane extends GovernedEntity {

    @Column(name = "supplier_item_site_id", nullable = false)
    private Long supplierItemSiteId;

    @Column(name = "destination_facility_ref", nullable = false)
    private String destinationFacilityRef;

    @Column(name = "transit_days", nullable = false, columnDefinition = "int unsigned")
    private Integer transitDays;

    @Column(name = "incoterm_code", nullable = false)
    private String incotermCode;

    protected SupplierLane() {
    }

    public SupplierLane(String tenantId) {
        super(tenantId);
    }

    public void update(Long supplierItemSiteId, String destinationFacilityRef, Integer transitDays, String incotermCode) {
        this.supplierItemSiteId = supplierItemSiteId;
        this.destinationFacilityRef = destinationFacilityRef;
        this.transitDays = transitDays;
        this.incotermCode = incotermCode;
    }

    public Long getSupplierItemSiteId() { return supplierItemSiteId; }
    public String getDestinationFacilityRef() { return destinationFacilityRef; }
    public Integer getTransitDays() { return transitDays; }
    public String getIncotermCode() { return incotermCode; }

    public interface Repository extends GovernedRepository<SupplierLane> {
        java.util.Optional<SupplierLane> findByTenantIdAndSupplierItemSiteIdAndDestinationFacilityRef(String tenantId, Long itemSiteId, String facility);
        java.util.List<SupplierLane> findByTenantIdAndSupplierItemSiteId(String tenantId, Long itemSiteId);
        long countByTenantIdAndSupplierItemSiteIdAndLifecycleStatus(String tenantId, Long itemSiteId, GovernedEntity.Lifecycle status);
    }
}
