package com.rollingstone.scm.ordermanagement.order;

import java.time.Instant;
import java.util.List;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import com.rollingstone.scm.ordermanagement.model.GovernedEntity;
import com.rollingstone.scm.ordermanagement.model.GovernedRepository;

/**
 * The hand-off of a fulfillment order to the warehouse system (target WAREHOUSE_OUTBOUND). WAITING until that service
 * exists and accepts it; the FulfillmentReleased event carries the same command id.
 */
@Entity
@Table(name = "fulfillment_dispatch")
public class FulfillmentDispatch extends GovernedEntity {

    @Column(name = "fulfillment_id", nullable = false, updatable = false)
    private Long fulfillmentId;

    @Column(name = "command_id", nullable = false, updatable = false, columnDefinition = "binary(16)", length = 16)
    private byte[] commandId;

    @Column(name = "target_system", nullable = false, updatable = false, length = 64)
    private String targetSystem;

    @Column(name = "status", nullable = false, length = 64)
    private String status;

    @Column(name = "sent_at")
    private Instant sentAt;

    @Column(name = "accepted_at")
    private Instant acceptedAt;

    @Column(name = "external_fulfillment_ref")
    private Long externalFulfillmentRef;

    protected FulfillmentDispatch() {
    }

    public FulfillmentDispatch(String tenantId, Long fulfillmentId, byte[] commandId, String targetSystem) {
        super(tenantId);
        this.fulfillmentId = fulfillmentId;
        this.commandId = commandId;
        this.targetSystem = targetSystem;
    }

    public Long getFulfillmentId() { return fulfillmentId; }
    public byte[] getCommandId() { return commandId; }
    public String getTargetSystem() { return targetSystem; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public Instant getSentAt() { return sentAt; }
    public void setSentAt(Instant sentAt) { this.sentAt = sentAt; }
    public Instant getAcceptedAt() { return acceptedAt; }
    public void setAcceptedAt(Instant acceptedAt) { this.acceptedAt = acceptedAt; }
    public Long getExternalFulfillmentRef() { return externalFulfillmentRef; }
    public void setExternalFulfillmentRef(Long externalFulfillmentRef) { this.externalFulfillmentRef = externalFulfillmentRef; }

    public interface Repository extends GovernedRepository<FulfillmentDispatch> {
        List<FulfillmentDispatch> findByTenantIdAndFulfillmentIdOrderById(String tenantId, Long fulfillmentId);
    }
}
