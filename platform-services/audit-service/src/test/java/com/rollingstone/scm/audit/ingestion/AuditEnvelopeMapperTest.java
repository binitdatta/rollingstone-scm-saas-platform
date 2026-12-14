package com.rollingstone.scm.audit.ingestion;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import jakarta.validation.Validation;

import org.junit.jupiter.api.Test;

import com.rollingstone.scm.audit.event.AuditRecord;
import com.rollingstone.scm.audit.event.AuditTypes;

import tools.jackson.databind.json.JsonMapper;

class AuditEnvelopeMapperTest {

    static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-13T10:00:00Z"), ZoneOffset.UTC);
    final AuditEnvelopeMapper mapper = new AuditEnvelopeMapper(JsonMapper.builder().build(),
            Validation.buildDefaultValidatorFactory().getValidator(), new Redactor(), CLOCK);

    static String envelope(String occurredAt, String extra) {
        return """
                {"eventId":"8E9C4B5A-1F2D-4C3B-9A8E-7D6C5B4A3F21","schemaVersion":1,
                 "tenantId":"7c9e6679-7425-40de-944b-e07fc1f90ae7","category":"BUSINESS","eventType":"PurchaseOrderApproved",
                 "source":{"service":"procurement-service","instance":"pod-1","environment":"local"},
                 "actor":{"type":"USER","issuer":"http://localhost:8080/realms/rollingstone-scm","subject":"u-1","clientId":"scm-web"},
                 "action":"purchase-order.approve","resource":{"type":"PurchaseOrder","id":"PO-1001"},"outcome":"SUCCESS",
                 "occurredAt":"%s","metadata":{"amount":1250.50,"apiToken":"abc","nested":{"password":"x","ok":1}}%s}
                """.formatted(occurredAt, extra);
    }

    @Test
    void mapsAValidEnvelopeAndRedactsSecrets() {
        AuditRecord r = mapper.fromJson(envelope("2026-12-13T09:59:00Z", ""));
        assertThat(r.eventId()).isEqualTo("8e9c4b5a-1f2d-4c3b-9a8e-7d6c5b4a3f21");
        assertThat(r.category()).isEqualTo(AuditTypes.Category.BUSINESS);
        assertThat(r.severity()).isEqualTo(AuditTypes.Severity.INFO);
        assertThat(r.dataClassification()).isEqualTo(AuditTypes.Classification.INTERNAL);
        assertThat(r.metadata().get("apiToken").asString()).isEqualTo(Redactor.MASK);
        assertThat(r.metadata().get("nested").get("password").asString()).isEqualTo(Redactor.MASK);
        assertThat(r.metadata().get("nested").get("ok").asInt()).isEqualTo(1);
    }

    @Test
    void rejectsEventsFromTheFuture() {
        assertThatThrownBy(() -> mapper.fromJson(envelope("2026-12-13T11:00:00Z", "")))
                .isInstanceOf(InvalidAuditEventException.class)
                .satisfies(e -> assertThat(((InvalidAuditEventException) e).violations()).anyMatch(v -> v.startsWith("occurredAt")));
    }

    @Test
    void rejectsMalformedJsonWithoutEchoingIt() {
        assertThatThrownBy(() -> mapper.fromJson("{not json password=hunter2"))
                .isInstanceOf(InvalidAuditEventException.class)
                .satisfies(e -> {
                    InvalidAuditEventException ex = (InvalidAuditEventException) e;
                    assertThat(ex.errorCode()).isEqualTo("MALFORMED_EVENT");
                    assertThat(ex.sanitized()).doesNotContain("hunter2");
                });
    }

    @Test
    void listsEveryContractViolation() {
        String bad = envelope("2026-12-13T09:59:00Z", "").replace("\"category\":\"BUSINESS\"", "\"category\":null")
                .replace("\"tenantId\":\"7c9e6679-7425-40de-944b-e07fc1f90ae7\"", "\"tenantId\":\"not-a-uuid\"");
        assertThatThrownBy(() -> mapper.fromJson(bad)).isInstanceOf(InvalidAuditEventException.class)
                .satisfies(e -> assertThat(((InvalidAuditEventException) e).violations()).hasSizeGreaterThanOrEqualTo(2));
    }
}
