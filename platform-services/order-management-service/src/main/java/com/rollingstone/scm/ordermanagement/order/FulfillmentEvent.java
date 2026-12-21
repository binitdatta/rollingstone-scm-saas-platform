package com.rollingstone.scm.ordermanagement.order;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import com.rollingstone.scm.ordermanagement.model.GovernedEntity;
import com.rollingstone.scm.ordermanagement.model.GovernedRepository;

/**
 * What happened to a fulfillment order (released, shipped ...; append-only); source_event_id makes it count once.
 */
@Entity
@Table(name = "fulfillment_event")
public class FulfillmentEvent extends GovernedEntity {

    @Column(name = "fulfillment_id", nullable = false, updatable = false)
    private Long fulfillmentId;

    @Column(name = "fulfillment_line_id", updatable = false)
    private Long fulfillmentLineId;

    @Column(name = "source_event_id", nullable = false, updatable = false, columnDefinition = "binary(16)", length = 16)
    private byte[] sourceEventId;

    @Column(name = "event_type", nullable = false, updatable = false, length = 64)
    private String eventType;

    @Column(name = "quantity_delta", nullable = false, updatable = false, precision = 20, scale = 6)
    private BigDecimal quantityDelta;

    @Column(name = "occurred_at", nullable = false, updatable = false)
    private Instant occurredAt;

    protected FulfillmentEvent() {
    }

    public FulfillmentEvent(String tenantId, Long fulfillmentId, Long fulfillmentLineId, byte[] sourceEventId, String eventType, BigDecimal quantityDelta, Instant occurredAt) {
        super(tenantId);
        this.fulfillmentId = fulfillmentId;
        this.fulfillmentLineId = fulfillmentLineId;
        this.sourceEventId = sourceEventId;
        this.eventType = eventType;
        this.quantityDelta = quantityDelta;
        this.occurredAt = occurredAt;
    }

    public Long getFulfillmentId() { return fulfillmentId; }
    public Long getFulfillmentLineId() { return fulfillmentLineId; }
    public byte[] getSourceEventId() { return sourceEventId; }
    public String getEventType() { return eventType; }
    public BigDecimal getQuantityDelta() { return quantityDelta; }
    public Instant getOccurredAt() { return occurredAt; }

    public interface Repository extends GovernedRepository<FulfillmentEvent> {
        List<FulfillmentEvent> findByTenantIdAndFulfillmentIdOrderById(String tenantId, Long fulfillmentId);

        boolean existsByTenantIdAndSourceEventId(String tenantId, byte[] sourceEventId);
    }
}
