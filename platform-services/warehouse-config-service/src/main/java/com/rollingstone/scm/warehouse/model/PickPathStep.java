package com.rollingstone.scm.warehouse.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/** One stop on a pick path: a location and its position in the sequence. */
@Entity
@Table(name = "pick_path_step")
public class PickPathStep extends GovernedEntity {

    @Column(name = "pick_path_id", nullable = false, updatable = false)
    private Long pickPathId;

    @Column(name = "location_id", nullable = false)
    private Long locationId;

    @Column(name = "sequence_no", nullable = false, columnDefinition = "int unsigned")
    private Integer sequenceNo;

    protected PickPathStep() {
    }

    public PickPathStep(String tenantId, Long pickPathId) {
        super(tenantId);
        this.pickPathId = pickPathId;
    }

    public void update(Long locationId, Integer sequenceNo) {
        this.locationId = locationId;
        this.sequenceNo = sequenceNo;
    }

    public Long getPickPathId() { return pickPathId; }
    public Long getLocationId() { return locationId; }
    public Integer getSequenceNo() { return sequenceNo; }

    public interface Repository extends GovernedRepository<PickPathStep> {
        java.util.Optional<PickPathStep> findByTenantIdAndPickPathIdAndSequenceNo(String tenantId, Long pickPathId, Integer sequenceNo);
        java.util.Optional<PickPathStep> findByTenantIdAndPickPathIdAndLocationId(String tenantId, Long pickPathId, Long locationId);
        java.util.List<PickPathStep> findByTenantIdAndPickPathIdOrderBySequenceNo(String tenantId, Long pickPathId);
        long countByTenantIdAndPickPathIdAndLifecycleStatus(String tenantId, Long pickPathId, GovernedEntity.Lifecycle status);
        long countByTenantIdAndPickPathIdAndLifecycleStatusIn(String tenantId, Long pickPathId, java.util.Collection<GovernedEntity.Lifecycle> statuses);
        long countByTenantIdAndLocationIdAndLifecycleStatus(String tenantId, Long locationId, GovernedEntity.Lifecycle status);
    }
}
