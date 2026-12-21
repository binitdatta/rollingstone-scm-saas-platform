package com.rollingstone.scm.ordermanagement.order;

import java.math.BigDecimal;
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

import com.rollingstone.scm.ordermanagement.model.GovernedEntity;
import com.rollingstone.scm.ordermanagement.model.GovernedRepository;

/**
 * One order line of a fulfillment order, in the order's unit, and how much of it has shipped.
 */
@Entity
@Table(name = "fulfillment_line")
public class FulfillmentLine extends GovernedEntity {

    public enum Status { OPEN, PARTIALLY_SHIPPED, SHIPPED, CANCELLED }

    @Column(name = "order_id", nullable = false, updatable = false)
    private Long orderId;

    @Column(name = "fulfillment_id", nullable = false, updatable = false)
    private Long fulfillmentId;

    @Column(name = "order_line_id", nullable = false, updatable = false)
    private Long orderLineId;

    @Column(name = "reservation_id", updatable = false)
    private Long reservationId;

    @Column(name = "quantity", nullable = false, precision = 20, scale = 6)
    private BigDecimal quantity;

    @Column(name = "shipped_qty", nullable = false, precision = 20, scale = 6)
    private BigDecimal shippedQty;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "status", nullable = false, length = 64)
    private Status status;

    protected FulfillmentLine() {
    }

    public FulfillmentLine(String tenantId, Long orderId, Long fulfillmentId, Long orderLineId, Long reservationId) {
        super(tenantId);
        this.orderId = orderId;
        this.fulfillmentId = fulfillmentId;
        this.orderLineId = orderLineId;
        this.reservationId = reservationId;
    }

    public Long getOrderId() { return orderId; }
    public Long getFulfillmentId() { return fulfillmentId; }
    public Long getOrderLineId() { return orderLineId; }
    public Long getReservationId() { return reservationId; }
    public BigDecimal getQuantity() { return quantity; }
    public void setQuantity(BigDecimal quantity) { this.quantity = quantity; }
    public BigDecimal getShippedQty() { return shippedQty; }
    public void setShippedQty(BigDecimal shippedQty) { this.shippedQty = shippedQty; }
    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }

    public interface Repository extends GovernedRepository<FulfillmentLine> {
        List<FulfillmentLine> findByTenantIdAndFulfillmentIdOrderById(String tenantId, Long fulfillmentId);

        List<FulfillmentLine> findByTenantIdAndOrderIdOrderById(String tenantId, Long orderId);

        Optional<FulfillmentLine> findByTenantIdAndId(String tenantId, Long id);

        @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
        @Query("select e from FulfillmentLine e where e.id = :id")
        FulfillmentLine lockById(@Param("id") Long id);
    }
}
