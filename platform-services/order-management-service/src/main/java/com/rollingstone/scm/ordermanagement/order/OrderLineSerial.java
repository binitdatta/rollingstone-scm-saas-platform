package com.rollingstone.scm.ordermanagement.order;

import java.time.Instant;
import java.util.Collection;
import java.util.List;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import com.rollingstone.scm.ordermanagement.model.GovernedEntity;
import com.rollingstone.scm.ordermanagement.model.GovernedRepository;

/**
 * A serial-numbered unit that left for an order line (append-only), as the warehouse reported it when it was picked.
 */
@Entity
@Table(name = "order_line_serial")
public class OrderLineSerial extends GovernedEntity {

    @Column(name = "order_line_id", nullable = false, updatable = false)
    private Long orderLineId;

    @Column(name = "fulfillment_line_id", nullable = false, updatable = false)
    private Long fulfillmentLineId;

    @Column(name = "item_ref", nullable = false, updatable = false, length = 64)
    private String itemRef;

    @Column(name = "serial_number", nullable = false, updatable = false, length = 200)
    private String serialNumber;

    @Column(name = "picked_at", nullable = false, updatable = false)
    private Instant pickedAt;

    protected OrderLineSerial() {
    }

    public OrderLineSerial(String tenantId, Long orderLineId, Long fulfillmentLineId, String itemRef, String serialNumber, Instant pickedAt) {
        super(tenantId);
        this.orderLineId = orderLineId;
        this.fulfillmentLineId = fulfillmentLineId;
        this.itemRef = itemRef;
        this.serialNumber = serialNumber;
        this.pickedAt = pickedAt;
    }

    public Long getOrderLineId() { return orderLineId; }
    public Long getFulfillmentLineId() { return fulfillmentLineId; }
    public String getItemRef() { return itemRef; }
    public String getSerialNumber() { return serialNumber; }
    public Instant getPickedAt() { return pickedAt; }

    public interface Repository extends GovernedRepository<OrderLineSerial> {
        List<OrderLineSerial> findByTenantIdAndOrderLineIdInOrderById(String tenantId, Collection<Long> orderLineIds);

        boolean existsByTenantIdAndFulfillmentLineIdAndSerialNumber(String tenantId, Long fulfillmentLineId, String serialNumber);
    }
}
