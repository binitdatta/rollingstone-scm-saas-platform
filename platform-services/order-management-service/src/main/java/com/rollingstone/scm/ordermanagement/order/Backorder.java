package com.rollingstone.scm.ordermanagement.order;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Collection;
import java.util.List;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

import com.rollingstone.scm.ordermanagement.model.GovernedEntity;
import com.rollingstone.scm.ordermanagement.model.GovernedRepository;

/**
 * Quantity of a line (order unit) that inventory could not reserve when the order was placed. OPEN until it is
 * reserved again (ALLOCATED) or cancelled.
 */
@Entity
@Table(name = "backorder")
public class Backorder extends GovernedEntity {

    public enum Status { OPEN, ALLOCATED, CANCELLED }

    @Column(name = "order_line_id", nullable = false, updatable = false)
    private Long orderLineId;

    @Column(name = "group_id", nullable = false, updatable = false)
    private Long groupId;

    @Column(name = "quantity", nullable = false, precision = 20, scale = 6)
    private BigDecimal quantity;

    @Column(name = "expected_supply_at")
    private Instant expectedSupplyAt;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "status", nullable = false, length = 64)
    private Status status;

    protected Backorder() {
    }

    public Backorder(String tenantId, Long orderLineId, Long groupId, BigDecimal quantity) {
        super(tenantId);
        this.orderLineId = orderLineId;
        this.groupId = groupId;
        this.quantity = quantity;
    }

    public Long getOrderLineId() { return orderLineId; }
    public Long getGroupId() { return groupId; }
    public BigDecimal getQuantity() { return quantity; }
    public void setQuantity(BigDecimal quantity) { this.quantity = quantity; }
    public Instant getExpectedSupplyAt() { return expectedSupplyAt; }
    public void setExpectedSupplyAt(Instant expectedSupplyAt) { this.expectedSupplyAt = expectedSupplyAt; }
    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }

    public interface Repository extends GovernedRepository<Backorder> {
        List<Backorder> findByTenantIdAndOrderLineIdInOrderById(String tenantId, Collection<Long> orderLineIds);

        long countByTenantIdAndStatus(String tenantId, Status status);

        Page<Backorder> findByTenantIdAndStatus(String tenantId, Status status, Pageable pageable);
    }
}
