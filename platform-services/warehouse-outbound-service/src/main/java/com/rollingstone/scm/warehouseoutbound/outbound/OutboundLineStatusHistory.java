package com.rollingstone.scm.warehouseoutbound.outbound;

import java.time.Instant;
import java.util.Collection;
import java.util.List;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import com.rollingstone.scm.warehouseoutbound.model.GovernedEntity;
import com.rollingstone.scm.warehouseoutbound.model.GovernedRepository;

/**
 * Every status change of an outbound line (append-only).
 */
@Entity
@Table(name = "outbound_line_status_history")
public class OutboundLineStatusHistory extends GovernedEntity {

    @Column(name = "line_id", nullable = false, updatable = false)
    private Long lineId;

    @Column(name = "from_status", updatable = false, length = 64)
    private String fromStatus;

    @Column(name = "to_status", nullable = false, updatable = false, length = 64)
    private String toStatus;

    @Column(name = "occurred_at", nullable = false, updatable = false)
    private Instant occurredAt;

    protected OutboundLineStatusHistory() {
    }

    public OutboundLineStatusHistory(String tenantId, Long lineId, String fromStatus, String toStatus, Instant occurredAt) {
        super(tenantId);
        this.lineId = lineId;
        this.fromStatus = fromStatus;
        this.toStatus = toStatus;
        this.occurredAt = occurredAt;
    }

    public Long getLineId() { return lineId; }
    public String getFromStatus() { return fromStatus; }
    public String getToStatus() { return toStatus; }
    public Instant getOccurredAt() { return occurredAt; }

    public interface Repository extends GovernedRepository<OutboundLineStatusHistory> {
        List<OutboundLineStatusHistory> findByTenantIdAndLineIdInOrderById(String tenantId, Collection<Long> lineIds);
    }
}
