package com.rollingstone.scm.audit.ingestion;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/**
 * Consumes every audit-bearing topic. Three kinds of outcome per record:
 * <ol>
 *   <li>stored (or recognised as a duplicate) - the offset is committed;</li>
 *   <li>the message can never be stored (contract violation, mapping bug) - recorded in
 *       {@code audit_ingestion_failure} and the offset is committed, so one bad message cannot block the partition;</li>
 *   <li>infrastructure failure (database down) - the exception propagates, the container's error handler backs off
 *       and redelivers the same record until the database is back. Evidence is never skipped for an outage.</li>
 * </ol>
 */
@Component
@ConditionalOnProperty(prefix = "scm.ingestion", name = "enabled", havingValue = "true", matchIfMissing = true)
public class KafkaIngestionListener {

    /** The listener id is also its Kafka consumer group (Spring Kafka: idIsGroup), whatever spring.kafka.consumer.group-id says. */
    public static final String GROUP = "audit-ingestion";

    private static final Logger log = LoggerFactory.getLogger(KafkaIngestionListener.class);

    private final IngestionService ingestion;
    private final FailureRecorder failures;

    public KafkaIngestionListener(IngestionService ingestion, FailureRecorder failures) {
        this.ingestion = ingestion;
        this.failures = failures;
    }

    @KafkaListener(id = GROUP, topics = {"${scm.ingestion.audit-topic}", "${scm.ingestion.platform-topic}"},
            concurrency = "${scm.ingestion.concurrency:3}")
    public void onMessage(ConsumerRecord<String, String> record) {
        try {
            ingest(record);
        } catch (DataIntegrityViolationException e) {
            // Two consumers raced to store the same event id; the loser finds it on a second attempt.
            try {
                ingest(record);
            } catch (DataIntegrityViolationException again) {
                recordFailure(record, "STORE_CONFLICT", "The event conflicts with stored data (duplicate key)");
            }
        }
    }

    private void ingest(ConsumerRecord<String, String> record) {
        try {
            IngestionService.Result result = ingestion.ingestKafka(record.topic(), record.partition(), record.offset(), record.value());
            log.debug("Audit message {}-{}@{}: {}", record.topic(), record.partition(), record.offset(), result);
        } catch (InvalidAuditEventException e) {
            recordFailure(record, e.errorCode(), e.sanitized());
        } catch (IllegalArgumentException | IllegalStateException | NullPointerException | ClassCastException e) {
            // A message our mapping cannot handle: a bug or an unexpected shape. Park it for an operator; do not block.
            log.error("Audit message {}-{}@{} could not be mapped", record.topic(), record.partition(), record.offset(), e);
            recordFailure(record, "MAPPING_ERROR", "The message could not be mapped (" + e.getClass().getSimpleName() + ")");
        } catch (TransientDataAccessException e) {
            throw e; // database outage: let the error handler back off and redeliver
        }
    }

    private void recordFailure(ConsumerRecord<String, String> record, String code, String message) {
        log.warn("Audit message {}-{}@{} rejected: {} {}", record.topic(), record.partition(), record.offset(), code, message);
        failures.record(record.topic(), record.partition(), record.offset(), record.value(), code, message);
    }
}
