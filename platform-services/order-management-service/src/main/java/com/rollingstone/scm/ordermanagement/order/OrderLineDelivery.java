package com.rollingstone.scm.ordermanagement.order;

import java.math.BigDecimal;
import java.util.List;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import com.rollingstone.scm.ordermanagement.model.GovernedEntity;
import com.rollingstone.scm.ordermanagement.model.GovernedRepository;

/**
 * How much of a line ships in a delivery group (a line may be split over groups).
 */
@Entity
@Table(name = "order_line_delivery")
public class OrderLineDelivery extends GovernedEntity {

    @Column(name = "order_id", nullable = false, updatable = false)
    private Long orderId;

    @Column(name = "line_id", nullable = false, updatable = false)
    private Long lineId;

    @Column(name = "group_id", nullable = false, updatable = false)
    private Long groupId;

    @Column(name = "quantity", nullable = false, precision = 20, scale = 6)
    private BigDecimal quantity;

    protected OrderLineDelivery() {
    }

    public OrderLineDelivery(String tenantId, Long orderId, Long lineId, Long groupId, BigDecimal quantity) {
        super(tenantId);
        this.orderId = orderId;
        this.lineId = lineId;
        this.groupId = groupId;
        this.quantity = quantity;
    }

    public Long getOrderId() { return orderId; }
    public Long getLineId() { return lineId; }
    public Long getGroupId() { return groupId; }
    public BigDecimal getQuantity() { return quantity; }
    public void setQuantity(BigDecimal quantity) { this.quantity = quantity; }

    public interface Repository extends GovernedRepository<OrderLineDelivery> {
        List<OrderLineDelivery> findByTenantIdAndOrderIdOrderById(String tenantId, Long orderId);
    }
}
