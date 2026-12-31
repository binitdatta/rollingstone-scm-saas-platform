package com.rollingstone.scm.warehouseoutbound.wave;

import java.time.Instant;
import java.util.Optional;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import com.rollingstone.scm.warehouseoutbound.model.GovernedEntity;
import com.rollingstone.scm.warehouseoutbound.model.GovernedRepository;

/** 
 * The plan as it was made: the orders chosen, what they add up to, and why. Append-only.
 */
@Entity
@Table(name = "wave_revision", catalog = "scm_wave_db")
public class WaveRevision extends GovernedEntity {

    @Column(name = "wave_id", nullable = false, updatable = false)
    private Long waveId;

    @Column(name = "revision", nullable = false, columnDefinition = "int unsigned", updatable = false)
    private Integer revision;

    @Column(name = "planning_snapshot", nullable = false, columnDefinition = "json", updatable = false)
    private String planningSnapshot;

    @Column(name = "created_for", nullable = false, updatable = false)
    private Instant createdFor;

    protected WaveRevision() {
    }

    public WaveRevision(String tenantId, Long waveId, Integer revision, String planningSnapshot, Instant createdFor) {
        super(tenantId);
        this.waveId = waveId;
        this.revision = revision;
        this.planningSnapshot = planningSnapshot;
        this.createdFor = createdFor;
    }

    public Long getWaveId() { return waveId; }
    public Integer getRevision() { return revision; }
    public String getPlanningSnapshot() { return planningSnapshot; }
    public Instant getCreatedFor() { return createdFor; }

    public interface Repository extends GovernedRepository<WaveRevision> {
        Optional<WaveRevision> findFirstByTenantIdAndWaveIdOrderByRevisionDesc(String tenantId, Long waveId);
    }
}
