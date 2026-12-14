package com.rollingstone.scm.audit.operations;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.OffsetSpec;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.common.TopicPartition;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.rollingstone.scm.audit.common.error.ApiException;
import com.rollingstone.scm.audit.common.security.Roles;
import com.rollingstone.scm.audit.common.web.PageResponse;
import com.rollingstone.scm.audit.config.ScmAuditProperties;
import com.rollingstone.scm.audit.ingestion.AuditIngestionFailure;
import com.rollingstone.scm.audit.ingestion.FailureRecorder;
import com.rollingstone.scm.audit.ingestion.IngestionService;
import com.rollingstone.scm.audit.ingestion.InvalidAuditEventException;
import com.rollingstone.scm.audit.query.SelfAudit;

/**
 * Operating the ingestion pipeline: parked messages (list, retry, discard) and consumer lag. Operators see message
 * coordinates, error codes and payload hashes - never payloads (least privilege for platform-support).
 */
@Service
public class IngestionOpsService {

    public record FailureView(long failureId, String eventId, String sourceService, String topic, Integer partition,
                              Long offset, String errorCode, String sanitizedError, String payloadSha256, int attemptCount,
                              AuditIngestionFailure.Status status, Instant firstSeenAt, Instant lastSeenAt) {
        static FailureView of(AuditIngestionFailure f) {
            return new FailureView(f.getFailureId(), f.getEventId(), f.getSourceService(), f.getTopicName(), f.getPartitionNo(),
                    f.getMessageOffset(), f.getErrorCode(), f.getSanitizedError(),
                    f.getPayloadHash() == null ? null : HexFormat.of().formatHex(f.getPayloadHash()), f.getAttemptCount(),
                    f.getStatus(), f.getFirstSeenAt(), f.getLastSeenAt());
        }
    }

    public record PartitionLag(String topic, int partition, Long committedOffset, long endOffset, long lag) {
    }

    public record Lag(boolean available, String consumerGroup, long totalLag, List<PartitionLag> partitions,
                      Map<String, Long> failuresByStatus, String message) {
    }

    public record RetryResult(long failureId, String outcome, AuditIngestionFailure.Status status, String errorCode) {
    }

    private final AuditIngestionFailure.Repository failures;
    private final org.springframework.beans.factory.ObjectProvider<com.rollingstone.scm.audit.collector.KeycloakEventCollector> collector;
    private final IngestionService ingestion;
    private final FailureRecorder recorder;
    private final ConsumerFactory<String, String> consumerFactory;
    private final KafkaAdmin kafkaAdmin;
    private final SelfAudit selfAudit;
    private final ScmAuditProperties.Ingestion config;
    private final String consumerGroup;
    private final Clock clock;

    public IngestionOpsService(AuditIngestionFailure.Repository failures,
                               org.springframework.beans.factory.ObjectProvider<com.rollingstone.scm.audit.collector.KeycloakEventCollector> collector,
                               IngestionService ingestion, FailureRecorder recorder,
                               ConsumerFactory<String, String> consumerFactory, KafkaAdmin kafkaAdmin, SelfAudit selfAudit,
                               ScmAuditProperties properties,
                               @Value("${spring.kafka.consumer.group-id:scm-audit-service}") String consumerGroup, Clock clock) {
        this.failures = failures;
        this.collector = collector;
        this.ingestion = ingestion;
        this.recorder = recorder;
        this.consumerFactory = consumerFactory;
        this.kafkaAdmin = kafkaAdmin;
        this.selfAudit = selfAudit;
        this.config = properties.ingestion();
        this.consumerGroup = consumerGroup;
        this.clock = clock;
    }

    @PreAuthorize(Roles.CAN_VIEW_INGESTION)
    @Transactional(readOnly = true)
    public PageResponse<FailureView> failures(List<AuditIngestionFailure.Status> statuses, int page, int size) {
        var wanted = statuses == null || statuses.isEmpty() ? EnumSet.of(AuditIngestionFailure.Status.OPEN) : EnumSet.copyOf(statuses);
        Page<AuditIngestionFailure> p = failures.findByStatusInOrderByLastSeenAtDesc(wanted, com.rollingstone.scm.audit.common.web.Paging.of(page, size, org.springframework.data.domain.Sort.unsorted()));
        return PageResponse.of(p, FailureView::of);
    }

    /**
     * Re-reads the parked message from Kafka at its exact coordinates and ingests it again - for example after the
     * producer team shipped a fix to the mapping, or after a schema-compatible change here.
     */
    @PreAuthorize(Roles.CAN_OPERATE_INGESTION)
    public RetryResult retry(long failureId) {
        AuditIngestionFailure f = openFailure(failureId);
        if (f.getPartitionNo() == null || f.getMessageOffset() == null) {
            throw new ApiException.BusinessRule("NOT_RETRYABLE", "This failure has no Kafka coordinates to re-read");
        }
        ConsumerRecord<String, String> record = read(f.getTopicName(), f.getPartitionNo(), f.getMessageOffset());
        String outcome;
        try {
            outcome = ingestion.ingestKafka(record.topic(), record.partition(), record.offset(), record.value()).name();
        } catch (InvalidAuditEventException e) {
            recorder.record(record.topic(), record.partition(), record.offset(), record.value(), e.errorCode(), e.sanitized());
            outcome = "STILL_INVALID";
        }
        AuditIngestionFailure after = failures.findById(failureId).orElseThrow();
        selfAudit.administration("IngestionFailureRetried", "ingestion.failure.retry", null, "IngestionFailure",
                String.valueOf(failureId), Map.of("outcome", outcome));
        return new RetryResult(failureId, outcome, after.getStatus(), after.getErrorCode());
    }

