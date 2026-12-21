package com.rollingstone.scm.ordermanagement.order;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Collection;
import java.util.List;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import com.rollingstone.scm.ordermanagement.model.GovernedEntity;
import com.rollingstone.scm.ordermanagement.model.GovernedRepository;

/**
 * What inventory confirmed for a reservation (append-only): ALLOCATED, RELEASED or ISSUED and how much; event_id is
 * the command id, so a confirmation is recorded once.
 */
@Entity
@Table(name = "reservation_event")
public class ReservationEvent extends GovernedEntity {

    @Column(name = "reservation_id", nullable = false, updatable = false)
    private Long reservationId;

    @Column(name = "event_id", nullable = false, updatable = false, columnDefinition = "binary(16)", length = 16)
    private byte[] eventId;

    @Column(name = "event_type", nullable = false, updatable = false, length = 64)
    private String eventType;

    @Column(name = "quantity", nullable = false, updatable = false, precision = 20, scale = 6)
    private BigDecimal quantity;

    @Column(name = "occurred_at", nullable = false, updatable = false)
    private Instant occurredAt;

    protected ReservationEvent() {
    }

    public ReservationEvent(String tenantId, Long reservationId, byte[] eventId, String eventType, BigDecimal quantity, Instant occurredAt) {
        super(tenantId);
        this.reservationId = reservationId;
        this.eventId = eventId;
        this.eventType = eventType;
        this.quantity = quantity;
        this.occurredAt = occurredAt;
    }

    public Long getReservationId() { return reservationId; }
    public byte[] getEventId() { return eventId; }
    public String getEventType() { return eventType; }
    public BigDecimal getQuantity() { return quantity; }
    public Instant getOccurredAt() { return occurredAt; }

    public interface Repository extends GovernedRepository<ReservationEvent> {
        List<ReservationEvent> findByTenantIdAndReservationIdInOrderById(String tenantId, Collection<Long> reservationIds);

        boolean existsByTenantIdAndEventId(String tenantId, byte[] eventId);
    }
}
