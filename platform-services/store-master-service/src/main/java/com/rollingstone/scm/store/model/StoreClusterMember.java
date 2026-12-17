package com.rollingstone.scm.store.model;

import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.time.LocalDate;

/** A store in a cluster for a period. */
@Entity
@Table(name = "store_cluster_member")
public class StoreClusterMember extends GovernedEntity {

    @Column(name = "cluster_id", nullable = false)
    private Long clusterId;

    @Column(name = "store_id", nullable = false)
    private Long storeId;

    @Convert(converter = CalendarDateConverter.class)
    @Column(name = "valid_from", nullable = false, columnDefinition = "date")
    private LocalDate validFrom;

    @Convert(converter = CalendarDateConverter.class)
    @Column(name = "valid_to", columnDefinition = "date")
    private LocalDate validTo;

    protected StoreClusterMember() {
    }

    public StoreClusterMember(String tenantId) {
        super(tenantId);
    }

    public Long getClusterId() { return clusterId; }
    public void setClusterId(Long clusterId) { this.clusterId = clusterId; }
    public Long getStoreId() { return storeId; }
    public void setStoreId(Long storeId) { this.storeId = storeId; }
    public LocalDate getValidFrom() { return validFrom; }
    public void setValidFrom(LocalDate validFrom) { this.validFrom = validFrom; }
    public LocalDate getValidTo() { return validTo; }
    public void setValidTo(LocalDate validTo) { this.validTo = validTo; }

    public interface Repository extends GovernedRepository<StoreClusterMember> {
        java.util.List<StoreClusterMember> findByTenantIdAndClusterId(String tenantId, Long clusterId);
        java.util.List<StoreClusterMember> findByTenantIdAndStoreId(String tenantId, Long storeId);
    }
}
