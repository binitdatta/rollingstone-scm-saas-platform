package com.rollingstone.scm.ordermanagement.order;

import java.time.Instant;
import java.util.List;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import com.rollingstone.scm.ordermanagement.model.GovernedEntity;
import com.rollingstone.scm.ordermanagement.model.GovernedRepository;

/**
 * Every status change of an order (append-only).
 */
@Entity
@Table(name = "order_status_history")
public class OrderStatusHistory extends GovernedEntity {

    @Column(name = "order_id", nullable = false, updatable = false)
    private Long orderId;

    @Column(name = "old_status", updatable = false, length = 64)
    private String oldStatus;

    @Column(name = "new_status", nullable = false, updatable = false, length = 64)
    private String newStatus;

    @Column(name = "changed_at", nullable = false, updatable = false)
    private Instant changedAt;

    @Column(name = "reason_code", updatable = false, length = 64)
    private String reasonCode;

    @Column(name = "comment", updatable = false, length = 1000)
    private String comment;

    protected OrderStatusHistory() {
    }

    public OrderStatusHistory(String tenantId, Long orderId, String oldStatus, String newStatus, Instant changedAt, String reasonCode, String comment) {
        super(tenantId);
        this.orderId = orderId;
        this.oldStatus = oldStatus;
        this.newStatus = newStatus;
        this.changedAt = changedAt;
        this.reasonCode = reasonCode;
        this.comment = comment;
    }

    public Long getOrderId() { return orderId; }
    public String getOldStatus() { return oldStatus; }
    public String getNewStatus() { return newStatus; }
    public Instant getChangedAt() { return changedAt; }
    public String getReasonCode() { return reasonCode; }
    public String getComment() { return comment; }

    public interface Repository extends GovernedRepository<OrderStatusHistory> {
        List<OrderStatusHistory> findByTenantIdAndOrderIdOrderById(String tenantId, Long orderId);
    }
}
