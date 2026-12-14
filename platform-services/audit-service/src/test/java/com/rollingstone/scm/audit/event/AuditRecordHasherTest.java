package com.rollingstone.scm.audit.event;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Test;

import tools.jackson.databind.json.JsonMapper;

class AuditRecordHasherTest {

    final JsonMapper json = JsonMapper.builder().build();
    final AuditRecordHasher hasher = new AuditRecordHasher(json);

    AuditRecord record(String metadata, String outcome) {
        return new AuditRecord("8e9c4b5a-1f2d-4c3b-9a8e-7d6c5b4a3f21", null, AuditTypes.Category.SYSTEM, "Test", 1, "svc", null,
                "local", AuditTypes.ActorType.SYSTEM, null, null, null, "test", null, null, AuditTypes.Outcome.valueOf(outcome),
                AuditTypes.Severity.INFO, null, null, null, null, Instant.parse("2026-12-13T10:00:00.123456789Z"),
                json.readTree(metadata), AuditTypes.Classification.INTERNAL, null, null, List.of(), null);
    }

    @Test
    void hashIsIndependentOfKeyOrderAndNanoseconds() {
        assertThat(hasher.hash(record("{\"a\":1,\"b\":{\"x\":2,\"y\":3}}", "SUCCESS")))
                .isEqualTo(hasher.hash(record("{\"b\":{\"y\":3,\"x\":2},\"a\":1}", "SUCCESS")));
    }

    @Test
    void anyChangeChangesTheHash() {
        byte[] original = hasher.hash(record("{\"a\":1}", "SUCCESS"));
        assertThat(hasher.hash(record("{\"a\":2}", "SUCCESS"))).isNotEqualTo(original);
        assertThat(hasher.hash(record("{\"a\":1}", "FAILURE"))).isNotEqualTo(original);
        assertThat(original).hasSize(32);
    }
}
