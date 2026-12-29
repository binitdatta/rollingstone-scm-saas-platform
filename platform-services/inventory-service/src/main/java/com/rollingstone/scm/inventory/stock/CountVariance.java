package com.rollingstone.scm.inventory.stock;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import org.springframework.data.repository.query.Param;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Page;

import com.rollingstone.scm.inventory.model.GovernedEntity;
import com.rollingstone.scm.inventory.model.GovernedRepository;

/**
 * Observed minus system quantity for one observation. MATCHED when zero. Otherwise OPEN until a supervisor ACCEPTS it
 * (an adjustment request is raised for the difference and still needs its approval) or REJECTS it (recount).
 * SUPERSEDED when a later round counted the same stock again.
 */
@Entity
@Table(name = "count_variance")
public class CountVariance extends GovernedEntity {

    public enum Status { MATCHED, OPEN, ACCEPTED, REJECTED, SUPERSEDED }

    @Column(name = "observation_id", nullable = false, updatable = false)
    private Long observationId;

    @Column(name = "system_qty", nullable = false, updatable = false, precision = 20, scale = 6)
    private BigDecimal systemQty;

    @Column(name = "observed_qty", nullable = false, updatable = false, precision = 20, scale = 6)
    private BigDecimal observedQty;

    @Column(name = "variance_qty", nullable = false, updatable = false, precision = 20, scale = 6)
    private BigDecimal varianceQty;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "status", nullable = false, length = 64)
    private Status status;

    @Column(name = "adjustment_id")
    private Long adjustmentId;

    protected CountVariance() {
    }

    public CountVariance(String tenantId, Long observationId, BigDecimal systemQty, BigDecimal observedQty) {
        super(tenantId);
        this.observationId = observationId;
        this.systemQty = systemQty;
        this.observedQty = observedQty;
        this.varianceQty = observedQty.subtract(systemQty);
        this.status = varianceQty.signum() == 0 ? Status.MATCHED : Status.OPEN;
    }

    public Long getObservationId() { return observationId; }
    public BigDecimal getSystemQty() { return systemQty; }
    public BigDecimal getObservedQty() { return observedQty; }
    public BigDecimal getVarianceQty() { return varianceQty; }
    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }
    public Long getAdjustmentId() { return adjustmentId; }
    public void setAdjustmentId(Long adjustmentId) { this.adjustmentId = adjustmentId; }

    public interface Repository extends GovernedRepository<CountVariance> {
        Optional<CountVariance> findByTenantIdAndObservationId(String tenantId, Long observationId);

        List<CountVariance> findByTenantIdAndObservationIdIn(String tenantId, List<Long> observationIds);

        /** Differences found by counts, newest first; a matched count is no difference. */
        @Query("""
                select v from CountVariance v, CountObservation o, CountTask k, CountPlan p
                where v.tenantId = :tenantId and o.id = v.observationId and k.id = o.countTaskId and p.id = k.planId
                  and v.status <> 'MATCHED' and (:status is null or v.status = :status)
                  and (:facility is null or p.facilityRef = :facility) and (:item is null or o.itemRef = :item)
                  and (:since is null or o.countedAt >= :since)
                order by v.id desc""")
        Page<CountVariance> search(@Param("tenantId") String tenantId, @Param("status") Status status, @Param("facility") String facility,
                                   @Param("item") String item, @Param("since") Instant since, Pageable pageable);
    }
}
