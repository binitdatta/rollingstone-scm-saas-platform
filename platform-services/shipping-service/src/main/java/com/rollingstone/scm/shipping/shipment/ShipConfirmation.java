package com.rollingstone.scm.shipping.shipment;

import java.time.Instant;
import java.util.Optional;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import com.rollingstone.scm.shipping.model.GovernedEntity;
import com.rollingstone.scm.shipping.model.GovernedRepository;

/**
 * The shipment left the building (written once, when its manifest was closed; append-only). confirmation_uuid is the
 * id warehouse-outbound counts the shipment by.
 */
@Entity
@Table(name = "ship_confirmation")
public class ShipConfirmation extends GovernedEntity {

    @Column(name = "shipment_id", nullable = false, updatable = false)
    private Long shipmentId;

    @Column(name = "confirmation_uuid", nullable = false, updatable = false, columnDefinition = "binary(16)", length = 16)
    private byte[] confirmationUuid;

    @Column(name = "status", nullable = false, updatable = false, length = 64)
    private String status;

    @Column(name = "requested_at", nullable = false, updatable = false)
    private Instant requestedAt;

    @Column(name = "committed_at", updatable = false)
    private Instant committedAt;

    protected ShipConfirmation() {
    }

    public ShipConfirmation(String tenantId, Long shipmentId, byte[] confirmationUuid, String status, Instant requestedAt, Instant committedAt) {
        super(tenantId);
        this.shipmentId = shipmentId;
        this.confirmationUuid = confirmationUuid;
        this.status = status;
        this.requestedAt = requestedAt;
        this.committedAt = committedAt;
    }

    public Long getShipmentId() { return shipmentId; }
    public byte[] getConfirmationUuid() { return confirmationUuid; }
    public String getStatus() { return status; }
    public Instant getRequestedAt() { return requestedAt; }
    public Instant getCommittedAt() { return committedAt; }

    public interface Repository extends GovernedRepository<ShipConfirmation> {
        Optional<ShipConfirmation> findByTenantIdAndShipmentId(String tenantId, Long shipmentId);
    }
}
