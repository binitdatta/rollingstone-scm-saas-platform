package com.rollingstone.scm.audit.ingestion;

import java.time.Clock;
import java.util.Optional;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.rollingstone.scm.audit.config.ScmAuditProperties;
import com.rollingstone.scm.audit.event.AuditEvent;
import com.rollingstone.scm.audit.event.AuditRecord;
import com.rollingstone.scm.audit.event.AuditStore;

/**
 * Stores audit facts exactly once.
 *
 * <p>Kafka delivers at least once, and producers may publish the same event twice. Two guards make ingestion
 * idempotent: the receipt key (cluster, topic, partition, offset) recognises a redelivered message, and the unique
 * {@code event_id} recognises the same fact arriving in a different message. The event row, its details and the
 * receipt commit in one transaction, so a crash can never leave an event without its receipt or vice versa.</p>
 */
@Service
public class IngestionService {

    public enum Result { STORED, DUPLICATE_EVENT, ALREADY_RECEIVED }

    private final AuditEnvelopeMapper envelopeMapper;
    private final PlatformEventMapper platformMapper;
    private final AuditStore store;
    private final AuditEvent.Repository events;
    private final AuditIngestionReceipt.Repository receipts;
    private final AuditIngestionFailure.Repository failures;
    private final ScmAuditProperties.Ingestion config;
    private final Clock clock;

    public IngestionService(AuditEnvelopeMapper envelopeMapper, PlatformEventMapper platformMapper, AuditStore store,
                            AuditEvent.Repository events, AuditIngestionReceipt.Repository receipts,
                            AuditIngestionFailure.Repository failures, ScmAuditProperties properties, Clock clock) {
        this.envelopeMapper = envelopeMapper;
        this.platformMapper = platformMapper;
        this.store = store;
        this.events = events;
        this.receipts = receipts;
        this.failures = failures;
        this.config = properties.ingestion();
        this.clock = clock;
    }

    /** One Kafka record. Throws {@link InvalidAuditEventException} for messages that can never be stored. */
    @Transactional
    public Result ingestKafka(String topic, int partition, long offset, String value) {
        if (receipts.existsByBrokerClusterAndTopicNameAndPartitionNoAndMessageOffset(config.brokerCluster(), topic, partition, offset)) {
            return Result.ALREADY_RECEIVED;
        }
        AuditRecord record = topic.equals(config.platformTopic()) ? platformMapper.fromJson(value) : envelopeMapper.fromJson(value);
        Optional<AuditEvent> existing = events.findByEventId(record.eventId());
        Long auditId = existing.map(AuditEvent::getAuditId).orElseGet(() -> store.store(record).getAuditId());
        receipts.save(new AuditIngestionReceipt(auditId, config.brokerCluster(), topic, partition, offset, clock.instant()));
        failures.findFirstByTopicNameAndPartitionNoAndMessageOffset(topic, partition, offset)
                .filter(f -> f.getStatus() == AuditIngestionFailure.Status.OPEN)
                .ifPresent(f -> f.resolved(clock.instant()));
        return existing.isPresent() ? Result.DUPLICATE_EVENT : Result.STORED;
    }

    /**
     * A fact that does not come from Kafka (REST writers, Keycloak collector, self-audit). Idempotent on event id:
     * returns the already stored event when the id is known.
     */
    @Transactional(readOnly = true)
    public boolean exists(String eventId) {
        return events.existsByEventId(eventId);
    }

    @Transactional
    public AuditEvent ingestDirect(AuditRecord record) {
        return events.findByEventId(record.eventId()).orElseGet(() -> store.store(record));
    }
}
