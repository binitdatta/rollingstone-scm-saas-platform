package com.rollingstone.scm.ordermanagement.order;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import com.rollingstone.scm.ordermanagement.model.GovernedEntity;
import com.rollingstone.scm.ordermanagement.model.GovernedRepository;

/**
 * The order as it was placed (revision 1) and after each change of a placed order (append-only, canonical JSON).
 */
@Entity
@Table(name = "order_revision")
public class OrderRevision extends GovernedEntity {

    @Column(name = "order_id", nullable = false, updatable = false)
    private Long orderId;

    @Column(name = "revision", nullable = false, updatable = false)
    private Integer revision;

    @Column(name = "snapshot", nullable = false, updatable = false, columnDefinition = "json")
    private String snapshot;

    @Column(name = "changed_at", nullable = false, updatable = false)
    private Instant changedAt;

    protected OrderRevision() {
    }

    public OrderRevision(String tenantId, Long orderId, Integer revision, String snapshot, Instant changedAt) {
        super(tenantId);
        this.orderId = orderId;
        this.revision = revision;
        this.snapshot = snapshot;
        this.changedAt = changedAt;
    }

    public Long getOrderId() { return orderId; }
    public Integer getRevision() { return revision; }
    public String getSnapshot() { return snapshot; }
    public Instant getChangedAt() { return changedAt; }

    public interface Repository extends GovernedRepository<OrderRevision> {
        List<OrderRevision> findByTenantIdAndOrderIdOrderByRevision(String tenantId, Long orderId);

        Optional<OrderRevision> findByTenantIdAndOrderIdAndRevision(String tenantId, Long orderId, Integer revision);
    }
}
