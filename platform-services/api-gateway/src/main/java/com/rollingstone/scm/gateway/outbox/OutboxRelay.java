package com.rollingstone.scm.gateway.outbox;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import org.apache.kafka.clients.producer.ProducerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import com.rollingstone.scm.gateway.common.json.JsonSupport;
import com.rollingstone.scm.gateway.config.ScmGatewayProperties;

/**
 * Moves committed outbox rows to Kafka. In the gateway every outbox row is an audit envelope (see AuditEvents), so
 * the payload is published as-is to the audit topic, where audit-service validates and stores it.
 * Moves committed outbox rows to Kafka. Delivery is at-least-once: a crash after Kafka acknowledged but before the
 * row was marked PUBLISHED re-sends the event, so every consumer must deduplicate by {@code eventId}
 * (the {@code processed_event} table exists in every service schema for that purpose).
 *
 * <p>Message: key = aggregate id (all events of one tenant land on one partition, in order), value = JSON envelope,
 * Kafka headers = eventId, eventType, tenantId, correlationId, schemaVersion.</p>
 */
@Component
@ConditionalOnProperty(prefix = "scm.outbox", name = "relay-enabled", havingValue = "true", matchIfMissing = true)
public class OutboxRelay {

    private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);

    private final OutboxEventRepository repository;
    private final KafkaTemplate<String, String> kafka;
    private final TransactionTemplate tx;
    private final JsonSupport json;
    private final ScmGatewayProperties.Outbox config;
    private final Clock clock;

    public OutboxRelay(OutboxEventRepository repository, KafkaTemplate<String, String> kafka, TransactionTemplate tx,
                       JsonSupport json, ScmGatewayProperties properties, Clock clock) {
        this.repository = repository;
        this.kafka = kafka;
        this.tx = tx;
        this.json = json;
        this.config = properties.outbox();
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${scm.outbox.poll-interval:1s}", initialDelayString = "${scm.outbox.initial-delay:5s}")
    public void relay() {
        int published;
        do {
            published = relayBatch();
        } while (published == config.batchSize());
    }

    /** One claim-publish-mark cycle. Returns the number of events claimed. */
    public int relayBatch() {
        Instant now = clock.instant();
        List<String> claimed = tx.execute(status -> {
            List<String> ids = repository.lockClaimable(now, config.batchSize());
            if (!ids.isEmpty()) {
                repository.lease(ids, now.plus(config.lease()));
            }
            return ids;
        });
        if (claimed == null || claimed.isEmpty()) {
            return 0;
        }
        for (String id : claimed) {
            publishOne(id);
        }
        return claimed.size();
    }

    private void publishOne(String eventId) {
        OutboxEvent event = repository.findById(eventId).orElse(null);
        if (event == null) {
            return;
        }
        try {
            ProducerRecord<String, String> record = new ProducerRecord<>(config.topic(), event.getAggregateId(), event.getPayload());
            header(record, "eventId", event.getEventId());
            header(record, "eventType", event.getEventType());
            header(record, "schemaVersion", String.valueOf(event.getSchemaVersion()));
            header(record, "tenantId", event.getTenantPublicId());
            header(record, "correlationId", headerValue(event, "correlationId"));
            kafka.send(record).get(config.sendTimeout().toMillis(), TimeUnit.MILLISECONDS);
            tx.executeWithoutResult(s -> repository.findById(eventId).ifPresent(e -> e.markPublished(clock.instant())));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            log.warn("Publishing outbox event {} ({}) failed: {}", eventId, event.getEventType(), e.toString());
            tx.executeWithoutResult(s -> repository.findById(eventId)
                    .ifPresent(ev -> ev.markAttemptFailed(clock.instant(), config.maxAttempts())));
        }
    }

    private String headerValue(OutboxEvent e, String name) {
        var node = json.read(e.getHeaders());
        return node == null || node.get(name) == null ? null : node.get(name).asString();
    }

    private static void header(ProducerRecord<String, String> record, String name, String value) {
        if (value != null) {
            record.headers().add(name, value.getBytes(StandardCharsets.UTF_8));
        }
    }
}
