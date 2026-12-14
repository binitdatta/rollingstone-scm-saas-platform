package com.rollingstone.scm.audit.collector;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;

import org.junit.jupiter.api.Test;

import com.rollingstone.scm.audit.config.ScmAuditProperties;
import com.rollingstone.scm.audit.event.AuditRecord;
import com.rollingstone.scm.audit.event.AuditTypes;
import com.rollingstone.scm.audit.ingestion.Redactor;

import tools.jackson.databind.json.JsonMapper;

class KeycloakEventCollectorTest {

    final JsonMapper json = JsonMapper.builder().build();
    final ScmAuditProperties props = new ScmAuditProperties("audit-service", "local", null,
            new ScmAuditProperties.KeycloakEvents(true, "http://localhost:8080", "rollingstone-scm", "scm-audit-collector", "",
                    java.time.Duration.ofSeconds(30), 100, 20), null, null, null);

    /** tenantOf() would call Keycloak; the mapping logic is what we test here. */
    final KeycloakEventCollector collector = new KeycloakEventCollector(props, null, new Redactor(), null, json,
            Clock.systemUTC()) {
        @Override
        String tenantOf(String userId) {
            return userId == null ? null : "7c9e6679-7425-40de-944b-e07fc1f90ae7";
        }
    };

    @Test
    void failedLoginBecomesAuthenticationFailureWithDenyDecision() {
        AuditRecord r = collector.fromUserEvent(json.readTree("""
                {"time":1765620000000,"type":"LOGIN_ERROR","realmId":"r","clientId":"scm-audit-web","userId":"u-1",
                 "sessionId":"sess-1","ipAddress":"127.0.0.1","error":"invalid_user_credentials",
                 "details":{"auth_method":"openid-connect","username":"acme.admin","password":"oops"}}
                """));
        assertThat(r.category()).isEqualTo(AuditTypes.Category.AUTHENTICATION);
        assertThat(r.eventType()).isEqualTo("KeycloakLoginError");
        assertThat(r.outcome()).isEqualTo(AuditTypes.Outcome.FAILURE);
        assertThat(r.security().decision()).isEqualTo(AuditTypes.Decision.DENY);
        assertThat(r.security().sessionIdHash()).hasSize(64).doesNotContain("sess-1");
        assertThat(r.tenantId()).isEqualTo("7c9e6679-7425-40de-944b-e07fc1f90ae7");
        assertThat(r.metadata().get("details").get("password").asString()).isEqualTo(Redactor.MASK);
        assertThat(r.http().sourceIp()).isEqualTo("127.0.0.1");
    }

    @Test
    void sameKeycloakEventAlwaysGetsTheSameEventId() {
        String e = "{\"time\":1765620000000,\"type\":\"LOGIN\",\"userId\":\"u-1\",\"sessionId\":\"s\",\"clientId\":\"c\"}";
        assertThat(collector.fromUserEvent(json.readTree(e)).eventId()).isEqualTo(collector.fromUserEvent(json.readTree(e)).eventId());
    }

    @Test
    void adminEventOnAClientIsConfiguration() {
        AuditRecord r = collector.fromAdminEvent(json.readTree("""
                {"time":1765620000000,"realmId":"r","authDetails":{"userId":"admin-1","clientId":"security-admin-console","ipAddress":"::1"},
                 "operationType":"UPDATE","resourceType":"CLIENT","resourcePath":"clients/abc","representation":"{\\"secret\\":\\"x\\"}"}
                """));
        assertThat(r.category()).isEqualTo(AuditTypes.Category.CONFIGURATION);
        assertThat(r.eventType()).isEqualTo("KeycloakAdminClientUpdate");
        assertThat(r.metadata().has("representation")).isFalse();
        assertThat(r.tenantId()).isNull();
    }
}
