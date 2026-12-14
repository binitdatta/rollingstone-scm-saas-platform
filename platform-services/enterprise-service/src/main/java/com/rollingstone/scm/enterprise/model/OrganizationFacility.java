package com.rollingstone.scm.enterprise.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/** Which organization is responsible for what at a facility (OPERATES, OWNS, PLANS ...). */
@Entity
@Table(name = "organization_facility")
public class OrganizationFacility extends GovernedEntity {

    @Column(name = "organization_id", nullable = false)
    private Long organizationId;

    @Column(name = "facility_id", nullable = false)
    private Long facilityId;

    @Column(name = "responsibility", nullable = false, length = 64)
    private String responsibility;

    protected OrganizationFacility() {
    }

    public OrganizationFacility(String tenantId) {
        super(tenantId);
    }

    public void update(Long organizationId, Long facilityId, String responsibility) {
        this.organizationId = organizationId;
        this.facilityId = facilityId;
        this.responsibility = responsibility;
    }

    public Long getOrganizationId() { return organizationId; }
    public Long getFacilityId() { return facilityId; }
    public String getResponsibility() { return responsibility; }

    public interface Repository extends GovernedRepository<OrganizationFacility> {
        java.util.Optional<OrganizationFacility> findByTenantIdAndOrganizationIdAndFacilityIdAndResponsibility(String tenantId, Long organizationId, Long facilityId, String responsibility);
        long countByTenantIdAndOrganizationIdAndLifecycleStatus(String tenantId, Long organizationId, GovernedEntity.Lifecycle status);
        long countByTenantIdAndFacilityIdAndLifecycleStatus(String tenantId, Long facilityId, GovernedEntity.Lifecycle status);
        java.util.List<OrganizationFacility> findByTenantIdAndFacilityId(String tenantId, Long facilityId);

    }
}
