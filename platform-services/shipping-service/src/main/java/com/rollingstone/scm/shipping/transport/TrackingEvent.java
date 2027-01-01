package com.rollingstone.scm.shipping.transport;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import com.rollingstone.scm.shipping.model.GovernedEntity;
import com.rollingstone.scm.shipping.model.GovernedRepository;

/**
 * What the carrier told us on the way: PROGRESS, or DELAYED with the new day of delivery. Append-only.
 */
@Entity
@Table(name = "tracking_event", catalog = "scm_transportation_execution_db")
public class TrackingEvent extends GovernedEntity {

    @Column(name = "load_id", nullable = false, updatable = false)
    private Long loadId;

    @Column(name = "source_system", nullable = false, updatable = false, length = 64)
    private String sourceSystem;

    @Column(name = "external_event_id", nullable = false, updatable = false, length = 100)
    private String externalEventId;

    @Column(name = "event_type", nullable = false, updatable = false, length = 64)
    private String eventType;

    @Column(name = "occurred_at", nullable = false, updatable = false)
    private Instant occurredAt;

    @Column(name = "received_at", nullable = false, updatable = false)
    private Instant receivedAt;

    @Column(name = "place", updatable = false, length = 200)
    private String place;

    @Column(name = "expected_delivery", updatable = false)
    private LocalDate expectedDelivery;

    @Column(name = "comment", updatable = false, length = 1000)
    private String comment;

    protected TrackingEvent() {
    }

    public TrackingEvent(String tenantId, Long loadId, String sourceSystem, String externalEventId, String eventType, Instant occurredAt, Instant receivedAt, String place, LocalDate expectedDelivery, String comment) {
        super(tenantId);
        this.loadId = loadId;
        this.sourceSystem = sourceSystem;
        this.externalEventId = externalEventId;
        this.eventType = eventType;
        this.occurredAt = occurredAt;
        this.receivedAt = receivedAt;
        this.place = place;
        this.expectedDelivery = expectedDelivery;
        this.comment = comment;
    }

    public Long getLoadId() { return loadId; }
    public String getSourceSystem() { return sourceSystem; }
    public String getExternalEventId() { return externalEventId; }
    public String getEventType() { return eventType; }
    public Instant getOccurredAt() { return occurredAt; }
    public Instant getReceivedAt() { return receivedAt; }
    public String getPlace() { return place; }
    public LocalDate getExpectedDelivery() { return expectedDelivery; }
    public String getComment() { return comment; }

    public interface Repository extends GovernedRepository<TrackingEvent> {
        List<TrackingEvent> findByTenantIdAndLoadIdOrderById(String tenantId, Long loadId);
    }
}
