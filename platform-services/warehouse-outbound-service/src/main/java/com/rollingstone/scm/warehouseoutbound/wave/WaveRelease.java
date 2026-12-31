package com.rollingstone.scm.warehouseoutbound.wave;

import java.time.Instant;
import java.util.Optional;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import com.rollingstone.scm.warehouseoutbound.model.GovernedEntity;
import com.rollingstone.scm.warehouseoutbound.model.GovernedRepository;

/** 
 * The release of a wave: who asked for it and when, and when its last order was done.
 */
@Entity
@Table(name = "wave_release", catalog = "scm_wave_db")
public class WaveRelease extends GovernedEntity {

    @Column(name = "wave_id", nullable = false, updatable = false)
    private Long waveId;

    @Column(name = "revision_id", nullable = false, updatable = false)
    private Long revisionId;

    @Column(name = "release_number", nullable = false, length = 64, updatable = false)
    private String releaseNumber;

    @Column(name = "release_mode", nullable = false, length = 64, updatable = false)
    private String releaseMode;

    @Column(name = "status", nullable = false, length = 64)
    private String status;

    @Column(name = "requested_at", nullable = false, updatable = false)
    private Instant requestedAt;

    @Column(name = "committed_at")
    private Instant committedAt;

    protected WaveRelease() {
    }

    public WaveRelease(String tenantId, Long waveId, Long revisionId, String releaseNumber, String releaseMode, Instant requestedAt) {
        super(tenantId);
        this.waveId = waveId;
        this.revisionId = revisionId;
        this.releaseNumber = releaseNumber;
        this.releaseMode = releaseMode;
        this.requestedAt = requestedAt;
    }

    public Long getWaveId() { return waveId; }
    public Long getRevisionId() { return revisionId; }
    public String getReleaseNumber() { return releaseNumber; }
    public String getReleaseMode() { return releaseMode; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public Instant getRequestedAt() { return requestedAt; }
    public Instant getCommittedAt() { return committedAt; }
    public void setCommittedAt(Instant committedAt) { this.committedAt = committedAt; }

    public interface Repository extends GovernedRepository<WaveRelease> {
        Optional<WaveRelease> findFirstByTenantIdAndWaveIdOrderByIdDesc(String tenantId, Long waveId);
    }
}
