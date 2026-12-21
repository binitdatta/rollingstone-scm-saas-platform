package com.rollingstone.scm.ordermanagement.order;

import java.time.Instant;
import java.util.List;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import com.rollingstone.scm.ordermanagement.model.GovernedEntity;
import com.rollingstone.scm.ordermanagement.model.GovernedRepository;

/**
 * A hold on an order (CREDIT, FRAUD, CUSTOMER, MANUAL): while one is ACTIVE nothing is released to the warehouse.
 */
@Entity
@Table(name = "order_hold")
public class OrderHold extends GovernedEntity {

    public enum Status { ACTIVE, RELEASED }

    @Column(name = "order_id", nullable = false, updatable = false)
    private Long orderId;

    @Column(name = "hold_type", nullable = false, updatable = false, length = 64)
    private String holdType;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "status", nullable = false, length = 64)
    private Status status;

    @Column(name = "reason_code", nullable = false, length = 64)
    private String reasonCode;

    @Column(name = "comment", length = 1000)
    private String comment;

    @Column(name = "released_at")
    private Instant releasedAt;

    protected OrderHold() {
    }

    public OrderHold(String tenantId, Long orderId, String holdType) {
        super(tenantId);
        this.orderId = orderId;
        this.holdType = holdType;
    }

    public Long getOrderId() { return orderId; }
    public String getHoldType() { return holdType; }
    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }
    public String getReasonCode() { return reasonCode; }
    public void setReasonCode(String reasonCode) { this.reasonCode = reasonCode; }
    public String getComment() { return comment; }
    public void setComment(String comment) { this.comment = comment; }
    public Instant getReleasedAt() { return releasedAt; }
    public void setReleasedAt(Instant releasedAt) { this.releasedAt = releasedAt; }

    public interface Repository extends GovernedRepository<OrderHold> {
        List<OrderHold> findByTenantIdAndOrderIdOrderById(String tenantId, Long orderId);

        boolean existsByTenantIdAndOrderIdAndStatus(String tenantId, Long orderId, Status status);

        long countByTenantIdAndStatus(String tenantId, Status status);
    }
}
