package com.rollingstone.scm.shipping.shipment;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.List;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import com.rollingstone.scm.shipping.model.GovernedEntity;
import com.rollingstone.scm.shipping.model.GovernedRepository;

/**
 * One outbound line in a shipment: the item and how much of it was picked into the totes (planned) and left (shipped),
 * in the item's base unit (uom).
 */
@Entity
@Table(name = "shipment_line")
public class ShipmentLine extends GovernedEntity {

    @Column(name = "order_id", nullable = false, updatable = false)
    private Long orderId;

    @Column(name = "outbound_line_ref", nullable = false, updatable = false)
    private Long outboundLineRef;

    @Column(name = "order_line_number", nullable = false, updatable = false)
    private Integer orderLineNumber;

    @Column(name = "item_ref", nullable = false, updatable = false, length = 64)
    private String itemRef;

    @Column(name = "planned_qty", nullable = false, updatable = false, precision = 20, scale = 6)
    private BigDecimal plannedQty;

    @Column(name = "shipped_qty", nullable = false, precision = 20, scale = 6)
    private BigDecimal shippedQty;

    @Column(name = "uom", nullable = false, updatable = false, length = 64)
    private String uom;

    protected ShipmentLine() {
    }

    public ShipmentLine(String tenantId, Long orderId, Long outboundLineRef, Integer orderLineNumber, String itemRef, BigDecimal plannedQty, String uom) {
        super(tenantId);
        this.orderId = orderId;
        this.outboundLineRef = outboundLineRef;
        this.orderLineNumber = orderLineNumber;
        this.itemRef = itemRef;
        this.plannedQty = plannedQty;
        this.uom = uom;
    }

    public Long getOrderId() { return orderId; }
    public Long getOutboundLineRef() { return outboundLineRef; }
    public Integer getOrderLineNumber() { return orderLineNumber; }
    public String getItemRef() { return itemRef; }
    public BigDecimal getPlannedQty() { return plannedQty; }
    public BigDecimal getShippedQty() { return shippedQty; }
    public void setShippedQty(BigDecimal shippedQty) { this.shippedQty = shippedQty; }
    public String getUom() { return uom; }

    public interface Repository extends GovernedRepository<ShipmentLine> {
        List<ShipmentLine> findByTenantIdAndOrderIdInOrderById(String tenantId, java.util.Collection<Long> orderIds);
    }
}
