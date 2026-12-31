package com.rollingstone.scm.warehouseoutbound.outbound;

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

import com.rollingstone.scm.warehouseoutbound.model.GovernedEntity;
import com.rollingstone.scm.warehouseoutbound.model.GovernedRepository;

/**
 * One order line of an outbound order. Quantities in the item's base unit (base_uom), the unit inventory counts;
 * uom_code / base_units_per_uom say how order-management counts it. requested = picked + short + cancelled + still
 * open; shipped never exceeds picked. allocation_key is the inventory allocation that holds its stock.
 */
@Entity
@Table(name = "outbound_line")
public class OutboundLine extends GovernedEntity {

    public enum Status { OPEN, RELEASED, PICKING, PICKED, SHORT, SHIPPED, CANCELLED }

    @Column(name = "order_id", nullable = false, updatable = false)
    private Long orderId;

    @Column(name = "line_number", nullable = false, updatable = false)
    private Integer lineNumber;

    @Column(name = "order_line_number", nullable = false, updatable = false)
    private Integer orderLineNumber;

    @Column(name = "allocation_key", nullable = false, updatable = false, length = 64)
    private String allocationKey;

    @Column(name = "uom_code", nullable = false, updatable = false, length = 64)
    private String uomCode;

    @Column(name = "base_units_per_uom", nullable = false, updatable = false, precision = 20, scale = 6)
    private BigDecimal baseUnitsPerUom;

    @Column(name = "fulfillment_line_ref", updatable = false)
    private Long fulfillmentLineRef;

    @Column(name = "item_ref", nullable = false, updatable = false, length = 64)
    private String itemRef;

    @Column(name = "requested_qty", nullable = false, updatable = false, precision = 20, scale = 6)
    private BigDecimal requestedQty;

    @Column(name = "cancelled_qty", nullable = false, precision = 20, scale = 6)
    private BigDecimal cancelledQty;

    @Column(name = "shipped_qty", nullable = false, precision = 20, scale = 6)
    private BigDecimal shippedQty;

    @Column(name = "picked_qty", nullable = false, precision = 20, scale = 6)
    private BigDecimal pickedQty;

    @Column(name = "short_qty", nullable = false, precision = 20, scale = 6)
    private BigDecimal shortQty;

    @Column(name = "base_uom", nullable = false, updatable = false, length = 64)
    private String baseUom;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "status", nullable = false, length = 64)
    private Status status;

    protected OutboundLine() {
    }

    public OutboundLine(String tenantId, Long orderId, Integer lineNumber, Integer orderLineNumber, String allocationKey, String uomCode, BigDecimal baseUnitsPerUom, Long fulfillmentLineRef, String itemRef, BigDecimal requestedQty, String baseUom) {
        super(tenantId);
        this.orderId = orderId;
        this.lineNumber = lineNumber;
        this.orderLineNumber = orderLineNumber;
        this.allocationKey = allocationKey;
        this.uomCode = uomCode;
        this.baseUnitsPerUom = baseUnitsPerUom;
        this.fulfillmentLineRef = fulfillmentLineRef;
        this.itemRef = itemRef;
        this.requestedQty = requestedQty;
        this.baseUom = baseUom;
    }

    public Long getOrderId() { return orderId; }
    public Integer getLineNumber() { return lineNumber; }
    public Integer getOrderLineNumber() { return orderLineNumber; }
    public String getAllocationKey() { return allocationKey; }
    public String getUomCode() { return uomCode; }
    public BigDecimal getBaseUnitsPerUom() { return baseUnitsPerUom; }
    public Long getFulfillmentLineRef() { return fulfillmentLineRef; }
    public String getItemRef() { return itemRef; }
    public BigDecimal getRequestedQty() { return requestedQty; }
    public BigDecimal getCancelledQty() { return cancelledQty; }
    public void setCancelledQty(BigDecimal cancelledQty) { this.cancelledQty = cancelledQty; }
    public BigDecimal getShippedQty() { return shippedQty; }
    public void setShippedQty(BigDecimal shippedQty) { this.shippedQty = shippedQty; }
    public BigDecimal getPickedQty() { return pickedQty; }
    public void setPickedQty(BigDecimal pickedQty) { this.pickedQty = pickedQty; }
    public BigDecimal getShortQty() { return shortQty; }
    public void setShortQty(BigDecimal shortQty) { this.shortQty = shortQty; }
    public String getBaseUom() { return baseUom; }
    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }

    public interface Repository extends GovernedRepository<OutboundLine> {
        List<OutboundLine> findByTenantIdAndOrderIdOrderByLineNumber(String tenantId, Long orderId);

        List<OutboundLine> findByTenantIdAndOrderIdIn(String tenantId, java.util.Collection<Long> orderIds);

        Optional<OutboundLine> findByTenantIdAndId(String tenantId, Long id);

        Optional<OutboundLine> findByTenantIdAndOrderIdAndLineNumber(String tenantId, Long orderId, Integer lineNumber);

        @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
        @Query("select e from OutboundLine e where e.id = :id")
        OutboundLine lockById(@Param("id") Long id);
    }
}
