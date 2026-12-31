package com.rollingstone.scm.warehouseoutbound.wave;

import java.time.Instant;
import java.util.List;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import com.rollingstone.scm.warehouseoutbound.model.GovernedEntity;
import com.rollingstone.scm.warehouseoutbound.model.GovernedRepository;

/** 
 * Every status a wave had. Append-only.
 */
@Entity
@Table(name = "wave_state_history", catalog = "scm_wave_db")
public class WaveStateHistory extends GovernedEntity {

    @Column(name = "wave_id", nullable = false, updatable = false)
    private Long waveId;

    @Column(name = "previous_status", length = 64, updatable = false)
    private String previousStatus;

    @Column(name = "new_status", nullable = false, length = 64, updatable = false)
    private String newStatus;

    @Column(name = "occurred_at", nullable = false, updatable = false)
    private Instant occurredAt;

    @Column(name = "reason_code", length = 64, updatable = false)
    private String reasonCode;

    protected WaveStateHistory() {
    }

    public WaveStateHistory(String tenantId, Long waveId, String previousStatus, String newStatus, Instant occurredAt, String reasonCode) {
        super(tenantId);
        this.waveId = waveId;
        this.previousStatus = previousStatus;
        this.newStatus = newStatus;
        this.occurredAt = occurredAt;
        this.reasonCode = reasonCode;
    }

    public Long getWaveId() { return waveId; }
    public String getPreviousStatus() { return previousStatus; }
    public String getNewStatus() { return newStatus; }
    public Instant getOccurredAt() { return occurredAt; }
    public String getReasonCode() { return reasonCode; }

    public interface Repository extends GovernedRepository<WaveStateHistory> {
        List<WaveStateHistory> findByTenantIdAndWaveIdOrderById(String tenantId, Long waveId);
    }
}
