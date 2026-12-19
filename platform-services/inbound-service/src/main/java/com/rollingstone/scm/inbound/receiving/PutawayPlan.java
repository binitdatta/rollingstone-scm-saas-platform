package com.rollingstone.scm.inbound.receiving;

import java.time.Instant;
import java.util.Optional;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import com.rollingstone.scm.inbound.model.GovernedEntity;
import com.rollingstone.scm.inbound.model.GovernedRepository;

/**
 * The putaway tasks made for one confirmed receipt.
 */
@Entity
@Table(name = "putaway_plan")
public class PutawayPlan extends GovernedEntity {

    public enum Status { OPEN, COMPLETED, CANCELLED }

    @Column(name = "receipt_id", nullable = false, updatable = false)
    private Long receiptId;

    @Column(name = "plan_number", nullable = false, updatable = false, length = 64)
    private String planNumber;

    @Column(name = "strategy_ref")
    private Long strategyRef;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "status", nullable = false, length = 64)
    private Status status;

    @Column(name = "planned_at", nullable = false, updatable = false)
    private Instant plannedAt;

    protected PutawayPlan() {
    }

    public PutawayPlan(String tenantId, Long receiptId, String planNumber, Instant plannedAt) {
        super(tenantId);
        this.receiptId = receiptId;
        this.planNumber = planNumber;
        this.plannedAt = plannedAt;
    }

    public Long getReceiptId() { return receiptId; }
    public String getPlanNumber() { return planNumber; }
    public Long getStrategyRef() { return strategyRef; }
    public void setStrategyRef(Long strategyRef) { this.strategyRef = strategyRef; }
    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }
    public Instant getPlannedAt() { return plannedAt; }

    public interface Repository extends GovernedRepository<PutawayPlan> {
        Optional<PutawayPlan> findByTenantIdAndReceiptId(String tenantId, Long receiptId);
    }
}
