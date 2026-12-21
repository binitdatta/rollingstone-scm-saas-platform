package com.rollingstone.scm.shipping.shipment;

import java.time.Instant;
import java.util.List;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import com.rollingstone.scm.shipping.model.GovernedEntity;
import com.rollingstone.scm.shipping.model.GovernedRepository;

/**
 * Every status change of a shipment and who made it (append-only).
 */
@Entity
@Table(name = "shipment_status_history")
public class ShipmentStatusHistory extends GovernedEntity {

    @Column(name = "shipment_id", nullable = false, updatable = false)
    private Long shipmentId;

    @Column(name = "from_status", updatable = false, length = 64)
    private String fromStatus;

    @Column(name = "to_status", nullable = false, updatable = false, length = 64)
    private String toStatus;

    @Column(name = "occurred_at", nullable = false, updatable = false)
    private Instant occurredAt;

    @Column(name = "actor_subject", nullable = false, updatable = false, length = 255)
    private String actorSubject;

    @Column(name = "reason_code", updatable = false, length = 64)
    private String reasonCode;

    @Column(name = "comment", updatable = false, length = 1000)
    private String comment;

    protected ShipmentStatusHistory() {
    }

    public ShipmentStatusHistory(String tenantId, Long shipmentId, String fromStatus, String toStatus, Instant occurredAt, String actorSubject, String reasonCode, String comment) {
        super(tenantId);
        this.shipmentId = shipmentId;
        this.fromStatus = fromStatus;
        this.toStatus = toStatus;
        this.occurredAt = occurredAt;
        this.actorSubject = actorSubject;
        this.reasonCode = reasonCode;
        this.comment = comment;
    }

    public Long getShipmentId() { return shipmentId; }
    public String getFromStatus() { return fromStatus; }
    public String getToStatus() { return toStatus; }
    public Instant getOccurredAt() { return occurredAt; }
    public String getActorSubject() { return actorSubject; }
    public String getReasonCode() { return reasonCode; }
    public String getComment() { return comment; }

    public interface Repository extends GovernedRepository<ShipmentStatusHistory> {
        List<ShipmentStatusHistory> findByTenantIdAndShipmentIdOrderById(String tenantId, Long shipmentId);
    }
}
