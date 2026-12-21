package com.rollingstone.scm.warehouseoutbound.picking;

import java.time.Instant;
import java.util.Collection;
import java.util.List;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import com.rollingstone.scm.warehouseoutbound.model.GovernedEntity;
import com.rollingstone.scm.warehouseoutbound.model.GovernedRepository;

/**
 * A container put down at a staging location for the next step (target_domain SHIPPING).
 */
@Entity
@Table(name = "pick_handoff", catalog = "scm_picking_db")
public class PickHandoff extends GovernedEntity {

    @Column(name = "container_id", nullable = false, updatable = false)
    private Long containerId;

    @Column(name = "handoff_uuid", nullable = false, updatable = false, columnDefinition = "binary(16)", length = 16)
    private byte[] handoffUuid;

    @Column(name = "destination_location_ref", nullable = false, updatable = false, length = 64)
    private String destinationLocationRef;

    @Column(name = "target_domain", nullable = false, updatable = false, length = 64)
    private String targetDomain;

    @Column(name = "status", nullable = false, length = 64)
    private String status;

    @Column(name = "handed_at")
    private Instant handedAt;

    protected PickHandoff() {
    }

    public PickHandoff(String tenantId, Long containerId, byte[] handoffUuid, String destinationLocationRef, String targetDomain) {
        super(tenantId);
        this.containerId = containerId;
        this.handoffUuid = handoffUuid;
        this.destinationLocationRef = destinationLocationRef;
        this.targetDomain = targetDomain;
    }

    public Long getContainerId() { return containerId; }
    public byte[] getHandoffUuid() { return handoffUuid; }
    public String getDestinationLocationRef() { return destinationLocationRef; }
    public String getTargetDomain() { return targetDomain; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public Instant getHandedAt() { return handedAt; }
    public void setHandedAt(Instant handedAt) { this.handedAt = handedAt; }

    public interface Repository extends GovernedRepository<PickHandoff> {
        List<PickHandoff> findByTenantIdAndContainerIdInOrderById(String tenantId, Collection<Long> containerIds);
    }
}
