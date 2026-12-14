package com.rollingstone.scm.enterprise.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/** Membership of a facility in a distribution network, with its role (HUB, SPOKE, STORE ...). */
@Entity
@Table(name = "network_facility")
public class NetworkFacility extends GovernedEntity {

    @Column(name = "network_id", nullable = false)
    private Long networkId;

    @Column(name = "facility_id", nullable = false)
    private Long facilityId;

    @Column(name = "network_role", nullable = false, length = 64)
    private String networkRole;

    protected NetworkFacility() {
    }

    public NetworkFacility(String tenantId) {
        super(tenantId);
    }

    public void update(Long networkId, Long facilityId, String networkRole) {
        this.networkId = networkId;
        this.facilityId = facilityId;
        this.networkRole = networkRole;
    }

    public Long getNetworkId() { return networkId; }
    public Long getFacilityId() { return facilityId; }
    public String getNetworkRole() { return networkRole; }

    public interface Repository extends GovernedRepository<NetworkFacility> {
        java.util.Optional<NetworkFacility> findByTenantIdAndNetworkIdAndFacilityId(String tenantId, Long networkId, Long facilityId);
        long countByTenantIdAndNetworkIdAndLifecycleStatus(String tenantId, Long networkId, GovernedEntity.Lifecycle status);
        long countByTenantIdAndFacilityIdAndLifecycleStatus(String tenantId, Long facilityId, GovernedEntity.Lifecycle status);
        java.util.List<NetworkFacility> findByTenantIdAndNetworkId(String tenantId, Long networkId);
        java.util.List<NetworkFacility> findByTenantIdAndFacilityId(String tenantId, Long facilityId);

    }
}
