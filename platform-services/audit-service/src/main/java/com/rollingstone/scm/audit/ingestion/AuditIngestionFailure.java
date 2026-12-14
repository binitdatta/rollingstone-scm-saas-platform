package com.rollingstone.scm.audit.ingestion;

import java.time.Instant;
import java.util.Collection;
import java.util.Optional;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

/**
 * A message that could not be ingested. Only coordinates, a sanitized error and the payload hash are kept - never the
 * payload itself, which may be exactly the sensitive data that made it invalid. The message is re-read from Kafka by
 * its coordinates when an operator retries it (while it is still within the topic's retention).
 */
@Entity
@Table(name = "audit_ingestion_failure")
public class AuditIngestionFailure {

    public enum Status { OPEN, RETRIED, RESOLVED, DISCARDED }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "failure_id")
    private Long failureId;

    @Column(name = "event_id", columnDefinition = "char(36)", length = 36)
    private String eventId;

    @Column(name = "source_service", length = 128)
    private String sourceService;

    @Column(name = "topic_name", length = 249)
    private String topicName;

    @Column(name = "partition_no", columnDefinition = "int unsigned")
    private Integer partitionNo;

    @Column(name = "message_offset")
    private Long messageOffset;

    @Column(name = "error_code", nullable = false, length = 128)
    private String errorCode;

    @Column(name = "sanitized_error", length = 1000)
    private String sanitizedError;

    @Column(name = "payload_hash", columnDefinition = "binary(32)", length = 32)
    private byte[] payloadHash;

    @Column(name = "attempt_count", nullable = false, columnDefinition = "int unsigned")
    private Integer attemptCount;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false)
    private Status status;

    @Column(name = "first_seen_at", nullable = false)
    private Instant firstSeenAt;

    @Column(name = "last_seen_at", nullable = false)
    private Instant lastSeenAt;

    protected AuditIngestionFailure() {
    }

    public AuditIngestionFailure(String eventId, String sourceService, String topicName, Integer partitionNo,
                                 Long messageOffset, String errorCode, String sanitizedError, byte[] payloadHash, Instant now) {
        this.eventId = eventId;
        this.sourceService = sourceService;
        this.topicName = topicName;
        this.partitionNo = partitionNo;
        this.messageOffset = messageOffset;
        this.errorCode = errorCode;
        this.sanitizedError = sanitizedError;
        this.payloadHash = payloadHash;
        this.attemptCount = 1;
        this.status = Status.OPEN;
        this.firstSeenAt = now;
        this.lastSeenAt = now;
    }

    /** Seen again (redelivery or operator retry that failed again). */
    public void failedAgain(String errorCode, String sanitizedError, Instant now) {
        this.errorCode = errorCode;
        this.sanitizedError = sanitizedError;
        this.attemptCount = attemptCount + 1;
        this.status = Status.OPEN;
        this.lastSeenAt = now;
    }

    public void resolved(Instant now) {
        this.status = Status.RESOLVED;
        this.lastSeenAt = now;
    }

    public void discarded(Instant now) {
        this.status = Status.DISCARDED;
        this.lastSeenAt = now;
    }

    public Long getFailureId() { return failureId; }
    public String getEventId() { return eventId; }
    public String getSourceService() { return sourceService; }
    public String getTopicName() { return topicName; }
    public Integer getPartitionNo() { return partitionNo; }
    public Long getMessageOffset() { return messageOffset; }
    public String getErrorCode() { return errorCode; }
    public String getSanitizedError() { return sanitizedError; }
    public byte[] getPayloadHash() { return payloadHash; }
    public Integer getAttemptCount() { return attemptCount; }
    public Status getStatus() { return status; }
    public Instant getFirstSeenAt() { return firstSeenAt; }
    public Instant getLastSeenAt() { return lastSeenAt; }

    public interface Repository extends JpaRepository<AuditIngestionFailure, Long> {
        Optional<AuditIngestionFailure> findFirstByTopicNameAndPartitionNoAndMessageOffset(String topic, Integer partition, Long offset);

        Page<AuditIngestionFailure> findByStatusInOrderByLastSeenAtDesc(Collection<Status> statuses, Pageable pageable);

        long countByStatus(Status status);
    }
}
