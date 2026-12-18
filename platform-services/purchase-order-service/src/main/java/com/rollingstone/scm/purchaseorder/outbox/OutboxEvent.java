package com.rollingstone.scm.purchaseorder.outbox;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * A domain event recorded in the SAME transaction as the change it describes (transactional outbox). Kafka being
 * down can delay an event but never lose it, and a rolled-back change never produces one.
 * The payload is the complete event envelope as published on {@code scm.purchase-order.events.v1}.
 */
@Entity
@Table(name = "outbox_event")
public class OutboxEvent {

    public enum Status { PENDING, CLAIMED, PUBLISHED, FAILED }

    @Id
    @Column(name = "event_id")
    private UUID eventId;

    @Column(name = "tenant_id", nullable = false, length = 64)
    private String tenantId;

    @Column(name = "aggregate_type", nullable = false, length = 64)
    private String aggregateType;

    @Column(name = "aggregate_id", nullable = false)
    private Long aggregateId;

    @Column(name = "aggregate_version", nullable = false)
    private Long aggregateVersion;

    @Column(name = "event_type", nullable = false, length = 100)
    private String eventType;

    @Column(name = "schema_version", nullable = false, columnDefinition = "smallint unsigned")
    private Integer schemaVersion;

    @Column(name = "payload", nullable = false, columnDefinition = "json")
    private String payload;

    @Column(name = "correlation_id", nullable = false, length = 64)
    private String correlationId;

    @Column(name = "occurred_at", nullable = false)
    private Instant occurredAt;

    @Column(name = "available_at", nullable = false)
    private Instant availableAt;

    @Enumerated(EnumType.STRING)
    @Column(name = "publish_status", nullable = false)
    private Status publishStatus;

    @Column(name = "attempt_count", nullable = false, columnDefinition = "int unsigned")
    private Integer attemptCount;

    @Column(name = "lease_owner", length = 100)
    private String leaseOwner;

    @Column(name = "lease_until")
    private Instant leaseUntil;

    @Column(name = "published_at")
    private Instant publishedAt;

    @Column(name = "last_error", length = 1000)
    private String lastError;

    protected OutboxEvent() {
    }

    public OutboxEvent(UUID eventId, String tenantId, String aggregateType, long aggregateId, long aggregateVersion,
                       String eventType, String payload, String correlationId, Instant occurredAt) {
        this.eventId = eventId;
        this.tenantId = tenantId;
        this.aggregateType = aggregateType;
        this.aggregateId = aggregateId;
        this.aggregateVersion = aggregateVersion;
        this.eventType = eventType;
        this.schemaVersion = 1;
        this.payload = payload;
        this.correlationId = correlationId;
        this.occurredAt = occurredAt;
        this.availableAt = occurredAt;
        this.publishStatus = Status.PENDING;
        this.attemptCount = 0;
    }

    public void markPublished(Instant now) {
        publishStatus = Status.PUBLISHED;
        publishedAt = now;
        leaseOwner = null;
        leaseUntil = null;
        lastError = null;
    }

    /** Exponential backoff (2, 4, 8 ... capped at 300 s); FAILED after maxAttempts for an operator to look at. */
    public void markAttemptFailed(Instant now, int maxAttempts, String error) {
        attemptCount = attemptCount + 1;
        leaseOwner = null;
        leaseUntil = null;
        lastError = error == null ? null : error.substring(0, Math.min(error.length(), 1000));
        if (attemptCount >= maxAttempts) {
            publishStatus = Status.FAILED;
        } else {
            publishStatus = Status.PENDING;
            availableAt = now.plusSeconds(Math.min(300L, 1L << Math.min(attemptCount, 8)));
        }
    }

    public UUID getEventId() { return eventId; }
    public String getTenantId() { return tenantId; }
    public String getAggregateType() { return aggregateType; }
    public Long getAggregateId() { return aggregateId; }
    public Long getAggregateVersion() { return aggregateVersion; }
    public String getEventType() { return eventType; }
    public int getSchemaVersion() { return schemaVersion; }
    public String getPayload() { return payload; }
    public String getCorrelationId() { return correlationId; }
    public Instant getOccurredAt() { return occurredAt; }
    public Status getPublishStatus() { return publishStatus; }
    public int getAttemptCount() { return attemptCount; }
    public Instant getPublishedAt() { return publishedAt; }
    public String getLastError() { return lastError; }
}
