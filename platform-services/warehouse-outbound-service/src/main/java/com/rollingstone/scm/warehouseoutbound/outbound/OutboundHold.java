package com.rollingstone.scm.warehouseoutbound.outbound;

import java.time.Instant;
import java.util.List;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import com.rollingstone.scm.warehouseoutbound.model.GovernedEntity;
import com.rollingstone.scm.warehouseoutbound.model.GovernedRepository;

/**
 * A warehouse hold on an outbound order (MANUAL, QUALITY, CUSTOMER, CARRIER): while one is ACTIVE the order is not
 * released to picking, nothing is picked on it and it is not shipped.
 */
@Entity
@Table(name = "outbound_hold")
public class OutboundHold extends GovernedEntity {

    public enum Status { ACTIVE, RELEASED }

    @Column(name = "order_id", nullable = false, updatable = false)
    private Long orderId;

    @Column(name = "hold_type", nullable = false, updatable = false, length = 64)
    private String holdType;

    @Column(name = "reason_code", nullable = false, updatable = false, length = 64)
    private String reasonCode;

    @Column(name = "comment", updatable = false, length = 1000)
    private String comment;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "status", nullable = false, length = 64)
    private Status status;

    @Column(name = "released_at")
    private Instant releasedAt;

    protected OutboundHold() {
    }

    public OutboundHold(String tenantId, Long orderId, String holdType, String reasonCode, String comment) {
        super(tenantId);
        this.orderId = orderId;
        this.holdType = holdType;
        this.reasonCode = reasonCode;
        this.comment = comment;
    }

    public Long getOrderId() { return orderId; }
    public String getHoldType() { return holdType; }
    public String getReasonCode() { return reasonCode; }
    public String getComment() { return comment; }
    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }
    public Instant getReleasedAt() { return releasedAt; }
    public void setReleasedAt(Instant releasedAt) { this.releasedAt = releasedAt; }

    public interface Repository extends GovernedRepository<OutboundHold> {
        List<OutboundHold> findByTenantIdAndOrderIdOrderById(String tenantId, Long orderId);

        List<OutboundHold> findByTenantIdAndOrderIdInAndStatus(String tenantId, java.util.Collection<Long> orderIds, Status status);

        boolean existsByTenantIdAndOrderIdAndStatus(String tenantId, Long orderId, Status status);

        long countByTenantIdAndStatus(String tenantId, Status status);
    }
}
