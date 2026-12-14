package com.rollingstone.scm.platform.outbox;

import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * A business event recorded in the SAME database transaction as the state change it describes
 * (transactional outbox). Either both the tenant row and its TenantActivated event are committed, or neither is;
 * Kafka being down can delay an event but can never lose it or publish one for a rolled-back change.
 */
@Entity
@Table(name = "outbox_event")
public class OutboxEvent {

    public enum Status { PENDING, PROCESSING, PUBLISHED, FAILED }

    @Id
    @Column(name = "event_id", columnDefinition = "char(36)", length = 36)
    private String eventId;

    @Column(name = "tenant_public_id", columnDefinition = "char(36)", length = 36)
    private String tenantPublicId;

    @Column(name = "aggregate_type", nullable = false, length = 128)
    private String aggregateType;

    @Column(name = "aggregate_id", nullable = false, length = 128)
    private String aggregateId;

    @Column(name = "aggregate_version", nullable = false)
    private Long aggregateVersion;

    @Column(name = "event_type", nullable = false, length = 128)
    private String eventType;

    @Column(name = "schema_version", nullable = false)
    private Short schemaVersion;

    @Column(name = "payload", nullable = false, columnDefinition = "json")
    private String payload;

    @Column(name = "headers", columnDefinition = "json")
    private String headers;

    @Column(name = "occurred_at", nullable = false)
    private Instant occurredAt;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false)
    private Status status;

    @Column(name = "attempt_count", nullable = false)
    private Integer attemptCount;

    @Column(name = "next_attempt_at", nullable = false)
    private Instant nextAttemptAt;

    @Column(name = "lease_until")
    private Instant leaseUntil;

    @Column(name = "published_at")
    private Instant publishedAt;

    protected OutboxEvent() {
    }

    public OutboxEvent(String eventId, String tenantPublicId, String aggregateType, String aggregateId, long aggregateVersion,
                       String eventType, short schemaVersion, String payload, String headers, Instant occurredAt) {
        this.eventId = eventId;
        this.tenantPublicId = tenantPublicId;
        this.aggregateType = aggregateType;
        this.aggregateId = aggregateId;
        this.aggregateVersion = aggregateVersion;
        this.eventType = eventType;
        this.schemaVersion = schemaVersion;
        this.payload = payload;
        this.headers = headers;
        this.occurredAt = occurredAt;
        this.status = Status.PENDING;
        this.attemptCount = 0;
        this.nextAttemptAt = occurredAt;
    }

    public void markPublished(Instant now) {
        status = Status.PUBLISHED;
        publishedAt = now;
        leaseUntil = null;
    }

    /** Exponential backoff (2, 4, 8 ... capped at 300 s); FAILED after maxAttempts for manual investigation. */
    public void markAttemptFailed(Instant now, int maxAttempts) {
        attemptCount = attemptCount + 1;
        leaseUntil = null;
        if (attemptCount >= maxAttempts) {
            status = Status.FAILED;
        } else {
            status = Status.PENDING;
            nextAttemptAt = now.plusSeconds(Math.min(300L, 1L << Math.min(attemptCount, 8)));
        }
    }

    /** Operator action: put a FAILED event back in the queue. */
    public void requeue(Instant now) {
        status = Status.PENDING;
        attemptCount = 0;
        nextAttemptAt = now;
        leaseUntil = null;
    }

    public String getEventId() { return eventId; }
    public String getTenantPublicId() { return tenantPublicId; }
    public String getAggregateType() { return aggregateType; }
    public String getAggregateId() { return aggregateId; }
    public Long getAggregateVersion() { return aggregateVersion; }
    public String getEventType() { return eventType; }
    public Short getSchemaVersion() { return schemaVersion; }
    public String getPayload() { return payload; }
    public String getHeaders() { return headers; }
    public Instant getOccurredAt() { return occurredAt; }
    public Status getStatus() { return status; }
    public Integer getAttemptCount() { return attemptCount; }
    public Instant getNextAttemptAt() { return nextAttemptAt; }
    public Instant getLeaseUntil() { return leaseUntil; }
    public Instant getPublishedAt() { return publishedAt; }
}
