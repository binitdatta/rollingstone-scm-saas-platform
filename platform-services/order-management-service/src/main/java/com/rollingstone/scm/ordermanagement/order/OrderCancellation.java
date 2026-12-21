package com.rollingstone.scm.ordermanagement.order;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import com.rollingstone.scm.ordermanagement.model.GovernedEntity;
import com.rollingstone.scm.ordermanagement.model.GovernedRepository;

/**
 * A cancelled quantity of an order line (request_key makes a retried request count once). What was reserved for it
 * is given back to inventory through the command log.
 */
@Entity
@Table(name = "order_cancellation")
public class OrderCancellation extends GovernedEntity {

    @Column(name = "order_line_id", nullable = false, updatable = false)
    private Long orderLineId;

    @Column(name = "request_key", nullable = false, updatable = false, length = 64)
    private String requestKey;

    @Column(name = "quantity", nullable = false, updatable = false, precision = 20, scale = 6)
    private BigDecimal quantity;

    @Column(name = "status", nullable = false, length = 64)
    private String status;

    @Column(name = "reason_code", nullable = false, updatable = false, length = 64)
    private String reasonCode;

    @Column(name = "comment", updatable = false, length = 1000)
    private String comment;

    @Column(name = "requested_at", nullable = false, updatable = false)
    private Instant requestedAt;

    @Column(name = "resolved_at")
    private Instant resolvedAt;

    protected OrderCancellation() {
    }

    public OrderCancellation(String tenantId, Long orderLineId, String requestKey, BigDecimal quantity, String reasonCode, String comment, Instant requestedAt) {
        super(tenantId);
        this.orderLineId = orderLineId;
        this.requestKey = requestKey;
        this.quantity = quantity;
        this.reasonCode = reasonCode;
        this.comment = comment;
        this.requestedAt = requestedAt;
    }

    public Long getOrderLineId() { return orderLineId; }
    public String getRequestKey() { return requestKey; }
    public BigDecimal getQuantity() { return quantity; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public String getReasonCode() { return reasonCode; }
    public String getComment() { return comment; }
    public Instant getRequestedAt() { return requestedAt; }
    public Instant getResolvedAt() { return resolvedAt; }
    public void setResolvedAt(Instant resolvedAt) { this.resolvedAt = resolvedAt; }

    public interface Repository extends GovernedRepository<OrderCancellation> {
        List<OrderCancellation> findByTenantIdAndOrderLineIdInOrderById(String tenantId, Collection<Long> orderLineIds);

        Optional<OrderCancellation> findByTenantIdAndRequestKey(String tenantId, String requestKey);
    }
}
