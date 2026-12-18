package com.rollingstone.scm.purchaseorder.outbox;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import org.apache.kafka.clients.producer.ProducerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import tools.jackson.databind.JsonNode;

import com.rollingstone.scm.purchaseorder.common.json.JsonSupport;
import com.rollingstone.scm.purchaseorder.config.ScmPurchaseOrderProperties;

/**
 * Moves committed outbox rows to Kafka. Each row goes out twice:
 * <ol>
 *   <li>as the domain event on {@code scm.purchase-order.events.v1} (key = tenant/aggregate/id, so all versions of one
 *       record stay in order on one partition) - other services refresh caches and re-validate on it;</li>
 *   <li>as an audit envelope (v1 contract) on {@code scm.audit.events.v1} - audit-service stores the evidence.</li>
 * </ol>
 * The row is marked PUBLISHED only when both sends were acknowledged. Delivery is at-least-once; consumers deduplicate
 * by eventId (the audit envelope's id is derived from the domain event id, so a resend has the same id).
 */
@Component
@ConditionalOnProperty(prefix = "scm.outbox", name = "relay-enabled", havingValue = "true", matchIfMissing = true)
public class OutboxRelay {

    private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);
    private static final String OWNER = "relay-" + UUID.randomUUID().toString().substring(0, 8);

    private final OutboxEventRepository repository;
    private final KafkaTemplate<String, String> kafka;
    private final TransactionTemplate tx;
    private final JsonSupport json;
    private final AuditEnvelopes audit;
    private final ScmPurchaseOrderProperties.Outbox config;
    private final Clock clock;

    public OutboxRelay(OutboxEventRepository repository, KafkaTemplate<String, String> kafka, TransactionTemplate tx,
                       JsonSupport json, AuditEnvelopes audit, ScmPurchaseOrderProperties properties, Clock clock) {
        this.repository = repository;
        this.kafka = kafka;
        this.tx = tx;
        this.json = json;
        this.audit = audit;
        this.config = properties.outbox();
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${scm.outbox.poll-interval:1s}", initialDelayString = "${scm.outbox.initial-delay:5s}")
    public void relay() {
        int claimed;
        do {
            claimed = relayBatch();
        } while (claimed == config.batchSize());
    }

    /** One claim-publish-mark cycle. Returns the number of events claimed. */
    public int relayBatch() {
        Instant now = clock.instant();
        List<UUID> claimed = tx.execute(status -> {
            List<UUID> ids = repository.lockClaimable(now, config.batchSize()).stream().map(OutboxRelay::uuid).toList();
            if (!ids.isEmpty()) {
                repository.claim(ids, OWNER, now.plus(config.lease()));
            }
            return ids;
        });
        if (claimed == null || claimed.isEmpty()) {
            return 0;
        }
        claimed.forEach(this::publishOne);
        return claimed.size();
    }

    private void publishOne(UUID eventId) {
        OutboxEvent event = repository.findById(eventId).orElse(null);
        if (event == null) {
            return;
        }
        try {
            JsonNode envelope = json.read(event.getPayload());
            String key = event.getTenantId() + "/" + event.getAggregateType() + "/" + event.getAggregateId();
            ProducerRecord<String, String> domain = new ProducerRecord<>(config.topic(), key, event.getPayload());
            headers(domain, event.getEventId().toString(), event);
            String auditEnvelope = audit.fromDomainEvent(envelope);
            ProducerRecord<String, String> evidence = new ProducerRecord<>(config.auditTopic(), event.getTenantId(), auditEnvelope);
            headers(evidence, AuditEnvelopes.auditEventId(event.getEventId()).toString(), event);
            var first = kafka.send(domain);
            var second = kafka.send(evidence);
            first.get(config.sendTimeout().toMillis(), TimeUnit.MILLISECONDS);
            second.get(config.sendTimeout().toMillis(), TimeUnit.MILLISECONDS);
            tx.executeWithoutResult(s -> repository.findById(eventId).ifPresent(e -> e.markPublished(clock.instant())));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            log.warn("Publishing outbox event {} ({}) failed: {}", eventId, event.getEventType(), e.toString());
            tx.executeWithoutResult(s -> repository.findById(eventId)
                    .ifPresent(ev -> ev.markAttemptFailed(clock.instant(), config.maxAttempts(), e.toString())));
        }
    }

    private static void headers(ProducerRecord<String, String> record, String eventId, OutboxEvent e) {
        header(record, "eventId", eventId);
        header(record, "eventType", e.getEventType());
        header(record, "schemaVersion", String.valueOf(e.getSchemaVersion()));
        header(record, "tenantId", e.getTenantId());
        header(record, "correlationId", e.getCorrelationId());
    }

    private static void header(ProducerRecord<String, String> record, String name, String value) {
        if (value != null) {
            record.headers().add(name, value.getBytes(StandardCharsets.UTF_8));
        }
    }

    static UUID uuid(byte[] b) {
        ByteBuffer buffer = ByteBuffer.wrap(b);
        return new UUID(buffer.getLong(), buffer.getLong());
    }
}
