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
 * One item of an order, in the unit it was sold in (uom_code) with its conversion to the item's base unit, the unit
 * inventory keeps stock in. ordered = still open + cancelled + fulfilled (shipped).
 */
@Entity
@Table(name = "order_line")
public class OrderLine extends GovernedEntity {

    public enum Status { OPEN, ALLOCATING, ALLOCATED, PARTIALLY_ALLOCATED, BACKORDERED, RELEASED, PARTIALLY_SHIPPED, SHIPPED, CANCELLED }

    @Column(name = "order_id", nullable = false, updatable = false)
    private Long orderId;

    @Column(name = "line_number", nullable = false, updatable = false)
    private Integer lineNumber;

    @Column(name = "item_ref", nullable = false, length = 64)
    private String itemRef;

    @Column(name = "ordered_qty", nullable = false, precision = 20, scale = 6)
    private BigDecimal orderedQty;

    @Column(name = "cancelled_qty", nullable = false, precision = 20, scale = 6)
    private BigDecimal cancelledQty;

    @Column(name = "fulfilled_qty", nullable = false, precision = 20, scale = 6)
    private BigDecimal fulfilledQty;

    @Column(name = "uom_code", nullable = false, length = 64)
    private String uomCode;

    @Column(name = "base_uom_code", length = 64)
    private String baseUomCode;

    @Column(name = "base_units_per_uom", nullable = false, precision = 20, scale = 6)
    private BigDecimal baseUnitsPerUom;

    @Column(name = "unit_price", nullable = false, precision = 20, scale = 6)
    private BigDecimal unitPrice;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "status", nullable = false, length = 64)
    private Status status;

    protected OrderLine() {
    }

    public OrderLine(String tenantId, Long orderId, Integer lineNumber) {
        super(tenantId);
        this.orderId = orderId;
        this.lineNumber = lineNumber;
    }

    public Long getOrderId() { return orderId; }
    public Integer getLineNumber() { return lineNumber; }
    public String getItemRef() { return itemRef; }
    public void setItemRef(String itemRef) { this.itemRef = itemRef; }
    public BigDecimal getOrderedQty() { return orderedQty; }
    public void setOrderedQty(BigDecimal orderedQty) { this.orderedQty = orderedQty; }
    public BigDecimal getCancelledQty() { return cancelledQty; }
    public void setCancelledQty(BigDecimal cancelledQty) { this.cancelledQty = cancelledQty; }
    public BigDecimal getFulfilledQty() { return fulfilledQty; }
    public void setFulfilledQty(BigDecimal fulfilledQty) { this.fulfilledQty = fulfilledQty; }
    public String getUomCode() { return uomCode; }
    public void setUomCode(String uomCode) { this.uomCode = uomCode; }
    public String getBaseUomCode() { return baseUomCode; }
    public void setBaseUomCode(String baseUomCode) { this.baseUomCode = baseUomCode; }
    public BigDecimal getBaseUnitsPerUom() { return baseUnitsPerUom; }
    public void setBaseUnitsPerUom(BigDecimal baseUnitsPerUom) { this.baseUnitsPerUom = baseUnitsPerUom; }
    public BigDecimal getUnitPrice() { return unitPrice; }
    public void setUnitPrice(BigDecimal unitPrice) { this.unitPrice = unitPrice; }
    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }

    public interface Repository extends GovernedRepository<OrderLine> {
        List<OrderLine> findByTenantIdAndOrderIdOrderByLineNumber(String tenantId, Long orderId);

        Optional<OrderLine> findByTenantIdAndId(String tenantId, Long id);

        Optional<OrderLine> findByTenantIdAndOrderIdAndLineNumber(String tenantId, Long orderId, Integer lineNumber);

        @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
        @Query("select e from OrderLine e where e.id = :id")
        OrderLine lockById(@Param("id") Long id);
    }
}
