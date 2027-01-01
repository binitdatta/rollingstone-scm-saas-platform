package com.rollingstone.scm.ordermanagement.returns;

import java.time.Instant;
import java.util.List;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import com.rollingstone.scm.ordermanagement.model.GovernedEntity;
import com.rollingstone.scm.ordermanagement.model.GovernedRepository;

/**
 * Every status a return had. Append-only.
 */
@Entity
@Table(name = "return_status_history", catalog = "scm_returns_db")
public class ReturnStatusHistory extends GovernedEntity {

    @Column(name = "authorization_id", nullable = false, updatable = false)
    private Long authorizationId;

    @Column(name = "event_uuid", nullable = false, updatable = false, columnDefinition = "binary(16)", length = 16)
    private byte[] eventUuid;

    @Column(name = "from_status", updatable = false, length = 64)
    private String fromStatus;

    @Column(name = "to_status", nullable = false, updatable = false, length = 64)
    private String toStatus;

    @Column(name = "occurred_at", nullable = false, updatable = false)
    private Instant occurredAt;

    @Column(name = "reason_code", updatable = false, length = 64)
    private String reasonCode;

    @Column(name = "comment", updatable = false, length = 1000)
    private String comment;

    protected ReturnStatusHistory() {
    }

    public ReturnStatusHistory(String tenantId, Long authorizationId, byte[] eventUuid, String fromStatus, String toStatus, Instant occurredAt, String reasonCode, String comment) {
        super(tenantId);
        this.authorizationId = authorizationId;
        this.eventUuid = eventUuid;
        this.fromStatus = fromStatus;
        this.toStatus = toStatus;
        this.occurredAt = occurredAt;
        this.reasonCode = reasonCode;
        this.comment = comment;
    }

    public Long getAuthorizationId() { return authorizationId; }
    public byte[] getEventUuid() { return eventUuid; }
    public String getFromStatus() { return fromStatus; }
    public String getToStatus() { return toStatus; }
    public Instant getOccurredAt() { return occurredAt; }
    public String getReasonCode() { return reasonCode; }
    public String getComment() { return comment; }

    public interface Repository extends GovernedRepository<ReturnStatusHistory> {
        List<ReturnStatusHistory> findByTenantIdAndAuthorizationIdOrderById(String tenantId, Long authorizationId);
    }
}
