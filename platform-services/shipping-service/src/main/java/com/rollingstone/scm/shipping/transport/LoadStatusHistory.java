package com.rollingstone.scm.shipping.transport;

import java.time.Instant;
import java.util.List;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import com.rollingstone.scm.shipping.model.GovernedEntity;
import com.rollingstone.scm.shipping.model.GovernedRepository;

/**
 * Every status a load had. Append-only.
 */
@Entity
@Table(name = "load_status_history", catalog = "scm_transportation_execution_db")
public class LoadStatusHistory extends GovernedEntity {

    @Column(name = "load_id", nullable = false, updatable = false)
    private Long loadId;

    @Column(name = "event_uuid", nullable = false, updatable = false, columnDefinition = "binary(16)", length = 16)
    private byte[] eventUuid;

    @Column(name = "previous_status", updatable = false, length = 64)
    private String previousStatus;

    @Column(name = "next_status", nullable = false, updatable = false, length = 64)
    private String nextStatus;

    @Column(name = "occurred_at", nullable = false, updatable = false)
    private Instant occurredAt;

    @Column(name = "reason", updatable = false, length = 64)
    private String reason;

    @Column(name = "comment", updatable = false, length = 1000)
    private String comment;

    protected LoadStatusHistory() {
    }

    public LoadStatusHistory(String tenantId, Long loadId, byte[] eventUuid, String previousStatus, String nextStatus, Instant occurredAt, String reason, String comment) {
        super(tenantId);
        this.loadId = loadId;
        this.eventUuid = eventUuid;
        this.previousStatus = previousStatus;
        this.nextStatus = nextStatus;
        this.occurredAt = occurredAt;
        this.reason = reason;
        this.comment = comment;
    }

    public Long getLoadId() { return loadId; }
    public byte[] getEventUuid() { return eventUuid; }
    public String getPreviousStatus() { return previousStatus; }
    public String getNextStatus() { return nextStatus; }
    public Instant getOccurredAt() { return occurredAt; }
    public String getReason() { return reason; }
    public String getComment() { return comment; }

    public interface Repository extends GovernedRepository<LoadStatusHistory> {
        List<LoadStatusHistory> findByTenantIdAndLoadIdOrderById(String tenantId, Long loadId);
    }
}
