package com.rollingstone.scm.warehouseoutbound.outbound;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import com.rollingstone.scm.warehouseoutbound.model.GovernedEntity;
import com.rollingstone.scm.warehouseoutbound.model.GovernedRepository;

/**
 * How much of a line left in a shipment (append-only; source_event_id makes it count once).
 */
@Entity
@Table(name = "shipment_line_projection")
public class ShipmentLineProjection extends GovernedEntity {

    @Column(name = "order_id", nullable = false, updatable = false)
    private Long orderId;

    @Column(name = "shipment_id", nullable = false, updatable = false)
    private Long shipmentId;

    @Column(name = "line_id", nullable = false, updatable = false)
    private Long lineId;

    @Column(name = "source_event_id", nullable = false, updatable = false, columnDefinition = "binary(16)", length = 16)
    private byte[] sourceEventId;

    @Column(name = "quantity_delta", nullable = false, updatable = false, precision = 20, scale = 6)
    private BigDecimal quantityDelta;

    @Column(name = "occurred_at", nullable = false, updatable = false)
    private Instant occurredAt;

    protected ShipmentLineProjection() {
    }

    public ShipmentLineProjection(String tenantId, Long orderId, Long shipmentId, Long lineId, byte[] sourceEventId, BigDecimal quantityDelta, Instant occurredAt) {
        super(tenantId);
        this.orderId = orderId;
        this.shipmentId = shipmentId;
        this.lineId = lineId;
        this.sourceEventId = sourceEventId;
        this.quantityDelta = quantityDelta;
        this.occurredAt = occurredAt;
    }

    public Long getOrderId() { return orderId; }
    public Long getShipmentId() { return shipmentId; }
    public Long getLineId() { return lineId; }
    public byte[] getSourceEventId() { return sourceEventId; }
    public BigDecimal getQuantityDelta() { return quantityDelta; }
    public Instant getOccurredAt() { return occurredAt; }

    public interface Repository extends GovernedRepository<ShipmentLineProjection> {
        List<ShipmentLineProjection> findByTenantIdAndOrderIdOrderById(String tenantId, Long orderId);
    }
}
