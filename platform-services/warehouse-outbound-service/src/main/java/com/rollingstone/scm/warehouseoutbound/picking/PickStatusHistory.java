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
 * Every status change of pick work and who made it (append-only).
 */
@Entity
@Table(name = "pick_status_history", catalog = "scm_picking_db")
public class PickStatusHistory extends GovernedEntity {

    @Column(name = "work_id", nullable = false, updatable = false)
    private Long workId;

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

    protected PickStatusHistory() {
    }

    public PickStatusHistory(String tenantId, Long workId, String fromStatus, String toStatus, Instant occurredAt, String actorSubject, String reasonCode) {
        super(tenantId);
        this.workId = workId;
        this.fromStatus = fromStatus;
        this.toStatus = toStatus;
        this.occurredAt = occurredAt;
        this.actorSubject = actorSubject;
        this.reasonCode = reasonCode;
    }

    public Long getWorkId() { return workId; }
    public String getFromStatus() { return fromStatus; }
    public String getToStatus() { return toStatus; }
    public Instant getOccurredAt() { return occurredAt; }
    public String getActorSubject() { return actorSubject; }
    public String getReasonCode() { return reasonCode; }

    public interface Repository extends GovernedRepository<PickStatusHistory> {
        List<PickStatusHistory> findByTenantIdAndWorkIdInOrderById(String tenantId, Collection<Long> workIds);
    }
}
