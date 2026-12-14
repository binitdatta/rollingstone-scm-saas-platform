package com.rollingstone.scm.platform;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;

import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.kafka.KafkaContainer;

import com.jayway.jsonpath.JsonPath;
import com.rollingstone.scm.platform.outbox.OutboxEvent;
import com.rollingstone.scm.platform.outbox.OutboxRelay;
import com.rollingstone.scm.platform.outbox.OutboxWriter;
import com.rollingstone.scm.platform.support.TestInfrastructure;

/**
 * Outbox -> real Kafka broker. The scheduled relay is pushed far into the future so the test drives
 * {@link OutboxRelay#relayBatch()} deterministically.
 */
@SpringBootTest(properties = {"scm.outbox.relay-enabled=true", "scm.outbox.initial-delay=1h"})
@ActiveProfiles("test")
@Import(TestInfrastructure.class)
class OutboxRelayIT {

    @Autowired
    OutboxWriter writer;

    @Autowired
    OutboxRelay relay;

    @Autowired
    TransactionTemplate tx;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    KafkaContainer kafka;

    @Test
    void committedEventsArePublishedWithEnvelopeKeyAndHeaders() {
        String tenantId = "7c9e6679-7425-40de-944b-e07fc1f90ae7";
        String marker = UUID.randomUUID().toString();
        OutboxEvent event = tx.execute(s -> writer.append(tenantId, "Tenant", tenantId, 7, "TenantUpdated",
                Map.of("tenantId", tenantId, "marker", marker)));

        // An event whose transaction rolled back must never reach Kafka.
        String rolledBackMarker = UUID.randomUUID().toString();
        tx.executeWithoutResult(s -> {
            writer.append(tenantId, "Tenant", tenantId, 8, "TenantUpdated", Map.of("marker", rolledBackMarker));
            s.setRollbackOnly();
        });

        int guard = 0;
        while (relay.relayBatch() > 0) {
            assertThat(++guard).isLessThan(100);
        }
        assertThat(jdbc.queryForObject("SELECT status FROM outbox_event WHERE event_id = ?", String.class, event.getEventId()))
                .isEqualTo("PUBLISHED");

        List<ConsumerRecord<String, String>> records = readAll("scm.platform.events.v1");
        ConsumerRecord<String, String> mine = records.stream().filter(r -> r.value().contains(marker)).findFirst().orElseThrow();
        assertThat(mine.key()).as("keyed by aggregate id: per-tenant ordering").isEqualTo(tenantId);
        assertThat(header(mine, "eventId")).isEqualTo(event.getEventId());
        assertThat(header(mine, "eventType")).isEqualTo("TenantUpdated");
        assertThat(header(mine, "tenantId")).isEqualTo(tenantId);
        assertThat((String) JsonPath.read(mine.value(), "$.eventId")).isEqualTo(event.getEventId());
        assertThat((Integer) JsonPath.read(mine.value(), "$.aggregateVersion")).isEqualTo(7);
        assertThat((String) JsonPath.read(mine.value(), "$.payload.marker")).isEqualTo(marker);
        assertThat(records).noneMatch(r -> r.value().contains(rolledBackMarker));
    }

    private List<ConsumerRecord<String, String>> readAll(String topic) {
        Properties p = new Properties();
        p.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBootstrapServers());
        p.put(ConsumerConfig.GROUP_ID_CONFIG, "it-" + UUID.randomUUID());
        p.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        p.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        p.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(p)) {
            consumer.subscribe(List.of(topic));
            List<ConsumerRecord<String, String>> all = new java.util.ArrayList<>();
            long deadline = System.currentTimeMillis() + 15_000;
            while (System.currentTimeMillis() < deadline) {
                consumer.poll(Duration.ofMillis(500)).forEach(all::add);
                if (!all.isEmpty() && consumer.assignment().stream()
                        .allMatch(tp -> consumer.position(tp) >= consumer.endOffsets(List.of(tp)).get(tp))) {
                    break;
                }
            }
            return all;
        }
    }

    private static String header(ConsumerRecord<String, String> r, String name) {
        var h = r.headers().lastHeader(name);
        return h == null ? null : new String(h.value(), StandardCharsets.UTF_8);
    }
}
