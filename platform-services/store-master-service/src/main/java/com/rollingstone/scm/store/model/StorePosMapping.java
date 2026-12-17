package com.rollingstone.scm.store.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/** The code a point-of-sale or other system uses for a store. */
@Entity
@Table(name = "store_pos_mapping")
public class StorePosMapping extends GovernedEntity {

    @Column(name = "store_id", nullable = false)
    private Long storeId;

    @Column(name = "source_system", nullable = false)
    private String sourceSystem;

    @Column(name = "external_store_code", nullable = false)
    private String externalStoreCode;

    protected StorePosMapping() {
    }

    public StorePosMapping(String tenantId) {
        super(tenantId);
    }

    public Long getStoreId() { return storeId; }
    public void setStoreId(Long storeId) { this.storeId = storeId; }
    public String getSourceSystem() { return sourceSystem; }
    public void setSourceSystem(String sourceSystem) { this.sourceSystem = sourceSystem; }
    public String getExternalStoreCode() { return externalStoreCode; }
    public void setExternalStoreCode(String externalStoreCode) { this.externalStoreCode = externalStoreCode; }

    public interface Repository extends GovernedRepository<StorePosMapping> {
        java.util.List<StorePosMapping> findByTenantIdAndStoreId(String tenantId, Long storeId);
        java.util.Optional<StorePosMapping> findByTenantIdAndSourceSystemAndExternalStoreCode(String tenantId, String sourceSystem, String externalStoreCode);
        java.util.Optional<StorePosMapping> findByTenantIdAndStoreIdAndSourceSystem(String tenantId, Long storeId, String sourceSystem);
    }
}
