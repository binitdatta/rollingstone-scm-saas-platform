package com.rollingstone.scm.enterprise.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/** A capability a facility has, with optional configuration (e.g. temperature range). */
@Entity
@Table(name = "facility_capability")
public class FacilityCapability extends GovernedEntity {

    @Column(name = "facility_id", nullable = false)
    private Long facilityId;

    @Column(name = "capability_id", nullable = false)
    private Long capabilityId;

    @Column(name = "enabled", nullable = false)
    private Boolean enabled;

    @Column(name = "configuration", columnDefinition = "json")
    private String configuration;

    protected FacilityCapability() {
    }

    public FacilityCapability(String tenantId) {
        super(tenantId);
    }

    public void update(Long facilityId, Long capabilityId, Boolean enabled, String configuration) {
        this.facilityId = facilityId;
        this.capabilityId = capabilityId;
        this.enabled = enabled;
        this.configuration = configuration;
    }

    public Long getFacilityId() { return facilityId; }
    public Long getCapabilityId() { return capabilityId; }
    public Boolean getEnabled() { return enabled; }
    public String getConfiguration() { return configuration; }

    public interface Repository extends GovernedRepository<FacilityCapability> {
        java.util.Optional<FacilityCapability> findByTenantIdAndFacilityIdAndCapabilityId(String tenantId, Long facilityId, Long capabilityId);
        long countByTenantIdAndCapabilityIdAndLifecycleStatus(String tenantId, Long capabilityId, GovernedEntity.Lifecycle status);
        java.util.List<FacilityCapability> findByTenantIdAndFacilityId(String tenantId, Long facilityId);
        java.util.List<FacilityCapability> findByTenantIdAndCapabilityId(String tenantId, Long capabilityId);

    }
}
