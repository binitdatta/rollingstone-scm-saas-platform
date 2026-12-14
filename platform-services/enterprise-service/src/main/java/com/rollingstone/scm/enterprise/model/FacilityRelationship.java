package com.rollingstone.scm.enterprise.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

/** A directed link between two facilities: who supplies whom, where returns go, which site backs up another. */
@Entity
@Table(name = "facility_relationship")
public class FacilityRelationship extends GovernedEntity {

    /** SUPPLIES: source ships to target. RETURNS_TO: source sends returns to target. BACKUP: target takes over if source is down. */
    public enum Type { SUPPLIES, RETURNS_TO, BACKUP }


    @Column(name = "source_facility_id", nullable = false)
    private Long sourceFacilityId;

    @Column(name = "target_facility_id", nullable = false)
    private Long targetFacilityId;

    @Enumerated(EnumType.STRING)
    @Column(name = "relationship_type", nullable = false)
    private Type relationshipType;

    protected FacilityRelationship() {
    }

    public FacilityRelationship(String tenantId) {
        super(tenantId);
    }

    public void update(Long sourceFacilityId, Long targetFacilityId, Type relationshipType) {
        this.sourceFacilityId = sourceFacilityId;
        this.targetFacilityId = targetFacilityId;
        this.relationshipType = relationshipType;
    }

    public Long getSourceFacilityId() { return sourceFacilityId; }
    public Long getTargetFacilityId() { return targetFacilityId; }
    public Type getRelationshipType() { return relationshipType; }

    public interface Repository extends GovernedRepository<FacilityRelationship> {
        java.util.Optional<FacilityRelationship> findByTenantIdAndSourceFacilityIdAndTargetFacilityIdAndRelationshipType(String tenantId, Long sourceFacilityId, Long targetFacilityId, Type relationshipType);
        long countByTenantIdAndSourceFacilityIdAndLifecycleStatus(String tenantId, Long sourceFacilityId, GovernedEntity.Lifecycle status);
        long countByTenantIdAndTargetFacilityIdAndLifecycleStatus(String tenantId, Long targetFacilityId, GovernedEntity.Lifecycle status);
        java.util.List<FacilityRelationship> findByTenantIdAndRelationshipType(String tenantId, Type relationshipType);

        java.util.List<FacilityRelationship> findByTenantIdAndSourceFacilityIdOrTenantIdAndTargetFacilityId(String t1, Long sourceFacilityId, String t2, Long targetFacilityId);

    }
}
