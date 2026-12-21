package com.rollingstone.scm.warehouseoutbound.picking;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.rollingstone.scm.warehouseoutbound.model.GovernedEntity;
import com.rollingstone.scm.warehouseoutbound.model.GovernedRepository;

/**
 * The picking of one released outbound order (DISCRETE strategy): its batches, work and containers.
 * OPEN -> IN_PROGRESS (first pick) -> COMPLETED (every pick line picked or short); CANCELLED.
 */
@Entity
@Table(name = "pick_run", catalog = "scm_picking_db")
public class PickRun extends GovernedEntity {

    public enum Status { OPEN, IN_PROGRESS, COMPLETED, CANCELLED }

    @Column(name = "facility_ref", nullable = false, updatable = false, length = 64)
    private String facilityRef;

    @Column(name = "wave_ref", updatable = false)
    private Long waveRef;

    @Column(name = "strategy_id", nullable = false, updatable = false)
    private Long strategyId;

    @Column(name = "outbound_order_ref", nullable = false, updatable = false)
    private Long outboundOrderRef;

    @Column(name = "release_request_ref", updatable = false)
    private Long releaseRequestRef;

    @Column(name = "run_number", nullable = false, updatable = false, length = 100)
    private String runNumber;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "status", nullable = false, length = 64)
    private Status status;

    @Column(name = "started_at")
    private Instant startedAt;

    @Column(name = "completed_at")
    private Instant completedAt;

    protected PickRun() {
    }

    public PickRun(String tenantId, String facilityRef, Long waveRef, Long strategyId, Long outboundOrderRef, Long releaseRequestRef, String runNumber) {
        super(tenantId);
        this.facilityRef = facilityRef;
        this.waveRef = waveRef;
        this.strategyId = strategyId;
        this.outboundOrderRef = outboundOrderRef;
        this.releaseRequestRef = releaseRequestRef;
        this.runNumber = runNumber;
    }

    public String getFacilityRef() { return facilityRef; }
    public Long getWaveRef() { return waveRef; }
    public Long getStrategyId() { return strategyId; }
    public Long getOutboundOrderRef() { return outboundOrderRef; }
    public Long getReleaseRequestRef() { return releaseRequestRef; }
    public String getRunNumber() { return runNumber; }
    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }
    public Instant getStartedAt() { return startedAt; }
    public void setStartedAt(Instant startedAt) { this.startedAt = startedAt; }
    public Instant getCompletedAt() { return completedAt; }
    public void setCompletedAt(Instant completedAt) { this.completedAt = completedAt; }

    public interface Repository extends GovernedRepository<PickRun> {
        Optional<PickRun> findByTenantIdAndRunNumber(String tenantId, String runNumber);

        List<PickRun> findByTenantIdAndOutboundOrderRefOrderById(String tenantId, Long outboundOrderRef);

        long countByTenantIdAndStatus(String tenantId, Status status);

        long countByTenantIdAndStrategyIdAndStatusIn(String tenantId, Long strategyId, Collection<Status> statuses);

        @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
        @Query("select e from PickRun e where e.id = :id")
        PickRun lockById(@Param("id") Long id);
    }
}