    /** Accepts that a message will never be stored (e.g. a test message published by mistake). Itself audited. */
    @PreAuthorize(Roles.CAN_OPERATE_INGESTION)
    @Transactional
    public FailureView discard(long failureId, String reason) {
        if (reason == null || reason.trim().length() < 10) {
            throw new ApiException.BadRequest("REASON_REQUIRED", "Discarding evidence needs a reason of at least 10 characters");
        }
        AuditIngestionFailure f = openFailure(failureId);
        f.discarded(clock.instant());
        selfAudit.administration("IngestionFailureDiscarded", "ingestion.failure.discard", null, "IngestionFailure",
                String.valueOf(failureId), Map.of("reason", reason.trim(), "topic", String.valueOf(f.getTopicName()),
                        "partition", String.valueOf(f.getPartitionNo()), "offset", String.valueOf(f.getMessageOffset())));
        return FailureView.of(f);
    }

    /** Pulls Keycloak events now instead of waiting for the next scheduled poll. */
    @PreAuthorize(Roles.CAN_OPERATE_INGESTION)
    public com.rollingstone.scm.audit.collector.KeycloakEventCollector.PollResult pollKeycloak() {
        var c = collector.getIfAvailable();
        if (c == null) {
            throw new ApiException.Conflict("COLLECTOR_DISABLED", "Keycloak event collection is disabled (scm.keycloak-events.enabled=false)");
        }
        if (!c.configured()) {
            throw new ApiException.Conflict("COLLECTOR_NOT_CONFIGURED", "SCM_AUDIT_COLLECTOR_CLIENT_SECRET is not set");
        }
        try {
            return c.poll();
        } catch (org.springframework.web.client.RestClientException e) {
            throw new ApiException.Conflict("KEYCLOAK_UNAVAILABLE", "Keycloak could not be read: " + e.getClass().getSimpleName());
        }
    }

    @PreAuthorize(Roles.CAN_VIEW_INGESTION)
    public Lag lag() {
        Map<String, Long> byStatus = new java.util.LinkedHashMap<>();
        for (AuditIngestionFailure.Status s : AuditIngestionFailure.Status.values()) {
            byStatus.put(s.name(), failures.countByStatus(s));
        }
        try (Admin admin = Admin.create(kafkaAdmin.getConfigurationProperties())) {
            List<String> topics = List.of(config.auditTopic(), config.platformTopic());
            var described = admin.describeTopics(topics).allTopicNames().get(5, TimeUnit.SECONDS);
            Map<TopicPartition, OffsetAndMetadata> committed = admin.listConsumerGroupOffsets(consumerGroup)
                    .partitionsToOffsetAndMetadata().get(5, TimeUnit.SECONDS);
            Map<TopicPartition, OffsetSpec> request = new java.util.HashMap<>();
            described.values().forEach(d -> d.partitions().forEach(p -> request.put(new TopicPartition(d.name(), p.partition()), OffsetSpec.latest())));
            var ends = admin.listOffsets(request).all().get(5, TimeUnit.SECONDS);
            List<PartitionLag> rows = new ArrayList<>();
            long total = 0;
            for (var e : ends.entrySet()) {
                OffsetAndMetadata c = committed.get(e.getKey());
                long end = e.getValue().offset();
                long lag = Math.max(0, end - (c == null ? 0 : c.offset()));
                total += lag;
                rows.add(new PartitionLag(e.getKey().topic(), e.getKey().partition(), c == null ? null : c.offset(), end, lag));
            }
            rows.sort(java.util.Comparator.comparing(PartitionLag::topic).thenComparingInt(PartitionLag::partition));
            return new Lag(true, consumerGroup, total, rows, byStatus, null);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new Lag(false, consumerGroup, 0, List.of(), byStatus, "Interrupted");
        } catch (Exception e) {
            Throwable cause = e.getCause() == null ? e : e.getCause();
            return new Lag(false, consumerGroup, 0, List.of(), byStatus, "Kafka not reachable or topic missing: " + cause.getClass().getSimpleName());
        }
    }

    private AuditIngestionFailure openFailure(long failureId) {
        AuditIngestionFailure f = failures.findById(failureId).orElseThrow(() -> new ApiException.NotFound("Ingestion failure", failureId));
        if (f.getStatus() != AuditIngestionFailure.Status.OPEN) {
            throw new ApiException.Conflict("FAILURE_NOT_OPEN", "Ingestion failure " + failureId + " is " + f.getStatus());
        }
        return f;
    }

    private ConsumerRecord<String, String> read(String topic, int partition, long offset) {
        TopicPartition tp = new TopicPartition(topic, partition);
        // A private consumer without a group: reading here never moves the listener's committed offsets.
        try (Consumer<String, String> consumer = consumerFactory.createConsumer(null, "audit-retry", null,
                propertiesWithoutGroup())) {
            consumer.assign(List.of(tp));
            consumer.seek(tp, offset);
            Instant deadline = clock.instant().plus(Duration.ofSeconds(10));
            while (clock.instant().isBefore(deadline)) {
                for (ConsumerRecord<String, String> r : consumer.poll(Duration.ofMillis(500)).records(tp)) {
                    if (r.offset() == offset) {
                        return r;
                    }
                    if (r.offset() > offset) {
                        throw gone();
                    }
                }
            }
        }
        throw gone();
    }

    private static java.util.Properties propertiesWithoutGroup() {
        java.util.Properties p = new java.util.Properties();
        p.put("group.id", "");
        p.put("enable.auto.commit", "false");
        return p;
    }

    private static ApiException gone() {
        return new ApiException.Gone("MESSAGE_NOT_AVAILABLE",
                "The message is no longer available in Kafka (retention expired) or could not be read in time");
    }
}
