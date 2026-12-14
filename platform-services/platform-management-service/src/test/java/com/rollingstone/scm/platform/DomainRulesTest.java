package com.rollingstone.scm.platform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import com.rollingstone.scm.platform.common.error.ApiException;
import com.rollingstone.scm.platform.common.web.ETags;
import com.rollingstone.scm.platform.outbox.OutboxEvent;
import com.rollingstone.scm.platform.provisioning.ProvisioningJob.Operation;
import com.rollingstone.scm.platform.tenant.LifecycleRules;
import com.rollingstone.scm.platform.tenant.Tenant;
import com.rollingstone.scm.platform.tenant.Tenant.Status;

/** Pure domain rules: fast, no Spring, no containers. */
class DomainRulesTest {

    private static Tenant tenant(Status status) {
        Tenant t = new Tenant("7c9e6679-7425-40de-944b-e07fc1f90ae7", "ACME", "ACME", Tenant.IsolationMode.SHARED,
                "en-US", "USD", "UTC", "test");
        // Walk the legal path to the requested state.
        Map<Status, Status[]> path = Map.of(
                Status.PENDING, new Status[] {},
                Status.PROVISIONING, new Status[] {Status.PROVISIONING},
                Status.ACTIVE, new Status[] {Status.PROVISIONING, Status.ACTIVE},
                Status.SUSPENDED, new Status[] {Status.PROVISIONING, Status.ACTIVE, Status.SUSPENDED},
                Status.FAILED, new Status[] {Status.PROVISIONING, Status.FAILED},
                Status.DECOMMISSIONED, new Status[] {Status.PROVISIONING, Status.ACTIVE, Status.DECOMMISSIONED});
        for (Status s : path.get(status)) {
            t.transitionTo(s, "test");
        }
        return t;
    }

    @ParameterizedTest(name = "{0} -> {1} allowed={2}")
    @CsvSource({
            "PENDING, PROVISIONING, true", "PENDING, ACTIVE, false", "PROVISIONING, ACTIVE, true",
            "PROVISIONING, FAILED, true", "FAILED, PROVISIONING, true", "ACTIVE, SUSPENDED, true",
            "SUSPENDED, ACTIVE, true", "ACTIVE, PENDING, false", "DECOMMISSIONED, ACTIVE, false",
            "SUSPENDED, DECOMMISSIONED, true", "PENDING, DECOMMISSIONED, false"})
    void tenantStateMachine(Status from, Status to, boolean allowed) {
        Tenant t = tenant(from);
        if (allowed) {
            t.transitionTo(to, "test");
            assertThat(t.getStatus()).isEqualTo(to);
        } else {
            assertThatThrownBy(() -> t.transitionTo(to, "test")).isInstanceOf(ApiException.class);
        }
    }

    @Test
    void lifecycleRulesAgreeWithTheStateMachine() {
        assertThat(LifecycleRules.allowedOperations(Status.PENDING)).containsExactly(Operation.PROVISION);
        assertThat(LifecycleRules.allowedOperations(Status.ACTIVE)).containsExactly(Operation.SUSPEND, Operation.DECOMMISSION);
        assertThat(LifecycleRules.allowedOperations(Status.PROVISIONING)).isEmpty();
        assertThat(LifecycleRules.allowedOperations(Status.DECOMMISSIONED)).isEmpty();
        assertThat(LifecycleRules.steps(Operation.PROVISION)).first().isEqualTo("VALIDATE_TENANT");
        assertThat(LifecycleRules.steps(Operation.PROVISION)).last().isEqualTo("ACTIVATE_TENANT");
    }

    @Test
    void isolationModeCannotChangeAfterProvisioning() {
        Tenant active = tenant(Status.ACTIVE);
        assertThatThrownBy(() -> active.updateProfile("ACME", Tenant.IsolationMode.DEDICATED_DATABASE, "en-US", "USD", "UTC", "t"))
                .isInstanceOf(ApiException.BusinessRule.class).hasMessageContaining("Isolation mode can only change before");
        Tenant pending = tenant(Status.PENDING);
        pending.updateProfile("ACME", Tenant.IsolationMode.DEDICATED_DATABASE, "en-US", "USD", "UTC", "t");
        assertThat(pending.getIsolationMode()).isEqualTo(Tenant.IsolationMode.DEDICATED_DATABASE);
    }

    @Test
    void outboxBackoffIsExponentialCappedAndEventuallyGivesUp() {
        Instant now = Instant.parse("2026-12-01T00:00:00Z");
        OutboxEvent e = new OutboxEvent("e1", null, "Tenant", "t", 0, "TenantUpdated", (short) 1, "{}", null, now);
        e.markAttemptFailed(now, 10);
        assertThat(e.getNextAttemptAt()).isEqualTo(now.plusSeconds(2));
        for (int i = 0; i < 7; i++) {
            e.markAttemptFailed(now, 10);
        }
        assertThat(e.getNextAttemptAt()).isEqualTo(now.plusSeconds(256));
        assertThat(e.getStatus()).isEqualTo(OutboxEvent.Status.PENDING);
        e.markAttemptFailed(now, 10);
        assertThat(e.getNextAttemptAt()).isEqualTo(now.plusSeconds(256)); // capped
        e.markAttemptFailed(now, 10);
        assertThat(e.getStatus()).isEqualTo(OutboxEvent.Status.FAILED);
    }

    @Test
    void ifMatchParsing() {
        assertThat(ETags.requireVersion("\"3\"")).isEqualTo(3);
        assertThat(ETags.requireVersion("W/\"3\"")).isEqualTo(3);
        assertThatThrownBy(() -> ETags.requireVersion(null)).isInstanceOf(ApiException.PreconditionRequired.class);
        assertThatThrownBy(() -> ETags.requireVersion("\"abc\"")).isInstanceOf(ApiException.BadRequest.class);
        assertThatThrownBy(() -> ETags.check("Tenant", 2, 3)).isInstanceOf(ApiException.PreconditionFailed.class);
        assertThat(ETags.optionalVersion(" ")).isNull();
    }
}
