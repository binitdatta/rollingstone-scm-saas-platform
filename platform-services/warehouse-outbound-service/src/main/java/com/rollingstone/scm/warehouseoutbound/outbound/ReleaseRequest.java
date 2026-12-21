package com.rollingstone.scm.warehouseoutbound.outbound;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import com.rollingstone.scm.warehouseoutbound.model.GovernedEntity;
import com.rollingstone.scm.warehouseoutbound.model.GovernedRepository;

/**
 * A release of an outbound order to picking (release_key makes a retried request count once): the pick run it built
 * is in scm_picking_db (pick_run.release_request_ref).
 */
@Entity
@Table(name = "release_request")
public class ReleaseRequest extends GovernedEntity {

    @Column(name = "order_id", nullable = false, updatable = false)
    private Long orderId;

    @Column(name = "release_key", nullable = false, updatable = false, length = 64)
    private String releaseKey;

    @Column(name = "status", nullable = false, length = 64)
    private String status;

    @Column(name = "release_mode", nullable = false, updatable = false, length = 64)
    private String releaseMode;

    @Column(name = "requested_at", nullable = false, updatable = false)
    private Instant requestedAt;

    @Column(name = "accepted_at")
    private Instant acceptedAt;

    protected ReleaseRequest() {
    }

    public ReleaseRequest(String tenantId, Long orderId, String releaseKey, String releaseMode, Instant requestedAt) {
        super(tenantId);
        this.orderId = orderId;
        this.releaseKey = releaseKey;
        this.releaseMode = releaseMode;
        this.requestedAt = requestedAt;
    }

    public Long getOrderId() { return orderId; }
    public String getReleaseKey() { return releaseKey; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public String getReleaseMode() { return releaseMode; }
    public Instant getRequestedAt() { return requestedAt; }
    public Instant getAcceptedAt() { return acceptedAt; }
    public void setAcceptedAt(Instant acceptedAt) { this.acceptedAt = acceptedAt; }

    public interface Repository extends GovernedRepository<ReleaseRequest> {
        List<ReleaseRequest> findByTenantIdAndOrderIdOrderById(String tenantId, Long orderId);

        Optional<ReleaseRequest> findByTenantIdAndReleaseKey(String tenantId, String releaseKey);
    }
}
