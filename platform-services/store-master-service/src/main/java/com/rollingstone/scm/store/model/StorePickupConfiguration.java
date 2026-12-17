package com.rollingstone.scm.store.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/** How customers collect orders at a store: staging area, how long orders wait, how they prove who they are, curbside spaces. One per store. */
@Entity
@Table(name = "store_pickup_configuration")
public class StorePickupConfiguration extends GovernedEntity {

    @Column(name = "store_id", nullable = false)
    private Long storeId;

    @Column(name = "staging_area_id", nullable = false)
    private Long stagingAreaId;

    @Column(name = "hold_hours", nullable = false, columnDefinition = "int unsigned")
    private Integer holdHours;

    @Column(name = "verification_method", nullable = false)
    private String verificationMethod;

    @Column(name = "curbside_spaces", nullable = false, columnDefinition = "int unsigned")
    private Integer curbsideSpaces;

    protected StorePickupConfiguration() {
    }

    public StorePickupConfiguration(String tenantId) {
        super(tenantId);
    }

    public Long getStoreId() { return storeId; }
    public void setStoreId(Long storeId) { this.storeId = storeId; }
    public Long getStagingAreaId() { return stagingAreaId; }
    public void setStagingAreaId(Long stagingAreaId) { this.stagingAreaId = stagingAreaId; }
    public Integer getHoldHours() { return holdHours; }
    public void setHoldHours(Integer holdHours) { this.holdHours = holdHours; }
    public String getVerificationMethod() { return verificationMethod; }
    public void setVerificationMethod(String verificationMethod) { this.verificationMethod = verificationMethod; }
    public Integer getCurbsideSpaces() { return curbsideSpaces; }
    public void setCurbsideSpaces(Integer curbsideSpaces) { this.curbsideSpaces = curbsideSpaces; }

    public interface Repository extends GovernedRepository<StorePickupConfiguration> {
        java.util.Optional<StorePickupConfiguration> findByTenantIdAndStoreId(String tenantId, Long storeId);
        java.util.List<StorePickupConfiguration> findByTenantIdAndStagingAreaId(String tenantId, Long stagingAreaId);
    }
}
