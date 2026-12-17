package com.rollingstone.scm.store.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/** Postal codes (by prefix) a store serves for an order service, and how strongly it is preferred there. */
@Entity
@Table(name = "store_service_region")
public class StoreServiceRegion extends GovernedEntity {

    @Column(name = "store_id", nullable = false)
    private Long storeId;

    @Column(name = "country_code", nullable = false, columnDefinition = "char(2)")
    private String countryCode;

    @Column(name = "postal_prefix", nullable = false)
    private String postalPrefix;

    @Column(name = "service_type", nullable = false)
    private String serviceType;

    @Column(name = "priority", nullable = false, columnDefinition = "int unsigned")
    private Integer priority;

    protected StoreServiceRegion() {
    }

    public StoreServiceRegion(String tenantId) {
        super(tenantId);
    }

    public Long getStoreId() { return storeId; }
    public void setStoreId(Long storeId) { this.storeId = storeId; }
    public String getCountryCode() { return countryCode; }
    public void setCountryCode(String countryCode) { this.countryCode = countryCode; }
    public String getPostalPrefix() { return postalPrefix; }
    public void setPostalPrefix(String postalPrefix) { this.postalPrefix = postalPrefix; }
    public String getServiceType() { return serviceType; }
    public void setServiceType(String serviceType) { this.serviceType = serviceType; }
    public Integer getPriority() { return priority; }
    public void setPriority(Integer priority) { this.priority = priority; }

    public interface Repository extends GovernedRepository<StoreServiceRegion> {
        java.util.List<StoreServiceRegion> findByTenantIdAndStoreId(String tenantId, Long storeId);
        java.util.List<StoreServiceRegion> findByTenantIdAndCountryCode(String tenantId, String countryCode);
    }
}
