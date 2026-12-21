package com.rollingstone.scm.warehouseoutbound.outbound;

import java.time.Instant;
import java.util.List;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import com.rollingstone.scm.warehouseoutbound.model.GovernedEntity;
import com.rollingstone.scm.warehouseoutbound.model.GovernedRepository;

/**
 * The shipment shipping-service made of an outbound order, as its events report it (ShipmentFeedback): status
 * OPEN, BOOKED, MANIFESTED or SHIPPED, carrier and first tracking number. shipping-service owns the shipment.
 */
@Entity
@Table(name = "shipment_projection")
public class ShipmentProjection extends GovernedEntity {

    @Column(name = "order_id", nullable = false, updatable = false)
    private Long orderId;

    @Column(name = "shipment_ref", nullable = false, updatable = false, length = 64)
    private String shipmentRef;

    @Column(name = "status", nullable = false, length = 64)
    private String status;

    @Column(name = "carrier_ref", length = 64)
    private String carrierRef;

    @Column(name = "tracking_number", length = 100)
    private String trackingNumber;

    @Column(name = "shipped_at")
    private Instant shippedAt;

    protected ShipmentProjection() {
    }

    public ShipmentProjection(String tenantId, Long orderId, String shipmentRef) {
        super(tenantId);
        this.orderId = orderId;
        this.shipmentRef = shipmentRef;
    }

    public Long getOrderId() { return orderId; }
    public String getShipmentRef() { return shipmentRef; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public String getCarrierRef() { return carrierRef; }
    public void setCarrierRef(String carrierRef) { this.carrierRef = carrierRef; }
    public String getTrackingNumber() { return trackingNumber; }
    public void setTrackingNumber(String trackingNumber) { this.trackingNumber = trackingNumber; }
    public Instant getShippedAt() { return shippedAt; }
    public void setShippedAt(Instant shippedAt) { this.shippedAt = shippedAt; }

    public interface Repository extends GovernedRepository<ShipmentProjection> {
        List<ShipmentProjection> findByTenantIdAndOrderIdOrderById(String tenantId, Long orderId);
    }
}
