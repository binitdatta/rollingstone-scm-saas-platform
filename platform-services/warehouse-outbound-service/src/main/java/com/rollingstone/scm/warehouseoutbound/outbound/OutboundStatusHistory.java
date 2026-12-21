package com.rollingstone.scm.warehouseoutbound.outbound;

import java.time.Instant;
import java.util.List;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import com.rollingstone.scm.warehouseoutbound.model.GovernedEntity;
import com.rollingstone.scm.warehouseoutbound.model.GovernedRepository;

/**
 * Every status change of an outbound order (append-only).
 */
@Entity
@Table(name = "outbound_status_history")
public class OutboundStatusHistory extends GovernedEntity {

    @Column(name = "order_id", nullable = false, updatable = false)
    private Long orderId;

    @Column(name = "from_status", updatable = false, length = 64)
    private String fromStatus;

    @Column(name = "to_status", nullable = false, updatable = false, length = 64)
    private String toStatus;

    @Column(name = "occurred_at", nullable = false, updatable = false)
    private Instant occurredAt;

    @Column(name = "reason_code", updatable = false, length = 64)
    private String reasonCode;

    @Column(name = "comment", updatable = false, length = 1000)
    private String comment;

    protected OutboundStatusHistory() {
    }

    public OutboundStatusHistory(String tenantId, Long orderId, String fromStatus, String toStatus, Instant occurredAt, String reasonCode, String comment) {
        super(tenantId);
        this.orderId = orderId;
        this.fromStatus = fromStatus;
        this.toStatus = toStatus;
        this.occurredAt = occurredAt;
        this.reasonCode = reasonCode;
        this.comment = comment;
    }

    public Long getOrderId() { return orderId; }
    public String getFromStatus() { return fromStatus; }
    public String getToStatus() { return toStatus; }
    public Instant getOccurredAt() { return occurredAt; }
    public String getReasonCode() { return reasonCode; }
    public String getComment() { return comment; }

    public interface Repository extends GovernedRepository<OutboundStatusHistory> {
        List<OutboundStatusHistory> findByTenantIdAndOrderIdOrderById(String tenantId, Long orderId);
    }
}
