package com.rollingstone.scm.shipping.shipment;

import java.util.List;
import java.util.Optional;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import com.rollingstone.scm.shipping.model.GovernedEntity;
import com.rollingstone.scm.shipping.model.GovernedRepository;

/**
 * The outbound order a shipment carries (one per shipment in the POC): its id and number in warehouse-outbound-service
 * and the order / fulfillment numbers of order-management-service.
 */
@Entity
@Table(name = "shipment_order")
public class ShipmentOrder extends GovernedEntity {

    @Column(name = "shipment_id", nullable = false, updatable = false)
    private Long shipmentId;

    @Column(name = "outbound_order_ref", nullable = false, updatable = false)
    private Long outboundOrderRef;

    @Column(name = "outbound_number", nullable = false, updatable = false, length = 64)
    private String outboundNumber;

    @Column(name = "order_number", nullable = false, updatable = false, length = 64)
    private String orderNumber;

    @Column(name = "fulfillment_number", nullable = false, updatable = false, length = 64)
    private String fulfillmentNumber;

    protected ShipmentOrder() {
    }

    public ShipmentOrder(String tenantId, Long shipmentId, Long outboundOrderRef, String outboundNumber, String orderNumber, String fulfillmentNumber) {
        super(tenantId);
        this.shipmentId = shipmentId;
        this.outboundOrderRef = outboundOrderRef;
        this.outboundNumber = outboundNumber;
        this.orderNumber = orderNumber;
        this.fulfillmentNumber = fulfillmentNumber;
    }

    public Long getShipmentId() { return shipmentId; }
    public Long getOutboundOrderRef() { return outboundOrderRef; }
    public String getOutboundNumber() { return outboundNumber; }
    public String getOrderNumber() { return orderNumber; }
    public String getFulfillmentNumber() { return fulfillmentNumber; }

    public interface Repository extends GovernedRepository<ShipmentOrder> {
        List<ShipmentOrder> findByTenantIdAndShipmentIdOrderById(String tenantId, Long shipmentId);

        Optional<ShipmentOrder> findByTenantIdAndOutboundOrderRef(String tenantId, Long outboundOrderRef);

        Optional<ShipmentOrder> findFirstByTenantIdAndOutboundNumber(String tenantId, String outboundNumber);
    }
}
