package com.rollingstone.scm.store.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/**
 * A group of stores planned alike: a region, a price zone, a planogram or climate group. A store belongs to at most one
 * cluster of each type at a time. The tenant's own (not in the template).
 */
@Entity
@Table(name = "store_cluster")
public class StoreCluster extends CodedEntity {

    @Column(name = "cluster_type", nullable = false, length = 64)
    private String clusterType;

    protected StoreCluster() {
    }

    public StoreCluster(String tenantId, String code) {
        super(tenantId, code);
    }

    public String getClusterType() { return clusterType; }
    public void setClusterType(String clusterType) { this.clusterType = clusterType; }

    public interface Repository extends CodedRepository<StoreCluster> {
    }
}
