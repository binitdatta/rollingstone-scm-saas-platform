package com.rollingstone.scm.audit.ingestion;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

import com.rollingstone.scm.audit.event.AuditRecord;
import com.rollingstone.scm.audit.event.AuditTypes;

import tools.jackson.databind.json.JsonMapper;

class PlatformEventMapperTest {

    final PlatformEventMapper mapper = new PlatformEventMapper(JsonMapper.builder().build(), new Redactor());

    @Test
    void mapsAPlatformOutboxEventToABusinessAuditRecord() {
        AuditRecord r = mapper.fromJson("""
                {"eventId":"0b6f1d8e-3c2a-4e5f-9a7b-1c2d3e4f5a6b","eventType":"TenantSuspended","schemaVersion":1,
                 "occurredAt":"2026-12-13T09:00:00.123456Z","tenantId":"3f2b8e1a-5d4c-4b9a-8e7f-1a2b3c4d5e6f",
                 "aggregateType":"Tenant","aggregateId":"3f2b8e1a-5d4c-4b9a-8e7f-1a2b3c4d5e6f","aggregateVersion":4,
                 "metadata":{"correlationId":"c-1","sourceService":"platform-management-service","environment":"local",
                             "actorType":"USER","actorSubject":"u-9","actorIssuer":"http://localhost:8080/realms/rollingstone-scm"},
                 "payload":{"status":"SUSPENDED","reason":"non-payment","clientSecret":"s3cr3t"}}
                """);
        assertThat(r.category()).isEqualTo(AuditTypes.Category.BUSINESS);
        assertThat(r.outcome()).isEqualTo(AuditTypes.Outcome.SUCCESS);
        assertThat(r.sourceService()).isEqualTo("platform-management-service");
        assertThat(r.actorSubject()).isEqualTo("u-9");
        assertThat(r.correlationId()).isEqualTo("c-1");
        assertThat(r.dataChanges()).hasSize(1);
        AuditRecord.DataChange c = r.dataChanges().getFirst();
        assertThat(c.operation()).isEqualTo(AuditTypes.ChangeOperation.UPDATE);
        assertThat(c.afterRedacted().get("clientSecret").asString()).isEqualTo(Redactor.MASK);
        assertThat(c.afterRedacted().get("status").asString()).isEqualTo("SUSPENDED");
    }

    @Test
    void identityProviderChangesAreConfidentialAdministration() {
        AuditRecord r = mapper.fromJson("""
                {"eventId":"1b6f1d8e-3c2a-4e5f-9a7b-1c2d3e4f5a6b","eventType":"IdentityProviderRegistered","schemaVersion":1,
                 "occurredAt":"2026-12-13T09:00:00Z","tenantId":"3f2b8e1a-5d4c-4b9a-8e7f-1a2b3c4d5e6f",
                 "aggregateType":"TenantIdentityProvider","aggregateId":"idp-1","aggregateVersion":0,"metadata":{},"payload":{}}
                """);
        assertThat(r.category()).isEqualTo(AuditTypes.Category.ADMINISTRATION);
        assertThat(r.dataClassification()).isEqualTo(AuditTypes.Classification.CONFIDENTIAL);
        assertThat(r.dataChanges().getFirst().operation()).isEqualTo(AuditTypes.ChangeOperation.INSERT);
    }
}
